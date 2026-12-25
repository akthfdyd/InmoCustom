package kr.kro.evey.inmocustom

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 메인 화면에서 로그/도움말 화면이 열려 있는지. 회전해도 유지된다. */
class InfoNav : ViewModel() {
    var logOpen by mutableStateOf(false)
    var helpOpen by mutableStateOf(false)
}

private const val REPO_PHONE = "https://github.com/akthfdyd/InmoCustom"
private const val REPO_GLASSES = "https://github.com/akthfdyd/smart_glasses_overlay"
private const val GUIDE_DEV_MODE = "https://qiita.com/ksasao/items/973c6e672658f7f983bd"

/** 메인 화면 맨 아래의 이벤트 로그 카드. 최근 한 줄만 보이고, 누르면 전체 로그 화면으로 간다. */
@Composable
fun LogCard(onOpen: () -> Unit) {
    val logs by GlassController.log.collectAsStateWithLifecycle()
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.log_title), style = MaterialTheme.typography.titleMedium)
            Text(
                logs.lastOrNull() ?: stringResource(R.string.none),
                style = MaterialTheme.typography.bodySmall, maxLines = 1,
            )
            Text(stringResource(R.string.log_open_hint), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun LogScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val logs by GlassController.log.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(20.dp).padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(stringResource(R.string.log_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp))
        }
        if (logs.isEmpty()) {
            Text(stringResource(R.string.none), style = MaterialTheme.typography.bodyMedium)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(logs.asReversed()) { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/** 메인 화면 맨 아래의 도움말 카드. */
@Composable
fun HelpCard(onOpen: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.help_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.help_card_desc), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onOpen) { Text(stringResource(R.string.help_open)) }
        }
    }
}

@Composable
fun HelpScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(20.dp).padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(stringResource(R.string.help_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp))
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.help_dev_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.help_dev_steps), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.help_dev_note), style = MaterialTheme.typography.bodySmall)
                LinkText(stringResource(R.string.help_dev_guide), GUIDE_DEV_MODE)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.help_github_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.help_github_phone), style = MaterialTheme.typography.bodySmall)
                LinkText(REPO_PHONE, REPO_PHONE)
                Text(stringResource(R.string.help_github_glasses), style = MaterialTheme.typography.bodySmall)
                LinkText(REPO_GLASSES, REPO_GLASSES)
            }
        }
    }
}

@Composable
private fun LinkText(label: String, url: String) {
    val uri = LocalUriHandler.current
    Text(
        label,
        style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.Underline),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable { runCatching { uri.openUri(url) } }.padding(vertical = 4.dp),
    )
}
