package com.rtbishop.look4sat.feature.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.rtbishop.look4sat.core.presentation.SharedDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rtbishop.look4sat.core.presentation.R

private const val PROJECT = "https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit"
private const val ORIGINAL = "https://github.com/rt-bishop/Look4Sat"
private const val UPSTREAM = "https://github.com/atsunatsu/Look4Sat"
private const val OREKIT = "https://www.orekit.org/"

@Composable
internal fun CreditsPanel() {
    var details by rememberSaveable { mutableStateOf(0) }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.prefs_outro_title), Modifier.weight(1f).semantics { heading() },
                    style = type.titleLarge, fontWeight = FontWeight.SemiBold)
                OrbitMark()
            }
            MaintainerCredit()
            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = colors.outlineVariant)
            Text(stringResource(R.string.credit_thanks), Modifier.semantics { heading() },
                style = type.titleSmall, color = colors.onSurfaceVariant)
            UpstreamEditionCredit()
            CollaboratorCredits()
            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = colors.outlineVariant)
            Text(stringResource(R.string.credit_message), style = type.bodyMedium)
            Text("73 de BG5JSU", Modifier.align(Alignment.End).padding(top = 8.dp),
                style = type.titleSmall, fontFamily = FontFamily.Monospace, color = colors.primary)
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(onClick = { details = 1 }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    CreditLabel(R.drawable.ic_list, R.string.credit_details)
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth >= 560.dp && LocalDensity.current.fontScale <= 1.15f) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CreditLink(Modifier.weight(1f), R.drawable.ic_github, R.string.credit_projects) { details = 2 }
                            CreditLink(Modifier.weight(1f), R.drawable.ic_license, R.string.credit_license) { details = 3 }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CreditLink(Modifier.fillMaxWidth(), R.drawable.ic_github, R.string.credit_projects) { details = 2 }
                            CreditLink(Modifier.fillMaxWidth(), R.drawable.ic_license, R.string.credit_license) { details = 3 }
                        }
                    }
                }
            }
        }
    }
    if (details != 0) SharedDialog(
        title = stringResource(when (details) {
            1 -> R.string.credit_details
            2 -> R.string.credit_projects
            else -> R.string.credit_license
        }),
        onDismissRequest = { details = 0 },
        onCancel = { details = 0 },
        cancelText = stringResource(R.string.maintenance_back)
    ) { padding ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = padding, vertical = 12.dp)) {
            if (details == 1) FullCredits()
            if (details == 2) CreditSection(R.string.credit_projects) {
                Credit(stringResource(R.string.credit_home), url = PROJECT)
                Credit("BA7OPF (atsunatsu) / Look4Sat", url = UPSTREAM)
                Credit("FT4 / JTTY · mfsk-core-tx5dr (GPL-3.0)", url = "https://github.com/Iu-yang1/mfsk-core-tx5dr")
                Credit("Hipparchus · Apache-2.0", url = "https://github.com/Hipparchus-Math/hipparchus")
                Credit("Arty Bishop (rt-bishop)", R.string.credit_original, ORIGINAL)
                Credit("CS GROUP, Orekit, Hipparchus (Apache-2.0)", R.string.credit_orbits, OREKIT)
                Credit("JL1NIE (mfsk-core)", R.string.credit_mfsk, "https://github.com/jl1nie/mfsk-core")
                Credit("K1JT / WSJT-X", R.string.credit_wsjt, "https://wsjt.sourceforge.io/wsjtx.html")
                Credit("BBRSZY (ic-705-remote)", R.string.credit_wlan, "https://github.com/BBRSZY/ic-705-remote")
                Credit("David A. B. Johnson, Dave Moten (predict4java)", url = "https://github.com/davidmoten/predict4java")
                Credit("Alexandru Csete (Gpredict)", url = "https://github.com/csete/gpredict")
                Credit("xdsopl / Robot36", R.string.credit_sstv, "https://github.com/xdsopl/robot36")
            }
            if (details == 2) CreditSection(R.string.credit_data) {
                Credit("Dr. T. S. Kelso / CelesTrak", R.string.credit_tle, "https://celestrak.org/")
                Credit("NASA", R.string.credit_iss, "https://www.nasa.gov/international-space-station/")
                Credit("AMSAT", R.string.credit_amsat, "https://www.amsat.org/")
                Credit("Libre Space Foundation / SatNOGS", R.string.credit_satnogs, "https://satnogs.org/")
                Credit("ARRL / LoTW", R.string.credit_lotw, "https://lotw.arrl.org/")
                Credit("Wavelog", R.string.credit_log, "https://www.wavelog.org/")
                Credit("OpenStreetMap", R.string.credit_osm, "https://www.openstreetmap.org/copyright")
                Credit(stringResource(R.string.credit_tianditu), R.string.credit_maps, "https://www.tianditu.gov.cn/")
            }
            if (details == 3) CreditSection(R.string.credit_license) {
                Text(stringResource(R.string.credit_notice), style = MaterialTheme.typography.bodySmall)
                Credit(stringResource(R.string.credit_home), url = PROJECT)
                Credit("BA7OPF (atsunatsu) / Look4Sat", url = UPSTREAM)
                Credit("rt-bishop / Look4Sat", url = ORIGINAL)
                Credit("Orekit", url = OREKIT)
                Credit("GNU GPL v3.0", url = "https://www.gnu.org/licenses/gpl-3.0.html")
                OfflineLicenses()
            }
        }
    }
}

