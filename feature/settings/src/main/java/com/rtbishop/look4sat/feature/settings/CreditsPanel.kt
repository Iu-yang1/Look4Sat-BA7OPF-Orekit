package com.rtbishop.look4sat.feature.settings

import androidx.compose.foundation.clickable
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.prefs_outro_title), style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary)
        CreditSection(R.string.credit_development, true) {
            Credit("BG5JSU (Iu-yang1)", R.string.credit_maintainer, "https://github.com/Iu-yang1")
            Text(stringResource(R.string.credit_work), style = MaterialTheme.typography.bodySmall)
        }
        CreditSection(R.string.credit_thanks, true) {
            Credit("BA7OPF (atsunatsu)", R.string.credit_ba7opf, UPSTREAM)
            Credit("BH2VSQ", R.string.credit_bh2vsq, "https://github.com/BH2VSQ")
            Credit("BG7NTA", R.string.credit_bg7nta)
            Credit("BA7NDZ", R.string.credit_ba7ndz)
        }
        CreditSection(R.string.credit_projects) {
            Credit("Arty Bishop (rt-bishop)", R.string.credit_original, ORIGINAL)
            Credit("CS GROUP, Orekit, Hipparchus (Apache-2.0)", R.string.credit_orbits, OREKIT)
            Credit("JL1NIE (mfsk-core)", R.string.credit_mfsk, "https://github.com/jl1nie/mfsk-core")
            Credit("K1JT / WSJT-X", R.string.credit_wsjt, "https://wsjt.sourceforge.io/wsjtx.html")
            Credit("BBRSZY (ic-705-remote)", R.string.credit_wlan, "https://github.com/BBRSZY/ic-705-remote")
            Credit("David A. B. Johnson, Dave Moten (predict4java)", url = "https://github.com/davidmoten/predict4java")
            Credit("Alexandru Csete (Gpredict)", url = "https://github.com/csete/gpredict")
            Credit("xdsopl / Robot36", R.string.credit_sstv, "https://github.com/xdsopl/robot36")
        }
        CreditSection(R.string.credit_data) {
            Credit("Dr. T. S. Kelso / CelesTrak", R.string.credit_tle, "https://celestrak.org/")
            Credit("NASA", R.string.credit_iss, "https://www.nasa.gov/international-space-station/")
            Credit("AMSAT", R.string.credit_amsat, "https://www.amsat.org/")
            Credit("Libre Space Foundation / SatNOGS", R.string.credit_satnogs, "https://satnogs.org/")
            Credit("ARRL / LoTW", R.string.credit_lotw, "https://lotw.arrl.org/")
            Credit("Wavelog", R.string.credit_log, "https://www.wavelog.org/")
            Credit("OpenStreetMap", R.string.credit_osm, "https://www.openstreetmap.org/copyright")
            Credit(stringResource(R.string.credit_tianditu), R.string.credit_maps, "https://www.tianditu.gov.cn/")
        }
        CreditSection(R.string.credit_community, true) {
            Text(stringResource(R.string.credit_message), style = MaterialTheme.typography.bodyMedium)
            Credit("73 de BG5JSU")
        }
        CreditSection(R.string.credit_license) {
            Text(stringResource(R.string.credit_notice), style = MaterialTheme.typography.bodySmall)
            Credit(stringResource(R.string.credit_home), url = PROJECT)
            Credit("BA7OPF / Look4Sat", url = UPSTREAM)
            Credit("rt-bishop / Look4Sat", url = ORIGINAL)
            Credit("Orekit", url = OREKIT)
            Credit("GNU GPL v3.0", url = "https://www.gnu.org/licenses/gpl-3.0.html")
        }
    }
}

@Composable
private fun CreditSection(title: Int, initial: Boolean = false, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(initial) }
    CollapsibleSettingsSection(title, expanded, { expanded = !expanded }) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            content()
        }
    }
}

@Composable
private fun Credit(name: String, detail: Int? = null, url: String? = null) {
    val uri = LocalUriHandler.current
    val link = if (url == null) Modifier else Modifier.clickable {
        try {
            uri.openUri(url)
        } catch (_: IllegalArgumentException) {
            // No browser is installed.
        }
    }
    Column(link.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(name, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        if (detail != null) Text(stringResource(detail), style = MaterialTheme.typography.bodySmall)
    }
}
