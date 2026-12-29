package kr.kro.evey.inmocustom

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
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
    var cameraOpen by mutableStateOf(false)
    var currentOpen by mutableStateOf(false)
    /** '현재 대화'를 연 대화방. 대화가 끝난 뒤에도 그 방을 보여 준다. */
    var currentRoom = 0L
    var draft by mutableStateOf("")
    val currentList = LazyListState()

    var input by mutableStateOf("")
    var checking by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var menuOpen by mutableStateOf(false)
    /** 열려 있는 통역 설정 목록(제목 리소스). 0 이면 없음. */
    var choice by mutableStateOf(0)
    var asking by mutableStateOf(false)
    var askFailed by mutableStateOf(false)

    /** 설정값이 바뀌면 화면을 다시 그리기 위한 값. */
    var version by mutableStateOf(0)

    fun start(kind: LiveMode) {
        asking = true
        askFailed = false
        val settings = LiveSettings(Lang.app)
        viewModelScope.launch {
            GlassService.start(Lang.app) // 글래스가 다시 붙어 올 서버가 떠 있어야 한다
            if (settings.phoneMic && (kind == LiveMode.TRANSLATE || kind == LiveMode.DUPLEX))
                ContextCompat.startForegroundService(Lang.app, GlassService.micIntent(Lang.app, true))
            askFailed = !LiveBridge.ask(Lang.app, true, kind)
            if (askFailed && settings.phoneMic) runCatching { Lang.app.startService(GlassService.micIntent(Lang.app, false)) }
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
                settings.models = it.live
                settings.translateModels = it.translate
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
            val active = LiveBridge.active && LiveBridge.mode == LiveMode.TALK
            Button(
                onClick = { if (active) LiveBridge.stop() else model.start(LiveMode.TALK) },
                enabled = active || (connected && settings.hasKey && !model.asking && !LiveBridge.active),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(if (active) R.string.live_stop else R.string.live_start)) }
            if (active) {
                OutlinedButton(
                    onClick = { model.currentRoom = Chat.room; model.currentOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.chat_current)) }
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
                Text(stringResource(R.string.translate_title), style = MaterialTheme.typography.titleMedium)
                Choice(model, R.string.model_translate, settings.translateModels.map { it to it }, settings.translateModel,
                    onOpen = { if (settings.hasKey && settings.translateModels.isEmpty()) model.loadModels(settings.key, settings) },
                ) { settings.translateModel = it; changed() }
                Choice(model, R.string.my_language, LiveSettings.languages, settings.myLanguage) { settings.myLanguage = it; changed() }
                Choice(model, R.string.their_language, LiveSettings.languages, settings.theirLanguage) { settings.theirLanguage = it; changed() }
                val female = stringResource(R.string.voice_female)
                val male = stringResource(R.string.voice_male)
                Choice(model, R.string.translate_voice,
                    LiveSettings.voices.mapIndexed { i, name -> name to "$name (${if (i < 4) female else male})" } +
                        (LiveSettings.SPEAKER_VOICE to stringResource(R.string.voice_speaker)),
                    settings.voiceChoice,
                ) { settings.voiceChoice = it; changed() }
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

/** 통역 카드: 세 가지 통역의 시작/종료와 상대방 말을 들을 마이크. */
@Composable
fun TranslateCard(connected: Boolean) {
    val context = LocalContext.current
    val model: LiveModel = viewModel()
    val settings = LiveSettings(context)
    model.version
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        settings.phoneMic = granted
        model.version++
    }
    fun granted() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.translate_title), style = MaterialTheme.typography.titleMedium)
            listOf(
                Triple(LiveMode.TRANSLATE, R.string.translate_start, R.string.translate_stop),
                Triple(LiveMode.INTERPRET, R.string.interpret_start, R.string.interpret_stop),
                Triple(LiveMode.DUPLEX, R.string.duplex_start, R.string.duplex_stop),
            ).forEach { (kind, start, stop) ->
                val running = LiveBridge.active && LiveBridge.mode == kind
                Button(
                    onClick = { if (running) LiveBridge.stop() else model.start(kind) },
                    enabled = running || (connected && settings.hasKey && !model.asking && !LiveBridge.active),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(if (running) stop else start)) }
            }
            Text(stringResource(R.string.mic_source), style = MaterialTheme.typography.labelMedium)
            val phone = settings.phoneMic && granted()
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = !phone, enabled = !LiveBridge.active, onClick = { settings.phoneMic = false; model.version++ })
                Text(stringResource(R.string.mic_glasses), Modifier.padding(end = 16.dp))
                RadioButton(selected = phone, enabled = !LiveBridge.active, onClick = {
                    if (granted()) { settings.phoneMic = true; model.version++ }
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                })
                Text(stringResource(R.string.mic_phone))
            }
            Text(stringResource(R.string.mic_source_note), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Choice(
    model: LiveModel, title: Int, options: List<Pair<String, String>>, selected: String,
    onOpen: () -> Unit = {}, set: (String) -> Unit,
) {
    Text(stringResource(title), style = MaterialTheme.typography.labelMedium)
    Box {
        OutlinedButton(onClick = { model.choice = title; onOpen() }, modifier = Modifier.fillMaxWidth()) {
            Text(options.firstOrNull { it.first == selected }?.second ?: selected, Modifier.weight(1f)); Text("▾")
        }
        DropdownMenu(expanded = model.choice == title, onDismissRequest = { model.choice = 0 }) {
            options.forEach { (value, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { model.choice = 0; set(value) })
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
