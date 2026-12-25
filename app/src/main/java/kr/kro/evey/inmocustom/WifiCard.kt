package kr.kro.evey.inmocustom

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.NetworkInterface

/** 목록에 보여 줄 주변 Wi-Fi 하나(같은 이름은 신호가 센 것만). */
data class WifiNet(val ssid: String, val level: Int)

/**
 * 글래스 Wi-Fi 제어(공식 앱과 같은 블루투스 메시지). 상태는 모두 이 ViewModel 에 둔다.
 * 비밀번호는 입력해서 보내는 순간까지만 메모리에 있고, 저장하지도 로그로 남기지도 않는다.
 *
 * 변경 흐름: list(주변 Wi-Fi 목록) → 고르면 checking(글래스에 저장된 네트워크인지 확인, 저장돼 있으면 곧바로 접속)
 *            → 저장 안 됐으면 password(비밀번호 입력). 숨겨진 이름은 list → manual → (같은 확인) → password.
 */
class WifiModel : ViewModel() {
    var dialog by mutableStateOf(false)
        private set
    /** "list" | "checking" | "password" | "manual" */
    var step by mutableStateOf("list")
        private set
    var ssid by mutableStateOf("")
    var pwd by mutableStateOf("")
    var nets by mutableStateOf<List<WifiNet>>(emptyList())
        private set
    var scanning by mutableStateOf(false)
        private set
    /** 권한 허용 결과를 화면이 다시 확인하도록 올리는 카운터 */
    var permTick by mutableStateOf(0)
    /** 사용자가 지정한 "내 폰 테더링" 이름(없으면 null) */
    var tether by mutableStateOf<String?>(null)
        private set
    /** 지금 폰의 테더링이 켜져 있는지(켜져 있을 때만 목록 맨 위에 보여 준다) */
    var tetherOn by mutableStateOf(false)
        private set
    /** 직접 입력 창의 "테더링 이름으로 저장" 체크 */
    var saveTether by mutableStateOf(false)

    private var job: Job? = null

    fun refresh() { GlassController.sendRaw(Protocol.wifiQuery()) }

    /** 마지막으로 붙어 있던 네트워크에 저장된 설정으로 다시 접속(비밀번호 불필요). */
    fun reconnect(ctx: Context) {
        val target = GlassController.state.value.wifiSsid ?: Prefs.glassSsid(ctx)
        if (target == null) { toast(R.string.wifi_no_ssid); return }
        if (!GlassController.sendRaw(Protocol.wifiConnectSaved(target))) toast(R.string.wifi_not_linked)
    }

    fun openDialog(ctx: Context) {
        step = "list"; ssid = ""; pwd = ""; dialog = true
        loadTether(ctx)
        scan(ctx)
    }

    private fun loadTether(ctx: Context) {
        tether = Prefs.tetherSsid(ctx)
        tetherOn = tether != null && isTetherOn()
    }

    /**
     * 폰 테더링(핫스팟) 켜짐 여부. 숨김 API 대신 공개 API 로, 핫스팟 인터페이스(ap0, swlan0 등)가
     * 올라와 IPv4 주소를 가졌는지 본다. 제조사마다 이름이 달라 흔한 이름들만 검사하는 추정이다.
     */
    private fun isTetherOn(): Boolean = runCatching {
        val re = Regex("^(ap|swlan|softap)\\d+$|^wlan[1-9]\\d*$")
        NetworkInterface.getNetworkInterfaces().toList().any { ni ->
            ni.isUp && re.matches(ni.name) && ni.inetAddresses.toList().any { it is Inet4Address }
        }
    }.getOrDefault(false)

    fun clearTether(ctx: Context) { Prefs.setTetherSsid(ctx, null); loadTether(ctx); saveTether = false }

    fun close() { job?.cancel(); dialog = false; pwd = ""; scanning = false }

    fun back(ctx: Context) { job?.cancel(); pwd = ""; step = "list"; loadTether(ctx); scan(ctx) }

