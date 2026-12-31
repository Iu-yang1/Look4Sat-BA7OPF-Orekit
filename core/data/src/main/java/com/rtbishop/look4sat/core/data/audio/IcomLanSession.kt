/* Protocol adapted from wfview, GPL-3.0; see IcomLanProtocol.kt for pinned source. */
package com.rtbishop.look4sat.core.data.audio

import com.rtbishop.look4sat.core.domain.audio.*
import com.rtbishop.look4sat.core.data.audio.IcomLanProtocol.AUDIO_RATE
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.net.*
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

internal fun resampleForRadio(samples: FloatArray, rate: Int): FloatArray {
    val converter=StreamingAudioResampler(rate,AUDIO_RATE)
    return converter.process(samples) + converter.finish()
}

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
    private val tokenRequest=1 + SecureRandom().nextInt(65534)
    private var inner=0x30 // wfview icomUdpBase::authSeq
    private val serialReady = CompletableDeferred<Unit>()
    private var login: ByteArray? = null
    private var loginStartedAt = 0L
    private var loginSentAt = 0L
    private var loginRetries = 0
    @Volatile private var stage = "discovery"
    private var connInfo: ByteArray?=null
    private var confirmedAt=0L
    private var authenticated=false
    private var streamRequested=false
    private var streamsStarted=false
    private var lastRenew=0L
    private var timeline=0L
    private var firstNanos=0L
    private val audioReady=CompletableDeferred<Unit>()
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
            serial=Link(address,0) { }
            sound=Link(address,0) { }
            trace("discovery UDP port=${settings.controlPort} local=${control?.socket?.localAddress?.hostAddress}")
            checkNotNull(control).start()
            if (withTimeoutOrNull(30_000) { ready.await() } == null) {
                trace("timeout phase=$stage control=${control?.summary()} civ=${serial?.summary()} audio=${sound?.summary()}")
                error("IC-705 WLAN timed out during $stage")
            }
        } catch (e: Exception) {
            trace("failed phase=$stage ${e.javaClass.simpleName} control=${control?.summary()}")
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
                if (port != 0) it.connect(address, port)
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
            lastPing=System.nanoTime()
            trace("$channelName ready attempts=$readyAttempts")
            if (this === control) sendLogin()
            if (this === serial) openCiv(this)
            if (this === sound) audioReady.complete(Unit)
        }
        val id = SecureRandom().nextInt().let { if (it == 0) 1 else it }
        @Volatile var remote=0
        private val seq=AtomicInteger(1)
        @Volatile private var received=System.nanoTime()
        fun resetHeartbeat() { received=System.nanoTime() }
        private var lastPing=0L
        private var lastHello=0L
        private var phaseStart=0L
        private var pingSequence=0
        private var connected=false
        private var acknowledged=false
        private val history=linkedMapOf<Int,ByteArray>()
        private val historyRetries=mutableMapOf<Int,Int>()
        fun nextSequence() = seq.getAndUpdate { if (it == 65535) 1 else it+1 }
        fun packet(size: Int,type: Int=0) = IcomLanProtocol.header(size,id,remote,nextSequence(),type)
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
            phaseStart = System.nanoTime()
            try {
                val buffer=ByteArray(65507)
                while(isActive && !closed) {
                    val now=System.nanoTime()
                    if (!acknowledged && now-phaseStart > 5_000_000_000L) {
                        error("IC-705 $channelName timeout: " + if (connected) "no READY" else "no I_AM_HERE")
                    }
                    if (!acknowledged && now-lastHello > 400_000_000L) {
                        if (connected) {
                            send(untracked(16,6,1))
                            readyAttempts++
                        } else send(untracked(16,3))
                        lastHello=now
                    }
                    if (this@Link === control && !streamsStarted) {
                        if (login != null && now-loginStartedAt > 5_000_000_000L)
                            error("IC-705 WLAN: no login response")
                        if (authenticated && now-confirmedAt > 6_000_000_000L)
                            error("IC-705 WLAN: no stream status after ConnInfo")
                    }
                    if (this@Link === control && authenticated && !streamRequested &&
                        now-confirmedAt >= 600_000_000L) requestStreams()
                    if (this@Link === control && !authenticated && loginRetries < 3 &&
                        now-loginSentAt > 1_000_000_000L) {
                        login?.let {
                            send(it)
                            loginRetries++
                            loginSentAt=now
                        }
                    }
                    if(ready.isCompleted && acknowledged && now-lastPing>500_000_000L) {
                        send(untracked(21,7,pingSequence++).also { IcomLanProtocol.le(it).putInt(17,(now/1_000_000).toInt()) })
                        lastPing=now
                    }
                    if(ready.isCompleted && acknowledged && this@Link===control && now-received>5_000_000_000L) error("WLAN connection timed out during $stage")
                    if(this@Link===sound && lastAudio!=0L && !sending && now-lastAudio>3_000_000_000L) error("WLAN audio stream stopped")
                    try {
                        val datagram=DatagramPacket(buffer,buffer.size); socket.receive(datagram)
                        val b=buffer.copyOf(datagram.length)
                        datagrams++
                        if (datagrams == 1) trace("$channelName first UDP bytes=${b.size} type=${if (b.size>=6) IcomLanProtocol.u16(b,4) else -1}")
                        if(!IcomLanProtocol.valid(b)) continue
                        val p=IcomLanProtocol.le(b)
                        // Firmware can address substream replies to another channel of this session.
                        // The connected UDP socket already enforces the negotiated radio IP and port.
                        val destination=p.getInt(12)
                        if (destination!=0 && destination!=id && destination!=control?.id &&
                            destination!=serial?.id && destination!=sound?.id) continue
                        if(remote!=0 && p.getInt(8)!=remote) continue
                        received=System.nanoTime()
                        val type = IcomLanProtocol.u16(b,4)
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
                                    IcomLanProtocol.le(reply).putInt(0,21).putInt(8,id).putInt(12,remote);reply[16]=1
                                }) else if(this@Link===control) {
                                    val sent=p.getInt(17).toLong() and 0xffffffffL
                                    val rtt=((received/1_000_000L)-sent) and 0xffffffffL
                                    if(rtt<=5000) status.update { it.copy(latencyMillis=rtt) }
                                }
                            }
                        }
                        if(type==0 && acknowledged) consumePacket(b)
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
            if (remote != 0) runCatching { val b=untracked(16,5);socket.send(DatagramPacket(b,b.size)) }
            socket.close()
            synchronized(this) { history.clear();historyRetries.clear() }
        }
    }
    private fun auth(size: Int, request: Int): ByteArray {
        val link=checkNotNull(control)
        return IcomLanProtocol.auth(size,link.id,link.remote,link.nextSequence(),inner++,request,tokenRequest,token)
    }
    private fun sendToken(request: Int) {
        checkNotNull(control).send(auth(64,request),true)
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
            loginStartedAt=loginSentAt
        },true)
    }
    private fun controlPacket(b: ByteArray) {
        if(b.size==96) {
            trace("login response received")
            if(authenticated || login == null) return
            val result = IcomLanProtocol.be(b).getInt(48)
            check(result == 0) { "Icom network login rejected (0x${result.toUInt().toString(16)})" }
            // The 0x60 reply supplies a rig token. Some radios leave local_token zero.
            val echo = IcomLanProtocol.be(b).getShort(26).toInt() and 65535
            if (echo != 0 && echo != tokenRequest) return
            token=IcomLanProtocol.be(b).getInt(28)
            login=null
            authenticated=true
            stage="ConnInfo"
            status.update { it.copy(phase=RadioAudioConnectionPhase.NEGOTIATING) }
            sendToken(2)
            sendToken(5)
            confirmedAt=System.nanoTime()
            lastRenew=confirmedAt
        } else if (b.size==144 && !streamsStarted) {
            check(b[96].toInt()==0) { "IC-705 busy; disconnect the other client and retry" }
            connInfo=b
            trace("ConnInfo received")
        } else if(b.size==80) {
            if(!authenticated || !streamRequested) return
            check(IcomLanProtocol.be(b).getInt(48)==0 && b[64]==0.toByte()) { "Radio rejected or closed the audio stream" }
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
        if(authenticated && connInfo!=null && !streamRequested) requestStreams()
    }
    private fun requestStreams() {
        stage="stream negotiation"
        val request=auth(144,3)
        val info=connInfo
        if (info != null) {
            // Echo the entire radio identity block and its 32-byte name.
            info.copyInto(request,32,32,96)
        } else {
            request[38]=0x10
            request[39]=0x80.toByte()
            request[40]=2
            request[45]=1
        }
        IcomLanProtocol.credential(credentials.first).copyInto(request,96)
        request[112]=1;request[113]=1;request[114]=4;request[115]=4
        IcomLanProtocol.be(request).putInt(116,AUDIO_RATE).putInt(120,AUDIO_RATE)
            .putInt(124,checkNotNull(serial).socket.localPort).putInt(128,checkNotNull(sound).socket.localPort).putInt(132,240)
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
        serial?.socket?.connect(address,civPort)
        sound?.socket?.connect(address,audioPort)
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
                    previousPacketAt=received;previousPacketDuration=data.size*1_000_000_000L/AUDIO_RATE
                    audioPackets++
                    if(firstNanos==0L) firstNanos=nowNanos()
                    val timelineGap=gap || arrivalGap || resumed
                    if(timelineGap) {
                        if(networkGap) gapCount++
                        // The missing packet's sample count is unknown. Re-anchor an invalidated timeline;
                        // never invent PCM to fill an FT4 cycle or claim a radio-side sample timestamp.
                        firstNanos=nowNanos()-timeline*1_000_000_000L/AUDIO_RATE
                    }
                    val chunk=TimestampedAudioChunk(data,AUDIO_RATE,timeline,firstNanos+timeline*1_000_000_000L/AUDIO_RATE,AudioSampleFormat.PCM_16,timelineGap)
                    check(pcm.tryEmit(chunk)) { "Network audio consumer overflow" }
                    timeline+=data.size
                    status.update { if (closed || it.error != null) it else it.copy(receivingReady=true,transmittingReady=true,discontinuities=gapCount,
                        phase=RadioAudioConnectionPhase.READY,jitterMillis=jitterNanos/1_000_000L,
                        linkSelfCheckPassed=audioPackets>=20 && received-stableAudioAt>=1_000_000_000L &&
                            it.latencyMillis?.let { rtt -> rtt<=500 }==true && jitterNanos<=100_000_000L) }
                }
            }
        }
        status.value=RadioAudioState(route="IC-705 WLAN",generation=System.nanoTime(),phase=RadioAudioConnectionPhase.NEGOTIATING)
        stage="CI-V startup"
        serialLink.start()
        workers.launch {
            serialReady.await()
            stage="audio startup"
            soundLink.start()
            audioReady.await()
            control?.resetHeartbeat()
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
        require(rate in setOf(48000, AUDIO_RATE) && samples.all(Float::isFinite))
        val wire = if (rate == AUDIO_RATE) samples else resampleForRadio(samples,rate)
        check(state.value.transmittingReady && !closed)
        sending=true
        val start=System.nanoTime();var at=0
        try {
            while(at<wire.size) {
                currentCoroutineContext().ensureActive();check(sending && state.value.transmittingReady)
                val waitNanos=start+at*1_000_000_000L/AUDIO_RATE-System.nanoTime()
                check(waitNanos > -100_000_000L) { "WLAN audio sender missed its deadline" }
                if(waitNanos>0) delay((waitNanos+999999)/1000000)
                val count=minOf(AUDIO_RATE/100,wire.size-at)
                val pcm=ByteArray(count*2);val buffer=IcomLanProtocol.le(pcm)
                repeat(count) { buffer.putShort((wire[at+it].coerceIn(-1f,1f)*32767).toInt().toShort()) }
                val link=checkNotNull(sound)
                val sequence=link.nextSequence()
                link.send(IcomLanProtocol.audio(link.id,link.remote,sequence,sequence,pcm));at+=count
            }
            val remaining=start+wire.size*1_000_000_000L/AUDIO_RATE-System.nanoTime()
            if(remaining>0) delay((remaining+999999)/1000000)
        } finally { sending=false;lastAudio=System.nanoTime();resumeTimeline.set(true) }
    }
    fun stopTransmit() { sending=false }
    @Synchronized fun close() {
        if(closed) return
        sending=false
        if (serialReady.isCompleted) runCatching {
            val link=checkNotNull(serial)
            link.send(link.packet(22).also {
                IcomLanProtocol.le(it).putShort(16,0x01c0)
                IcomLanProtocol.be(it).putShort(19,(civSeq++).toShort())
            })
        }
        serial?.dispose()
        sound?.dispose()
        if (authenticated) runCatching { sendToken(1) }
        closed=true
        ready.completeExceptionally(CancellationException("WLAN session closed"))
        control?.dispose()
        sessionJob.cancel();civ.close()
        status.update { it.copy(receivingReady=false,transmittingReady=false,linkSelfCheckPassed=false,
            phase=if(it.error==null) RadioAudioConnectionPhase.DISCONNECTED else RadioAudioConnectionPhase.FAILED) }
    }
}
