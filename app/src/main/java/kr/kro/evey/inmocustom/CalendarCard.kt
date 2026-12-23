package kr.kro.evey.inmocustom

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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

/** 폰 캘린더를 글래스 오버레이 앱으로 보내는 on/off. */
@Composable
fun CalendarCard() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(CalendarPush.enabled(ctx)) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        denied = !ok
        on = ok
        Prefs.setCalendarPush(ctx, ok)
        if (ok) CalendarPush.pushSoon(ctx)
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.cal_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = on, onCheckedChange = { want ->
                    denied = false
                    if (!want) { on = false; Prefs.setCalendarPush(ctx, false) }
                    else if (CalendarPush.hasPermission(ctx)) { on = true; Prefs.setCalendarPush(ctx, true); CalendarPush.pushSoon(ctx) }
                    else launcher.launch(android.Manifest.permission.READ_CALENDAR)
                })
            }
            Text(stringResource(R.string.cal_desc), style = MaterialTheme.typography.bodySmall)
            if (denied) Text(stringResource(R.string.cal_denied), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}
