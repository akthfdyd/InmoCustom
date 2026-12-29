package kr.kro.evey.inmocustom

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.view.WindowCompat
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Lang.wrap(newBase))
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleNaviExtra(intent) }
    // 개발용: adb shell am start ... --ei navicap_from 0 --ei navicap_to 40
    // 릴리스 빌드에서는 막아, 다른 앱이 인텐트로 글래스에 가짜 내비 신호를 보내지 못하게 한다.
    private fun handleNaviExtra(i: Intent?) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val a = i?.getIntExtra("navicap_from", -1) ?: -1
        if (a >= 0) NaviCapture.start(a, i!!.getIntExtra("navicap_to", a))
        i?.getStringExtra("linktest")?.let { LinkTest.run(this, it) }
        i?.getStringExtra("linknotify")?.let { LinkTest.notify(this, it) }
        i?.getStringExtra("linknavi")?.let { LinkTest.navi(this, it) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // 언어 변경 등으로 재생성돼도 시스템바를 매번 투명하게 맞춘다
        super.onCreate(savedInstanceState)
        handleNaviExtra(intent)
        GlassController.init(this)
        publishShareShortcut(this) // 언어를 바꾸면 액티비티가 다시 만들어져 라벨도 갱신된다
        // "연결 유지"가 켜져 있는데 서비스가 죽어 있으면(자동 시작 제한 등) 앱을 여는 순간 복구
        if (Prefs.wanted(this) && hasBtPermission(this)) runCatching { GlassService.start(this) }
        setContent {
            var themeMode by remember { mutableStateOf(Prefs.theme(this@MainActivity)) }
            val dark = when (themeMode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            val view = LocalView.current
            SideEffect { // 상태바/내비바 아이콘 색을 테마에 맞춘다
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            // 언어 변경은 액티비티를 다시 만들지 않고 화면이 읽는 리소스만 바꿔 끼운다(재생성 시 상태바가 깨지는 기기가 있음)
            var lang by remember { mutableStateOf(Prefs.lang(this@MainActivity)) }
            val langCtx = remember(lang) {
                val res = Lang.wrap(this@MainActivity).resources
                object : ContextWrapper(this@MainActivity) { override fun getResources() = res }
            }
            CompositionLocalProvider(
                LocalContext provides langCtx,
                LocalConfiguration provides langCtx.resources.configuration,
            ) {
                MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                    Surface(Modifier.fillMaxSize()) {
                        Screen(
                            themeMode = themeMode,
                            onTheme = { themeMode = it; Prefs.setTheme(this@MainActivity, it) },
                            onLang = { Prefs.setLang(this@MainActivity, it); lang = it },
                        )
                    }
                }
            }
        }
    }
}

private fun hasBtPermission(ctx: Context) =
    Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

private fun listenerEnabled(ctx: Context) =
    Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
        ?.contains(ctx.packageName) == true

