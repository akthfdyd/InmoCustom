package kr.kro.evey.inmocustom

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 네이버지도 길안내를 글래스에 표시하는 on/off. */
@Composable
fun NaviTestCard() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(Prefs.naviBridge(ctx)) }
    val info by NaviBridge.info.collectAsStateWithLifecycle()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.navi_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = on, onCheckedChange = { on = it; Prefs.setNaviBridge(ctx, it); if (!it) NaviBridge.stop() })
            }
            Text(
                stringResource(R.string.navi_desc),
                style = MaterialTheme.typography.bodySmall
            )
            var mode by remember { mutableStateOf(Prefs.naviMode(ctx)) }
            Text(stringResource(R.string.notif_mode_title), style = MaterialTheme.typography.labelLarge)
            OptionRow(selected = mode == "glass", label = stringResource(R.string.navi_mode_glass)) { mode = "glass"; Prefs.setNaviMode(ctx, "glass") }
            OptionRow(selected = mode == "overlay", label = stringResource(R.string.navi_mode_overlay)) { mode = "overlay"; Prefs.setNaviMode(ctx, "overlay") }
            if (info.isNotEmpty()) Text(info, style = MaterialTheme.typography.bodySmall)
        }
    }
}
