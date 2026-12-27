package kr.kro.evey.inmocustom

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

/** LIVE 대화 화면들의 상태. 회전해도 유지된다. */
class LiveModel : ViewModel() {
    var settingsOpen by mutableStateOf(false)
    var chatOpen by mutableStateOf(false)

    var input by mutableStateOf("")
    var checking by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var menuOpen by mutableStateOf(false)
    var asking by mutableStateOf(false)
    var askFailed by mutableStateOf(false)

    /** 설정값이 바뀌면 화면을 다시 그리기 위한 값. */
    var version by mutableStateOf(0)

    fun toggle(start: Boolean) {
        asking = true
        askFailed = false
        viewModelScope.launch {
            GlassService.start(Lang.app) // 글래스가 다시 붙어 올 서버가 떠 있어야 한다
            askFailed = !LiveBridge.ask(Lang.app, start)
            asking = false
        }
    }

    /** 모델 목록을 받아 키를 확인한다. 유효한 키만 저장한다. */
    fun loadModels(key: String, settings: LiveSettings) {
        error = null
        if (!LiveSettings.isKeyText(key)) { error = Lang.s(R.string.gemini_bad_text); return }
        checking = true
        GeminiHttp.models(key, Handler(Looper.getMainLooper())) { result ->
            checking = false
            result.onSuccess {
                settings.key = key
                settings.models = it
                input = ""
                version++
            }.onFailure { error = it.message }
        }
    }
}

/** 메인 화면의 LIVE 대화 카드. */
@Composable
fun LiveCard(connected: Boolean) {
    val model: LiveModel = viewModel()
    val settings = LiveSettings(LocalContext.current)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.live_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.live_desc), style = MaterialTheme.typography.bodySmall)
            val active = LiveBridge.active
            Button(
                onClick = { if (active) LiveBridge.stop() else model.toggle(true) },
                enabled = active || (connected && settings.hasKey && !model.asking),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(if (active) R.string.live_stop else R.string.live_start)) }
            if (active && settings.photoInterval < 0) {
                OutlinedButton(
                    onClick = { LiveBridge.sendPhoto() }, enabled = !LiveBridge.sendingPhoto,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(if (LiveBridge.sendingPhoto) R.string.live_photo_sending else R.string.live_photo)) }
            }
            if (!settings.hasKey) Text(stringResource(R.string.live_no_key), style = MaterialTheme.typography.bodySmall)
            if (model.askFailed) Text(stringResource(R.string.share_failed), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { model.chatOpen = true }) { Text(stringResource(R.string.chat_title)) }
                OutlinedButton(onClick = { model.settingsOpen = true }) { Text(stringResource(R.string.settings_title)) }
            }
        }
    }
}

@Composable
fun LiveSettingsScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val model: LiveModel = viewModel()
    val settings = LiveSettings(LocalContext.current)
    model.version // 값이 바뀌면 다시 읽는다
    fun changed() { model.version++ }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(20.dp).padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(stringResource(R.string.live_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp))
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Gemini", style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.gemini_note), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = model.input,
                    onValueChange = { model.input = it },
                    label = { Text(stringResource(if (settings.hasKey) R.string.gemini_key_saved else R.string.gemini_key)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !model.checking && model.input.isNotBlank(),
                        onClick = { model.loadModels(model.input.trim(), settings) },
                    ) { Text(stringResource(if (model.checking) R.string.gemini_checking else R.string.save)) }
                    if (settings.hasKey) OutlinedButton(onClick = { settings.key = ""; model.error = null; changed() }) {
                        Text(stringResource(R.string.delete))
                    }
                }
                model.error?.let {
                    Text(stringResource(R.string.gemini_failed, it), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.model_live), style = MaterialTheme.typography.labelMedium)
                Box {
                    OutlinedButton(
                        onClick = {
                            model.menuOpen = true
                            if (settings.hasKey && settings.models.isEmpty()) model.loadModels(settings.key, settings)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(settings.model, Modifier.weight(1f)); Text("▾") }
                    DropdownMenu(expanded = model.menuOpen, onDismissRequest = { model.menuOpen = false }) {
                        settings.models.forEach { name ->
                            DropdownMenuItem(text = { Text(name) }, onClick = {
                                settings.model = name
                                model.menuOpen = false
                                changed()
                            })
                        }
                    }
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.photo_interval), style = MaterialTheme.typography.titleMedium)
                listOf(
                    -1 to R.string.interval_none, 0 to R.string.interval_continuous,
                    10 to R.string.interval_10, 30 to R.string.interval_30,
                ).forEach { (seconds, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = settings.photoInterval == seconds, onClick = { settings.photoInterval = seconds; changed() })
                        Text(stringResource(label))
                    }
                }
                Toggle(R.string.voice_photo, R.string.voice_photo_note, settings.voicePhoto) { settings.voicePhoto = it; changed() }
                Toggle(R.string.web_search, R.string.web_search_note, settings.webSearch) { settings.webSearch = it; changed() }
            }
        }
    }
}

@Composable
private fun Toggle(title: Int, note: Int, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = set)
    }
    Text(stringResource(note), style = MaterialTheme.typography.bodySmall)
}