@Composable
private fun Screen(themeMode: String, onTheme: (String) -> Unit, onLang: (String) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val st by GlassController.state.collectAsStateWithLifecycle()

    var btOk by remember { mutableStateOf(hasBtPermission(ctx)) }
    var wanted by remember { mutableStateOf(Prefs.wanted(ctx)) }
    var forward by remember { mutableStateOf(Prefs.forwardNotifications(ctx)) }
    var address by remember { mutableStateOf(Prefs.address(ctx)) }
    var listener by remember { mutableStateOf(listenerEnabled(ctx)) }
    var tick by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf(false) }
    val filesNav: FilesNav = androidx.lifecycle.viewmodel.compose.viewModel()
    val infoNav: InfoNav = androidx.lifecycle.viewmodel.compose.viewModel()
    var settings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) } // 언어 변경으로 액티비티가 재생성돼도 설정 화면 유지

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        btOk = hasBtPermission(ctx)
    }

    // 설정 화면 다녀온 뒤 상태 갱신 + 재시도 카운트다운
    LaunchedEffect(Unit) {
        while (true) { delay(1000); tick++; listener = listenerEnabled(ctx); btOk = hasBtPermission(ctx) }
    }

    val bonded = remember(btOk, tick / 5) { bondedDevices(ctx, btOk) }
    LaunchedEffect(bonded) {
        if (address == null) {
            bonded.firstOrNull { it.second.startsWith("INMO", ignoreCase = true) }?.let {
                address = it.first; Prefs.setAddress(ctx, it.first)
            }
        }
    }

    if (remote) {
        RemoteScreen(onBack = { remote = false })
        return
    }
    if (filesNav.open) {
        FilesScreen(onBack = { filesNav.open = false })
        return
    }
    val liveModel: LiveModel = androidx.lifecycle.viewmodel.compose.viewModel()
    if (liveModel.settingsOpen) {
        LiveSettingsScreen(onBack = { liveModel.settingsOpen = false })
        return
    }
    if (liveModel.cameraOpen) {
        PhoneCameraScreen(onBack = { liveModel.cameraOpen = false })
        return
    }
    if (liveModel.currentOpen) {
        CurrentChatScreen(onBack = { liveModel.currentOpen = false })
        return
    }
    if (liveModel.chatOpen) {
        ChatScreen(onBack = { liveModel.chatOpen = false })
        return
    }
    if (infoNav.logOpen) {
        LogScreen(onBack = { infoNav.logOpen = false })
        return
    }
    if (infoNav.helpOpen) {
        HelpScreen(onBack = { infoNav.helpOpen = false })
        return
    }
    if (settings) {
        BackHandler { settings = false }
        SettingsScreen(themeMode, onTheme, Prefs.lang(ctx), onLang, onBack = { settings = false })
        return
    }
    if (picking) {
        BackHandler { picking = false }
        DevicePicker(
            devices = bonded,
            selected = address,
            onPick = { addr ->
                address = addr; Prefs.setAddress(ctx, addr); picking = false
            },
            onBack = { picking = false },
        )
        return
    }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(20.dp).padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("INMO Air", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { settings = true }) {
                Icon(painterResource(R.drawable.ic_settings), contentDescription = stringResource(R.string.settings_title))
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(statusText(st.status), style = MaterialTheme.typography.titleLarge)
                        val retry = if (st.nextRetryAt > 0) {
                            val s = ((st.nextRetryAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                            stringResource(R.string.retry_in, s)
                        } else ""
                        val detail = st.detail?.text().orEmpty()
                        if (detail.isNotEmpty() || retry.isNotEmpty())
                            Text(detail + retry, style = MaterialTheme.typography.bodyMedium)
                        st.battery?.takeIf { st.status == Status.CONNECTED }?.let {
                            Text(stringResource(R.string.glass_battery, it), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Switch(
                        checked = wanted,
                        enabled = btOk && address != null,
                        onCheckedChange = { on ->
                            wanted = on
                            if (on) { GlassService.start(ctx); GlassController.connect() }
                            else { GlassController.disconnect(); ctx.stopService(Intent(ctx, GlassService::class.java)) }
                        }
                    )
                }
                Text(
                    stringResource(R.string.auto_reconnect_hint),
                    style = MaterialTheme.typography.bodySmall
                )
                if (st.status == Status.GAVE_UP || st.status == Status.WAITING) {
                    OutlinedButton(onClick = { GlassController.kick("수동 재시도") }) { Text(stringResource(R.string.retry_now)) }
                }
            }
        }

        WifiCard(connected = st.status == Status.CONNECTED, state = st.wifiState, ssid = st.wifiSsid)
        LiveCard(connected = st.status == Status.CONNECTED)
        TranslateCard(connected = st.status == Status.CONNECTED)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val connected = st.status == Status.CONNECTED
                LevelSlider(stringResource(R.string.volume), st.volume, connected, steps = Protocol.GLASS_VOLUME_MAX) { GlassController.sendVolume(it) }
                LevelSlider(stringResource(R.string.brightness), st.brightness, connected) { GlassController.sendBrightness(it) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.files_card_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.files_card_desc), style = MaterialTheme.typography.bodySmall)
                Button(onClick = { filesNav.open = true }) { Text(stringResource(R.string.files_open)) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.remote_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.remote_desc), style = MaterialTheme.typography.bodySmall)
                Button(enabled = st.status == Status.CONNECTED, onClick = { remote = true }) { Text(stringResource(R.string.remote_open)) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.notif_title), style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.notif_forward), Modifier.weight(1f))
                    Switch(checked = forward, onCheckedChange = { forward = it; Prefs.setForwardNotifications(ctx, it) })
                }
                var mode by remember { mutableStateOf(Prefs.notifyMode(ctx)) }
                Text(stringResource(R.string.notif_mode_title), style = MaterialTheme.typography.labelLarge)
                OptionRow(selected = mode == "glass", label = stringResource(R.string.notif_mode_glass)) { mode = "glass"; Prefs.setNotifyMode(ctx, "glass") }
                OptionRow(selected = mode == "overlay", label = stringResource(R.string.notif_mode_overlay)) { mode = "overlay"; Prefs.setNotifyMode(ctx, "overlay") }
                if (!listener) {
                    Text(stringResource(R.string.notif_need), style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) { Text(stringResource(R.string.notif_allow)) }
                } else Text(stringResource(R.string.notif_ok), style = MaterialTheme.typography.bodySmall)
            }
        }

        NaviTestCard()
        CalendarCard()

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.shot_title), style = MaterialTheme.typography.titleMedium)
                st.shotStatus?.let { Text(it.text(), style = MaterialTheme.typography.bodyMedium) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = st.status == Status.CONNECTED, onClick = { GlassController.requestScreenshot() }) { Text(stringResource(R.string.shot_fetch)) }
                    st.shotUri?.let { u ->
                        OutlinedButton(onClick = {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(u), "image/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text(stringResource(R.string.shot_open)) }
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!btOk) {
                    Text(stringResource(R.string.bt_need), style = MaterialTheme.typography.bodySmall)
                    Button(onClick = {
                        val p = buildList {
                            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
                            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        permLauncher.launch(p.toTypedArray())
                    }) { Text(stringResource(R.string.bt_allow)) }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.target_label), style = MaterialTheme.typography.labelMedium)
                            Text(
                                bonded.firstOrNull { it.first == address }?.second ?: stringResource(R.string.not_selected),
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        OutlinedButton(onClick = { picking = true }) { Text(stringResource(R.string.change)) }
                    }
                }
            }
        }

        var batteryOk by remember { mutableStateOf(isIgnoringBattery(ctx)) }
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
            val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) batteryOk = isIgnoringBattery(ctx)
            }
            lifecycleOwner.lifecycle.addObserver(obs)
            onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
        }
        if (!batteryOk) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.tips_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.tips_body), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { requestIgnoreBattery(ctx) }) { Text(stringResource(R.string.battery_opt)) }
            }
        }

        LogCard(onOpen = { infoNav.logOpen = true })
        HelpCard(onOpen = { infoNav.helpOpen = true })
    }
}

