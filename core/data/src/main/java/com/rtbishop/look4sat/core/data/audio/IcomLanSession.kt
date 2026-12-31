/* Protocol adapted from wfview, GPL-3.0; see IcomLanProtocol.kt for pinned source. */
package com.rtbishop.look4sat.core.data.audio

import com.rtbishop.look4sat.core.domain.audio.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.net.*
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

internal class IcomLanSession(
    private val settings: RadioAudioSettings,
    private val credentials: Pair<String,String>,
    private val scope: CoroutineScope,
    private val allowLoopback: Boolean = false,
    private val nowNanos: ()->Long = System::nanoTime,
    private val tokenRenewalMillis: Long = 60_000,
    private val routeFor: (InetAddress) -> (DatagramSocket) -> Unit = { { _ -> } },
    private val trace: (String) -> Unit = {}
) {
    private val status=MutableStateFlow(RadioAudioState(route="IC-705 WLAN",phase=RadioAudioConnectionPhase.CONNECTING))
    val state: StateFlow<RadioAudioState> = status
    private val pcm=MutableSharedFlow<TimestampedAudioChunk>(extraBufferCapacity=32)
    val audio: Flow<TimestampedAudioChunk> = pcm
    private val civ=Channel<ByteArray>(64)
    private lateinit var bindRoute: (DatagramSocket) -> Unit
    private var control: Link?=null
    private var serial: Link?=null
    private var sound: Link?=null
    private var ready=CompletableDeferred<Unit>()
    private var token=0
    private val tokenRequest=SecureRandom().nextInt(65536)
    private var inner=0x30 // wfview icomUdpBase::authSeq
    private val serialReady = CompletableDeferred<Unit>()
    private var login: ByteArray? = null
    private var loginSentAt = 0L
    private var loginRetries = 0
    @Volatile private var stage = "discovery"
    private var capability: ByteArray?=null
    private var authenticated=false
    private var streamRequested=false
    private var streamsStarted=false
    private var lastRenew=0L
    private var timeline=0L
    private var firstNanos=0L
    private var audioSeq=0
    private var civSeq=0
    @Volatile private var sending=false
    private var gapCount=0L
    private var stableAudioAt=0L
    private var audioPackets=0L
    private var previousPacketAt=0L
    private var previousPacketDuration=0L
    private var jitterNanos=0L
    private val resumeTimeline=AtomicBoolean(false)
    @Volatile private var lastCivRead=0L
    @Volatile private var lastAudio=0L
    private val reorder=IcomAudioReorder()
    private val sessionJob=SupervisorJob(scope.coroutineContext[Job])
    private val workers=CoroutineScope(scope.coroutineContext+sessionJob)
    @Volatile private var closed=false
    val isConnected: Boolean get()=!closed && ready.isCompleted && state.value.error==null

    suspend fun open() = withContext(Dispatchers.IO) {
        val address=InetAddress.getByName(settings.host)
        require((address.isSiteLocalAddress || address.isLinkLocalAddress || allowLoopback && address.isLoopbackAddress) &&
            !address.isMulticastAddress && !address.isAnyLocalAddress) { "Select a local-network radio address" }
        require(settings.controlPort in 1..65535)
        try {
            bindRoute = routeFor(address)
            control=Link(address,settings.controlPort) { b -> controlPacket(b) }
            trace("discovery UDP port=${settings.controlPort} local=${control?.socket?.localAddress?.hostAddress}")
            checkNotNull(control).start()
            if (withTimeoutOrNull(12_000) { ready.await() } == null) {
                trace("timeout phase=$stage control=${control?.summary()} civ=${serial?.summary()} audio=${sound?.summary()}")
                error("IC-705 WLAN timed out during $stage")
            }
        } catch (e: Exception) {
            if (e !is CancellationException) status.update {
                it.copy(phase = RadioAudioConnectionPhase.FAILED, error = e.message)
            }
            close()
            throw e
        }
    }

    private inner class Link(val address: InetAddress, port: Int, var consumePacket: suspend (ByteArray)->Unit) {
        val socket = DatagramSocket().also {
            try {
                bindRoute(it)
                it.connect(address, port)
                it.soTimeout = 100
            } catch (e: Exception) {
                it.close()
                throw e
            }
        }
        private val channelName: String get() = when (this) {
            control -> "control"
            serial -> "CI-V"
            else -> "audio"
        }
        private var datagrams = 0
        private var readyAttempts = 0
        fun summary() = "rx=$datagrams,found=$connected,ready=$acknowledged"

        private fun beginChannel() {
            acknowledged=true
            lastIdle=System.nanoTime()
            lastPing=lastIdle
            trace("$channelName ready attempts=$readyAttempts")
            if (this === control) sendLogin()
            if (this === serial) openCiv(this)
        }
        // Icom client ID combines the low IPv4 octets and this link's bound UDP port.
        val id = socket.localAddress.address.let {
            ((it[it.size - 2].toInt() and 255) shl 24) or
                ((it.last().toInt() and 255) shl 16) or socket.localPort
        }
        @Volatile var remote=0
        private val seq=AtomicInteger(1)
        private var received=System.nanoTime()
        private var lastPing=0L
        private var lastHello=0L
        private var lastIdle=0L
        private var pingSequence=0
        private var connected=false
        private var acknowledged=false
        private val history=linkedMapOf<Int,ByteArray>()
        private val historyRetries=mutableMapOf<Int,Int>()
        fun packet(size: Int,type: Int=0) = IcomLanProtocol.header(size,id,remote,seq.getAndIncrement(),type)
        private fun untracked(size: Int,type: Int,sequence: Int=0)=IcomLanProtocol.header(size,id,remote,sequence,type)
        @Synchronized fun send(b: ByteArray, remember: Boolean=false) {
            check(!closed && !socket.isClosed) { "WLAN session closed" }
            socket.send(DatagramPacket(b,b.size))
            if(remember) {
                val number=IcomLanProtocol.u16(b,6);history[number]=b.copyOf();historyRetries[number]=0
                while(history.size>32) { val old=history.keys.first();history.remove(old);historyRetries.remove(old) }
            }
        }
        fun start() { workers.launch(Dispatchers.IO) {
            try {
                val buffer=ByteArray(65507)
                while(isActive && !closed) {
                    val now=System.nanoTime()
                    if(!connected && now-lastHello>500_000_000L) { send(untracked(16,3)); lastHello=now }
                    if (connected && !acknowledged && now-lastHello > 500_000_000L) {
                        // Some Icom endpoints reply to discovery but omit the ready echo.
                        // Only advance after a validated peer, never on silence alone.
                        if (readyAttempts >= 3) beginChannel() else {
                            send(untracked(16,6,0))
                            readyAttempts++
                            lastHello=now
                        }
                    }
                    if (this@Link === control && !authenticated && loginRetries < 3 &&
                        now-loginSentAt > 1_000_000_000L) {
                        login?.let {
                            send(it)
                            loginRetries++
                            loginSentAt=now
                        }
                    }
                    if(acknowledged && now-lastPing>500_000_000L) {
                        send(untracked(21,7,pingSequence++).also { IcomLanProtocol.le(it).putInt(17,(now/1_000_000).toInt()) })
                        lastPing=now
                    }
                    if(acknowledged && now-lastIdle>100_000_000L) { send(packet(16),true);lastIdle=now }
                    if(connected && now-received>5_000_000_000L) error("WLAN connection timed out during $stage")
                    if(this@Link===sound && lastAudio!=0L && !sending && now-lastAudio>3_000_000_000L) error("WLAN audio stream stopped")
                    try {
                        val datagram=DatagramPacket(buffer,buffer.size); socket.receive(datagram)
                        val b=buffer.copyOf(datagram.length)
                        datagrams++
                        if (datagrams == 1) trace("$channelName first UDP bytes=${b.size} type=${if (b.size>=6) IcomLanProtocol.u16(b,4) else -1}")
                        if(!IcomLanProtocol.valid(b)) continue
                        val p=IcomLanProtocol.le(b)
                        if(p.getInt(12)!=id && p.getInt(12)!=0) continue
                        if(remote!=0 && p.getInt(8)!=remote) continue
                        received=System.nanoTime()
                        val type = IcomLanProtocol.u16(b,4)
                        // Some negotiated subchannels answer discovery with a ping request.
                        if (!connected && this@Link !== control && type == 7 && b.size == 21 &&
                            b[16] == 0.toByte() && p.getInt(8) != 0) {
                            remote = p.getInt(8)
                            connected = true
                            lastHello = received
                            readyAttempts = 1
                            send(untracked(16,6,1))
                        }
                        when(type) {
                            4 -> if (!connected && b.size == 16) {
                                remote=p.getInt(8)
                                connected=true
                                lastHello=received
                                if (this@Link === control) stage="ready handshake"
                                trace("$channelName discovery reply")
                                readyAttempts=1
                                send(untracked(16,6,1))
                            }
                            6 -> {
                                if (!connected || acknowledged || b.size != 16) continue
                                beginChannel()
                            }
                            5 -> error("Radio closed WLAN connection")
                            1 -> { // Only retransmit idempotent login/control packets, never CAT or audio.
                                val numbers=if(b.size==16) listOf(IcomLanProtocol.u16(b,6))
                                    else if(b.size<=80 && b.size%2==0) (16 until b.size step 2).map { IcomLanProtocol.u16(b,it) }
                                    else emptyList()
                                synchronized(this@Link) { for(number in numbers.distinct()) {
                                    val retries=historyRetries[number] ?: 0
                                    if(retries<3) history[number]?.let { historyRetries[number]=retries+1;send(it) }
                                } }
                            }
                            7 -> if(b.size==21) {
                                if(b[16]==0.toByte()) send(b.copyOf().also { reply ->
                                    IcomLanProtocol.le(reply).putInt(8,id).putInt(12,remote);reply[16]=1
                                }) else if(this@Link===control) {
                                    val sent=p.getInt(17).toLong() and 0xffffffffL
                                    val rtt=((received/1_000_000L)-sent) and 0xffffffffL
                                    if(rtt<=5000) status.update { it.copy(latencyMillis=rtt) }
                                }
                            }
                        }
                        if(IcomLanProtocol.u16(b,4)!=1) consumePacket(b)
                    } catch (_: SocketTimeoutException) { }
                    if(this@Link===control && authenticated && now-lastRenew>tokenRenewalMillis*1_000_000L) {
                        sendToken(5);lastRenew=now
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if(!closed) {
                    status.update { it.copy(receivingReady=false,transmittingReady=false,linkSelfCheckPassed=false,
                        phase=RadioAudioConnectionPhase.FAILED,error=e.message ?: "WLAN failure") }
                    ready.completeExceptionally(e)
                    close()
                }
            }
        } }
        fun dispose() {
            runCatching { val b=untracked(16,5);socket.send(DatagramPacket(b,b.size)) }
            socket.close()
            synchronized(this) { history.clear();historyRetries.clear() }
        }
    }
    private fun auth(size: Int, request: Int): ByteArray {
        val link=checkNotNull(control)
        val b=link.packet(size)
        IcomLanProtocol.be(b).putInt(16,size-16).putShort(22,(inner++).toShort())
        b[20]=1;b[21]=request.toByte()
        IcomLanProtocol.le(b).putShort(26,tokenRequest.toShort()).putInt(28,token)
        return b
    }
    private fun sendToken(request: Int) {
        checkNotNull(control).send(auth(64,request).also { IcomLanProtocol.be(it).putShort(36,0x0798.toShort()) },true)
    }
    private fun sendLogin() {
        stage="login"
        status.update { it.copy(phase=RadioAudioConnectionPhase.AUTHENTICATING) }
        checkNotNull(control).send(auth(128,0).also {
            IcomLanProtocol.credential(credentials.first).copyInto(it,64)
            IcomLanProtocol.credential(credentials.second).copyInto(it,80)
            "Look4Sat".toByteArray().copyInto(it,96)
            login=it
            loginSentAt=System.nanoTime()
        },true)
    }
    private fun controlPacket(b: ByteArray) {
        if(b.size==96) {
            trace("login response received")
            if(authenticated || login == null) return
            // The invalid-credentials reply may omit the request ID.
            check(IcomLanProtocol.le(b).getInt(48) != 0xfeffffff.toInt()) { "Icom network login rejected" }
            if(IcomLanProtocol.u16(b,26)!=tokenRequest) return
            check(IcomLanProtocol.le(b).getInt(48)==0) { "Icom network login rejected" }
            login=null
            stage="radio capabilities"
            token=IcomLanProtocol.le(b).getInt(28);authenticated=true
            status.update { it.copy(phase=RadioAudioConnectionPhase.NEGOTIATING) }
            lastRenew=System.nanoTime();sendToken(2)
        } else if(b.size>=0x42+0x66 && (b.size-0x42)%0x66==0) {
            check(IcomLanProtocol.u16(b,64)==1) { "Select a single IC-705 network radio" }
            trace("capabilities received")
            capability=b.copyOfRange(0x42,0x42+0x66)
        } else if(b.size==80) {
            if(!authenticated || !streamRequested) return
            check(IcomLanProtocol.le(b).getInt(48)==0 && b[64]==0.toByte()) { "Radio rejected or closed the audio stream" }
            val serialPort=IcomLanProtocol.be(b).getShort(66).toInt() and 65535
            val audioPort=IcomLanProtocol.be(b).getShort(70).toInt() and 65535
            check(serialPort>0 && audioPort>0) { "Missing negotiated Icom ports" }
            trace("negotiated CI-V=$serialPort audio=$audioPort")
            openStreams(serialPort,audioPort)
        } else if(b.size==64 && b[21]==2.toByte() && b[20]==2.toByte()) {
            check(IcomLanProtocol.le(b).getInt(48)==0) { "Icom token registration rejected" }
        } else if(b.size==64 && b[21]==5.toByte() && b[20]==2.toByte()) {
            check(IcomLanProtocol.le(b).getInt(48)==0) { "Icom token renewal rejected" }
        }
        if(authenticated && capability!=null && !streamRequested) requestStreams()
    }
    private fun requestStreams() {
        stage="stream negotiation"
        val cap=checkNotNull(capability)
        check(IcomLanProtocol.u16(cap,0x53)>1 && IcomLanProtocol.u16(cap,0x55)>1) {
            "Radio does not advertise 48 kHz audio"
        }
        // Reserve the actual local ports before announcing them to the radio.
        val address=checkNotNull(control).address
        serial=Link(address,settings.controlPort) { }
        sound=Link(address,settings.controlPort) { }
        val request=auth(144,3)
        cap.copyInto(request,32,0,16);cap.copyInto(request,64,16,48)
        IcomLanProtocol.credential(credentials.first).copyInto(request,96)
        request[112]=1;request[113]=1;request[114]=4;request[115]=4
        IcomLanProtocol.be(request).putInt(116,48000).putInt(120,48000)
            .putInt(124,checkNotNull(serial).socket.localPort).putInt(128,checkNotNull(sound).socket.localPort).putInt(132,100)
        request[136]=1;streamRequested=true;checkNotNull(control).send(request,true)
    }
    private fun openCiv(link: Link) {
        link.send(link.packet(22).also {
            IcomLanProtocol.le(it).putShort(16,0x01c0)
            it[21]=4
            IcomLanProtocol.be(it).putShort(19,(civSeq++).toShort())
        }, true)
        serialReady.complete(Unit)
    }
    private fun openStreams(civPort: Int, audioPort: Int) {
        if(streamsStarted) return
        streamsStarted=true
        stage="CI-V and audio startup"
        val address=checkNotNull(control).address
        // Preserve the ports advertised during negotiation.
        serial?.socket?.apply { disconnect();connect(address,civPort) }
        sound?.socket?.apply { disconnect();connect(address,audioPort) }
        val serialLink=checkNotNull(serial)
        val soundLink=checkNotNull(sound)
        serialLink.consumePacket = { b ->
            if(settings.networkCat && System.nanoTime()-lastCivRead<2_000_000_000L &&
                b.size>21 && b[16]==0xc1.toByte() && IcomLanProtocol.u16(b,17)==b.size-21) {
                check(civ.trySend(b.copyOfRange(21,b.size)).isSuccess) { "Network CAT receive overflow" }
            }
        }
        soundLink.consumePacket = { b ->
            if(b.size>24 && IcomLanProtocol.u16(b,4)==0) {
                val received=System.nanoTime()
                lastAudio=received
                val samples=IcomLanProtocol.pcm(b)
                for((data,gap) in reorder.offer(IcomLanProtocol.be(b).getShort(18).toInt() and 65535,samples)) {
                    val resumed=resumeTimeline.getAndSet(false)
                    val arrivalGap=previousPacketAt>0 && received-previousPacketAt>500_000_000L
                    val networkGap=(gap || arrivalGap) && !resumed
                    if(stableAudioAt==0L || networkGap) { stableAudioAt=received;audioPackets=0 }
                    if(previousPacketAt>0 && !resumed) {
                        val residual=kotlin.math.abs(received-previousPacketAt-previousPacketDuration)
                        jitterNanos=(7*jitterNanos+residual)/8
                    }
                    previousPacketAt=received;previousPacketDuration=data.size*1_000_000_000L/48000
                    audioPackets++
                    if(firstNanos==0L) firstNanos=nowNanos()
                    val timelineGap=gap || arrivalGap || resumed
                    if(timelineGap) {
                        if(networkGap) gapCount++
                        // The missing packet's sample count is unknown. Re-anchor an invalidated timeline;
                        // never invent PCM to fill an FT4 cycle or claim a radio-side sample timestamp.
                        firstNanos=nowNanos()-timeline*1_000_000_000L/48000
                    }
                    val chunk=TimestampedAudioChunk(data,48000,timeline,firstNanos+timeline*1_000_000_000L/48000,AudioSampleFormat.PCM_16,timelineGap)
                    check(pcm.tryEmit(chunk)) { "Network audio consumer overflow" }
                    timeline+=data.size
                    status.update { it.copy(receivingReady=true,transmittingReady=true,discontinuities=gapCount,
                        phase=RadioAudioConnectionPhase.READY,jitterMillis=jitterNanos/1_000_000L,
                        linkSelfCheckPassed=audioPackets>=20 && received-stableAudioAt>=1_000_000_000L &&
                            it.latencyMillis?.let { rtt -> rtt<=500 }==true && jitterNanos<=100_000_000L) }
                }
            }
        }
        status.value=RadioAudioState(route="IC-705 WLAN",generation=System.nanoTime(),phase=RadioAudioConnectionPhase.NEGOTIATING)
        serialLink.start();soundLink.start()
        workers.launch {
            if (settings.networkCat) serialReady.await()
            state.first { it.receivingReady }
            stage="streaming"
            trace("streaming started")
            ready.complete(Unit)
        }
    }
    suspend fun writeCiv(bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        check(settings.networkCat) { "WLAN CAT is disabled for this session" }
        lastCivRead=System.nanoTime()
        val link=checkNotNull(serial)
        link.send(link.packet(21+bytes.size).also {
            it[16]=0xc1.toByte(); IcomLanProtocol.le(it).putShort(17,bytes.size.toShort());
            IcomLanProtocol.be(it).putShort(19,(civSeq++).toShort());bytes.copyInto(it,21)
        });true
    }
    fun readCiv(): ByteArray { lastCivRead=System.nanoTime();return civ.tryReceive().getOrNull() ?: byteArrayOf() }
    suspend fun transmit(samples: FloatArray, rate: Int) = withContext(Dispatchers.IO) {
        require(rate==48000 && samples.all(Float::isFinite))
        check(state.value.transmittingReady && !closed)
        sending=true
        val start=System.nanoTime();var at=0
        try {
            while(at<samples.size) {
                currentCoroutineContext().ensureActive();check(sending && state.value.transmittingReady)
                val waitNanos=start+at*1_000_000_000L/rate-System.nanoTime()
                check(waitNanos > -100_000_000L) { "WLAN audio sender missed its deadline" }
                if(waitNanos>0) delay((waitNanos+999999)/1000000)
                val count=minOf(480,samples.size-at)
                val pcm=ByteArray(count*2);val buffer=IcomLanProtocol.le(pcm)
                repeat(count) { buffer.putShort((samples[at+it].coerceIn(-1f,1f)*32767).toInt().toShort()) }
                val link=checkNotNull(sound)
                val sequence=IcomLanProtocol.u16(link.packet(24+pcm.size),6)
                link.send(IcomLanProtocol.audio(link.id,link.remote,sequence,audioSeq++,pcm));at+=count
            }
            val remaining=start+samples.size*1_000_000_000L/rate-System.nanoTime()
            if(remaining>0) delay((remaining+999999)/1000000)
        } finally { sending=false;lastAudio=System.nanoTime();resumeTimeline.set(true) }
    }
    fun stopTransmit() { sending=false }
    @Synchronized fun close() {
        if(closed) return
        closed=true;sending=false
        ready.completeExceptionally(CancellationException("WLAN session closed"))
        control?.dispose();serial?.dispose();sound?.dispose()
        sessionJob.cancel();civ.close()
        status.update { it.copy(receivingReady=false,transmittingReady=false,linkSelfCheckPassed=false,
            phase=if(it.error==null) RadioAudioConnectionPhase.DISCONNECTED else RadioAudioConnectionPhase.FAILED) }
    }
}