    fun manual() { ssid = ""; pwd = ""; saveTether = false; step = "manual" }

    /** 직접 입력한 이름도 목록에서 고른 것과 같이, 글래스에 저장돼 있는지 먼저 확인한다. */
    fun manualNext(ctx: Context) {
        if (ssid.isBlank()) return
        val name = ssid.trim()
        if (saveTether) { Prefs.setTetherSsid(ctx, name); loadTether(ctx) }
        pick(name)
    }

    fun hasPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    fun scan(ctx: Context) {
        if (!hasPermission(ctx)) { nets = emptyList(); return }
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        job?.cancel()
        job = viewModelScope.launch {
            scanning = true
            nets = readScan(wm) // 먼저 캐시된 결과를 보여 주고
            runCatching { wm.startScan() } // 새로 스캔(너무 자주 하면 시스템이 막는다)
            delay(3000)
            nets = readScan(wm)
            scanning = false
        }
    }

    /** 비밀번호가 있는(WPA/WPA2-PSK) 네트워크만, 이름이 같으면 신호가 센 것 하나만, 센 순서로. */
    @Suppress("DEPRECATION")
    private fun readScan(wm: WifiManager): List<WifiNet> = runCatching {
        wm.scanResults
            .filter { it.SSID.isNotBlank() && it.capabilities.contains("PSK") }
            .groupBy { it.SSID }
            .map { (name, rs) -> WifiNet(name, rs.maxOf { it.level }) }
            .sortedByDescending { it.level }
    }.getOrDefault(emptyList())

    /** 목록에서 고른 네트워크: 글래스에 저장돼 있으면 곧바로 접속되고, 아니면 비밀번호를 묻는다. */
    fun pick(name: String) {
        ssid = name; pwd = ""; step = "checking"
        GlassController.resetWifi()
        if (!GlassController.sendRaw(Protocol.wifiConnectSaved(name))) {
            toast(R.string.wifi_not_linked); step = "list"; return
        }
        job?.cancel()
        job = viewModelScope.launch {
            val s = withTimeoutOrNull(8000) {
                GlassController.state.first { it.wifiState == "notSaved" || it.wifiState == "connect" }
            }
            if (s?.wifiState == "connect") close() // 저장된 네트워크라 글래스가 접속을 시작했다
            else step = "password" // 저장 안 된 네트워크(또는 응답 없음)
        }
    }

    fun apply() {
        val s = ssid.trim()
        if (s.isEmpty() || pwd.isEmpty()) return
        if (!GlassController.sendRaw(Protocol.wifiSet(s, pwd))) toast(R.string.wifi_not_linked)
        close()
    }

    private fun toast(id: Int) = Toast.makeText(Lang.app, Lang.s(id), Toast.LENGTH_LONG).show()
}

@Composable
fun WifiCard(connected: Boolean, state: String?, ssid: String?) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val m: WifiModel = viewModel()
    // 글래스와 연결되면 현재 Wi-Fi 상태를 한 번 물어본다(이후 변화는 글래스가 알려 준다)
    LaunchedEffect(connected) { if (connected) m.refresh() }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.wifi_card_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.wifi_card_desc), style = MaterialTheme.typography.bodySmall)
            if (connected) {
                val status = when (state) {
                    "connect" -> if (ssid != null) stringResource(R.string.wifi_status_connected, ssid) else stringResource(R.string.wifi_status_connecting)
                    "enable" -> stringResource(R.string.wifi_status_off)
                    "notSaved" -> stringResource(R.string.wifi_status_not_saved)
                    else -> null
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = connected, onClick = { m.reconnect(ctx) }) { Text(stringResource(R.string.wifi_reconnect)) }
                OutlinedButton(enabled = connected, onClick = { m.openDialog(ctx) }) { Text(stringResource(R.string.wifi_change)) }
            }
        }
    }

    if (m.dialog) WifiDialog(m, current = ssid)
}