@Composable
private fun DevicePicker(
    devices: List<Pair<String, String>>,
    selected: String?,
    onPick: (String) -> Unit,
    onBack: () -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(20.dp).padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(stringResource(R.string.picker_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp))
        }
        if (devices.isEmpty()) {
            Text(stringResource(R.string.no_paired), style = MaterialTheme.typography.bodyMedium)
        }
        devices.forEach { (addr, name) ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected == addr, onClick = { onPick(addr) })
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        Text(addr, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/**
 * @param steps null 이면 0~100% 연속, 아니면 0..steps 정수 단계(볼륨 15). 값은 % 로 받고 % 로 보낸다.
 */
@Composable
private fun LevelSlider(label: String, value: Int?, enabled: Boolean, steps: Int? = null, onSend: (Int) -> Unit) {
    // 사용자가 맞춘 값을 유지한다. 글래스가 보고한 값은 조작 후 3초가 지났을 때만 반영
    // (글래스는 정수 단계로 보고해서 곧바로 반영하면 슬라이더가 튄다).
    val max = (steps ?: 100).toFloat()
    fun toUnits(pct: Int) = if (steps == null) pct.toFloat() else Math.round(pct * steps / 100f).toFloat()
    // 단계 n 을 보낼 % : 글래스가 내림/반올림 어느 쪽이든 정확히 n 이 되도록 올림
    fun toPercent(u: Float) = if (steps == null) u.toInt()
    else Math.ceil(u.toInt() * 100.0 / steps).toInt().coerceAtMost(100)

    var held by remember { mutableStateOf<Float?>(null) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var lastSend by remember { mutableLongStateOf(0L) }
    var lastSent by remember { mutableIntStateOf(-1) }
    LaunchedEffect(value) {
        if (value != null && (held == null || System.currentTimeMillis() - lastTouch > 3000)) held = toUnits(value)
    }
    val shown = held ?: 0f
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(
            if (held == null) "—"
            else if (steps == null) "${shown.toInt()}%" else "${Math.round(shown * 100f / steps)}%"
        )
    }
    fun send(u: Float, force: Boolean) {
        val pct = toPercent(u)
        val now = System.currentTimeMillis()
        if (pct == lastSent && !force) return          // 같은 값 반복 전송 방지
        if (!force && now - lastSend < 80) return       // 과도한 전송 방지
        lastSend = now; lastSent = pct; onSend(pct)
    }
    Slider(
        value = shown,
        onValueChange = {
            val v = if (steps == null) it else Math.round(it).toFloat()
            held = v
            lastTouch = System.currentTimeMillis()
            send(v, force = false)
        },
        onValueChangeFinished = {
            lastTouch = System.currentTimeMillis()
            held?.let { send(it, force = true) } // 마지막 값은 반드시 전송
        },
        valueRange = 0f..max,
        steps = if (steps == null) 0 else steps - 1,
        enabled = enabled,
    )
}

@Composable
private fun statusText(s: Status) = stringResource(when (s) {
    Status.OFF -> R.string.status_off
    Status.CONNECTING -> R.string.status_connecting
    Status.CONNECTED -> R.string.status_connected
    Status.WAITING -> R.string.status_waiting
    Status.GAVE_UP -> R.string.status_gave_up
})

@Composable
private fun SettingsScreen(
    themeMode: String,
    onTheme: (String) -> Unit,
    lang: String,
    onLang: (String) -> Unit,
    onBack: () -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(20.dp).padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp))
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.theme_title), style = MaterialTheme.typography.titleMedium)
                listOf(
                    "system" to R.string.theme_system,
                    "light" to R.string.theme_light,
                    "dark" to R.string.theme_dark,
                ).forEach { (code, label) ->
                    OptionRow(selected = themeMode == code, label = stringResource(label)) { onTheme(code) }
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.language_title), style = MaterialTheme.typography.titleMedium)
                Lang.supported.forEach { (code, name) ->
                    OptionRow(selected = lang == code, label = name) { if (lang != code) onLang(code) }
                }
            }
        }
    }
}

@Composable
internal fun OptionRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, Modifier.padding(start = 4.dp))
    }
}

@SuppressLint("MissingPermission")
private fun bondedDevices(ctx: Context, ok: Boolean): List<Pair<String, String>> {
    if (!ok) return emptyList()
    val a = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return emptyList()
    return runCatching { a.bondedDevices.map { it.address to (it.name ?: it.address) }.sortedBy { it.second } }
        .getOrDefault(emptyList())
}

private fun isIgnoringBattery(ctx: Context) =
    (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)

@SuppressLint("BatteryLife")
private fun requestIgnoreBattery(ctx: Context) {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    val i = if (pm.isIgnoringBatteryOptimizations(ctx.packageName))
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
    ctx.startActivity(i)
}