@Composable
private fun MaintainerCredit() {
    Credit("BG5JSU (Iu-yang1)", R.string.credit_maintainer, "https://github.com/Iu-yang1")
}

@Composable
private fun UpstreamEditionCredit() {
    Contributor("BA7OPF", R.string.credit_ba7opf, UPSTREAM)
}

@Composable
private fun CollaboratorCredits() {
    Contributor("BH2VSQ", R.string.credit_bh2vsq, "https://github.com/BH2VSQ")
    Contributor("BG7NTA", R.string.credit_bg7nta)
    Contributor("BA7NDZ", R.string.credit_ba7ndz)
}

@Composable
internal fun FullCredits() {
    CreditSection(R.string.credit_development, Modifier.testTag("credits.maintainer")) {
        MaintainerCredit()
        stringResource(R.string.credit_work).lineSequence().filter { it.isNotBlank() }.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("•", color = MaterialTheme.colorScheme.primary)
                Text(line.removePrefix("- "), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    CreditSection(R.string.credit_upstream, Modifier.testTag("credits.upstream")) {
        Credit("Arty Bishop (rt-bishop)", R.string.credit_original, ORIGINAL)
        UpstreamEditionCredit()
    }
    CreditSection(R.string.credit_thanks, Modifier.testTag("credits.collaborators")) {
        CollaboratorCredits()
    }
}

@Composable
private fun OrbitMark() {
    val ink = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(80.dp, 48.dp)) {
        val stroke = Stroke(1.3.dp.toPx())
        drawCircle(ink.copy(alpha = .12f), size.height * .36f)
        drawCircle(ink.copy(alpha = .6f), size.height * .36f, style = stroke)
        rotate(-23f) {
            drawOval(ink, Offset(size.width * .05f, size.height * .33f),
                size.copy(width = size.width * .9f, height = size.height * .34f), style = stroke)
            drawCircle(ink, 3.dp.toPx(), Offset(size.width * .95f, center.y))
        }
    }
}

@Composable
private fun Contributor(call: String, detail: Int, url: String? = null) {
    val link = creditLink(url)
    BoxWithConstraints(link.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 8.dp),
        contentAlignment = Alignment.CenterStart) {
        val scale = LocalDensity.current.fontScale
        val name: @Composable () -> Unit = {
            Text(call, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        }
        val description: @Composable () -> Unit = { Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium) }
        if (maxWidth < 260.dp * scale) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { name(); description() }
        } else {
            Row {
                Column(Modifier.width(76.dp * scale)) { name() }
                description()
            }
        }
    }
}

@Composable
private fun CreditSection(title: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(title), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        HorizontalDivider()
        content()
    }
}

@Composable
private fun creditLink(url: String?): Modifier {
    val uri = LocalUriHandler.current
    return if (url == null) Modifier else Modifier.clickable {
        try {
            uri.openUri(url)
        } catch (_: IllegalArgumentException) {
            // No browser is installed.
        }
    }
}

@Composable
private fun Credit(name: String, detail: Int? = null, url: String? = null) {
    Column(creditLink(url).fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 4.dp),
        verticalArrangement = Arrangement.Center) {
        Text(name, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        if (detail != null) Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CreditLink(modifier: Modifier, icon: Int, title: Int, open: () -> Unit) {
    OutlinedButton(onClick = open, modifier = modifier.heightIn(min = 48.dp)) { CreditLabel(icon, title) }
}

@Composable
private fun CreditLabel(icon: Int, title: Int) {
    Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp))
    Spacer(Modifier.width(8.dp))
    Text(stringResource(title))
}

@Composable
private fun OfflineLicenses() {
    val assets = LocalContext.current.assets
    var selected by rememberSaveable { mutableStateOf("") }
    val names by produceState(emptyList<String>(), assets) {
        value = withContext(Dispatchers.IO) { assets.list("licenses").orEmpty().sorted() }
    }
    for (name in names) {
        OutlinedButton(onClick = { selected = if (selected == name) "" else name }, modifier = Modifier.fillMaxWidth()) {
            Text(name.removeSuffix(".txt"))
        }
        if (name == selected) {
            val body by produceState("", name) {
                value = withContext(Dispatchers.IO) {
                    assets.open("licenses/$name").bufferedReader().use { it.readText() }
                }
            }
            SelectionContainer { Text(body, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