@Composable
private fun WifiDialog(m: WifiModel, current: String?) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Android 12+ 는 정확한 위치를 요청할 때 대략적인 위치도 같이 요청해야 한다
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        m.permTick++; m.scan(ctx)
    }
    val hasPerm = m.permTick >= 0 && m.hasPermission(ctx)

    when (m.step) {
        "list" -> AlertDialog(
            onDismissRequest = { m.close() },
            title = { Text(stringResource(R.string.wifi_list_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val t = m.tether
                    if (t != null && m.tetherOn) {
                        Column(Modifier.fillMaxWidth().clickable { m.pick(t) }.padding(vertical = 8.dp)) {
                            Text(t, style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(R.string.wifi_tether_tag), style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider()
                    }
                    if (!hasPerm) {
                        Text(stringResource(R.string.wifi_perm_need), style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) {
                            Text(stringResource(R.string.wifi_perm_allow))
                        }
                    } else if (m.nets.isEmpty()) {
                        Text(
                            stringResource(if (m.scanning) R.string.wifi_scanning else R.string.wifi_none_found),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(m.nets.filter { it.ssid != m.tether || !m.tetherOn }, key = { it.ssid }) { n ->
                                Column(Modifier.fillMaxWidth().clickable { m.pick(n.ssid) }.padding(vertical = 12.dp)) {
                                    Text(n.ssid, style = MaterialTheme.typography.bodyLarge)
                                    if (n.ssid == current) Text(stringResource(R.string.wifi_current_tag), style = MaterialTheme.typography.bodySmall)
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { m.manual() }) { Text(stringResource(R.string.wifi_manual)) } },
            dismissButton = {
                Row {
                    if (hasPerm) TextButton(enabled = !m.scanning, onClick = { m.scan(ctx) }) { Text(stringResource(R.string.wifi_refresh)) }
                    TextButton(onClick = { m.close() }) { Text(stringResource(R.string.wifi_cancel)) }
                }
            },
        )

        "checking" -> AlertDialog(
            onDismissRequest = { m.close() },
            title = { Text(m.ssid) },
            text = { Text(stringResource(R.string.wifi_checking)) },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { m.close() }) { Text(stringResource(R.string.wifi_cancel)) } },
        )

        "manual" -> AlertDialog(
            onDismissRequest = { m.close() },
            title = { Text(stringResource(R.string.wifi_manual)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = m.ssid, onValueChange = { m.ssid = it }, singleLine = true,
                        label = { Text(stringResource(R.string.wifi_ssid_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    )
                    Row(
                        Modifier.fillMaxWidth().clickable { m.saveTether = !m.saveTether },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = m.saveTether, onCheckedChange = { m.saveTether = it })
                        Text(stringResource(R.string.wifi_tether_save), style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(stringResource(R.string.wifi_tether_note), style = MaterialTheme.typography.bodySmall)
                    m.tether?.let { t ->
                        TextButton(onClick = { m.clearTether(ctx) }) { Text(stringResource(R.string.wifi_tether_clear, t)) }
                    }
                }
            },
            confirmButton = { TextButton(enabled = m.ssid.isNotBlank(), onClick = { m.manualNext(ctx) }) { Text(stringResource(R.string.wifi_next)) } },
            dismissButton = { TextButton(onClick = { m.back(ctx) }) { Text(stringResource(R.string.wifi_back)) } },
        )

        else -> AlertDialog( // password
            onDismissRequest = { m.close() },
            title = { Text(m.ssid) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = m.pwd, onValueChange = { m.pwd = it }, singleLine = true,
                        label = { Text(stringResource(R.string.wifi_pwd_label)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    Text(stringResource(R.string.wifi_dialog_note), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(enabled = m.pwd.isNotEmpty(), onClick = { m.apply() }) { Text(stringResource(R.string.wifi_connect)) } },
            dismissButton = { TextButton(onClick = { m.back(ctx) }) { Text(stringResource(R.string.wifi_back)) } },
        )
    }
}
