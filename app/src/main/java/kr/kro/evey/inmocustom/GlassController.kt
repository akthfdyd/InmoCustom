package kr.kro.evey.inmocustom

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream

enum class Status { OFF, CONNECTING, CONNECTED, WAITING, GAVE_UP }

data class GlassState(
    val status: Status = Status.OFF,
    val detail: Msg? = null,
    val attempt: Int = 0,
    val nextRetryAt: Long = 0L,
    val battery: Int? = null,
    val volume: Int? = null,
    val brightness: Int? = null,
    val deviceName: String? = null,
    val shotStatus: Msg? = null,
    val shotUri: String? = null,
    /** 글래스 Wi-Fi 상태: "connect"(붙음/전환 중) | "enable"(켜졌지만 미연결) | "notSaved"(저장 안 된 네트워크 요청) | null(모름) */
    val wifiState: String? = null,
    /** wifiState 가 "connect" 이고 접속이 끝났을 때의 SSID */
    val wifiSsid: String? = null,
)

/**
 * 글래스 연결 전체를 책임진다.
 * - 사용자가 "연결 유지"를 켠 동안(Prefs.wanted) 끊기면 자동 재연결: 30초 간격, 최대 5분(첫 시도 포함 11회).
 * - 블루투스 ON / 글래스 ACL 연결 같은 이벤트가 오면 [kick] 으로 즉시 재시도.
 * - 끊긴 동안 온 알림은 최대 10분간 큐에 보관했다가 연결되면 전달.
 */
object GlassController {
    private const val TAG = "InmoCustom"
    const val RETRY_INTERVAL_MS = 30_000L
    const val GIVE_UP_AFTER_MS = 5 * 60_000L // 첫 실패부터 5분
    // 글래스가 ACL 을 맺은 직후엔 RFCOMM 서비스 준비에 몇 초 걸린다 → 처음엔 짧게, 이후 30초 간격
    private val QUICK_RETRY_MS = longArrayOf(3_000, 5_000, 8_000, 12_000)
    private const val CONNECT_TIMEOUT_MS = 20_000L
    private const val STABLE_MS = 10_000L // 이보다 짧게 유지된 연결은 실패로 간주
    private const val PENDING_TTL_MS = 10 * 60_000L
    private const val PENDING_MAX = 30

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(GlassState())
    val state: StateFlow<GlassState> = _state.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private lateinit var app: Context
    private var loop: Job? = null
    @Volatile private var session: Session? = null
    private val pending = ArrayDeque<Pair<Long, String>>()

    fun init(ctx: Context) {
        if (!::app.isInitialized) app = ctx.applicationContext
    }

    // ---------------- 공개 API ----------------

    fun connect() {
        Prefs.setWanted(app, true)
        val st = _state.value.status
        if ((st == Status.CONNECTED || st == Status.CONNECTING) && loop?.isActive == true) return // 멀쩡한 연결을 재시작하지 않는다
        restartLoop("사용자 연결")
    }

    /** 리모콘 화면이 열려 있는 동안 true: 받은 스크린샷을 갤러리에 저장하지 않고 [lastShot] 으로만 보낸다. */
    @Volatile var remoteMode = false
    private val _lastShot = MutableStateFlow<ByteArray?>(null)
    val lastShot: StateFlow<ByteArray?> = _lastShot.asStateFlow()

    /** 글래스에 스크린샷을 요청한다. 결과 파일은 [handleFile] 이 Pictures/INMO 에 저장한다. */
    fun requestScreenshot() {
        val s = session
        if (s == null || _state.value.status != Status.CONNECTED) {
            _state.update { it.copy(shotStatus = msg(R.string.shot_not_connected)) }
            return
        }
        _state.update { it.copy(shotStatus = msg(R.string.shot_requesting)) }
        if (!s.send(Protocol.screenshotRequest())) return
        scope.launch {
            delay(15_000)
            if (_state.value.shotStatus == msg(R.string.shot_requesting))
                _state.update { it.copy(shotStatus = msg(R.string.shot_no_response)) }
        }
    }

    /** 내비 실험용: 값이 있으면 다음에 오는 PNG 를 앱 전용 폴더 navicap/ 에 이 이름으로 저장한다(갤러리에 남기지 않음). */
    @Volatile var captureName: String? = null
    private fun handleFile(name: String, data: ByteArray) {
        captureName?.let { n ->
            if (name.endsWith(".png", true)) {
                captureName = null
                val dir = java.io.File(app.getExternalFilesDir(null), "navicap").apply { mkdirs() }
                java.io.File(dir, "$n.png").writeBytes(data)
                return
            }
        }
        if (remoteMode && name.endsWith(".png", true)) {
            _lastShot.value = data
            _state.update { it.copy(shotStatus = msg(R.string.shot_refreshed, java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()))) }
            return
        }
        val uri = try { savePicture(name, data) } catch (e: Exception) {
            log("파일 저장 실패: ${e.message}")
            _state.update { it.copy(shotStatus = msg(R.string.shot_save_failed, e.message ?: "")) }
            return
        }
        log("파일 수신 $name ${data.size}바이트")
        _state.update { it.copy(shotStatus = msg(R.string.shot_saved, name, data.size / 1024), shotUri = uri.toString()) }
    }

    private fun savePicture(name: String, data: ByteArray): android.net.Uri {
        val mime = if (name.endsWith(".png", true)) "image/png" else if (name.endsWith(".jpg", true) || name.endsWith(".jpeg", true)) "image/jpeg" else "application/octet-stream"
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val v = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/INMO")
            }
            val r = app.contentResolver
            val uri = r.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: throw IOException("MediaStore 삽입 실패")
            r.openOutputStream(uri)?.use { it.write(data) } ?: throw IOException("출력 스트림 없음")
            return uri
        }
        val dir = java.io.File(app.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "INMO").apply { mkdirs() }
        val f = java.io.File(dir, name); f.writeBytes(data)
        return android.net.Uri.fromFile(f)
    }

    fun disconnect() {
        Prefs.setWanted(app, false)
        loop?.cancel(); loop = null
        session?.close(); session = null
        _state.update { it.copy(status = Status.OFF, detail = null, attempt = 0, nextRetryAt = 0) }
        log("연결 해제")
    }

    /** 외부 이벤트(블루투스 ON, 글래스 ACL 연결, 부팅 등)로 즉시 재시도. */
    fun kick(reason: String, interrupt: Boolean = false) {
        if (!::app.isInitialized || !Prefs.wanted(app)) return
        val st = _state.value.status
        if (st == Status.CONNECTED) return
        // 글래스가 방금 다시 나타났다는 신호(ACL/블루투스 ON)는, 꺼진 기기를 부르느라 멈춘 진행 중 시도(최대 20초)를 끊고 새로 시작한다
        if (st == Status.CONNECTING && !interrupt) return
        log("즉시 재시도: $reason" + if (st == Status.CONNECTING) " (진행 중 시도 중단)" else "")
        restartLoop(reason)
    }

    fun sendVolume(percent: Int) = send(Protocol.volume(percent))
    fun sendBrightness(percent: Int) = send(Protocol.brightness(percent))
    /** 실험용: 내비 안내 메시지를 그대로 보낸다. */
    fun sendRaw(json: String): Boolean = send(json)

    /** Wi-Fi 상태 응답을 새로 기다리기 전에 이전 값을 지운다. */
    fun resetWifi() { _state.update { it.copy(wifiState = null) } }

    fun sendNotification(pkg: String, title: String, content: String, timeMs: Long) {
        val json = Protocol.notification(pkg, title, content, timeMs)
        val s = session
        if (s != null && s.send(json)) { log("알림 전달 ($pkg)"); return }
        synchronized(pending) {
            while (pending.size >= PENDING_MAX) pending.removeFirst()
            pending.addLast(System.currentTimeMillis() to json)
        }
        log("알림 보관(연결 대기): 대기 ${pending.size}건")
    }

    // ---------------- 내부 ----------------

    private fun send(json: String): Boolean = session?.send(json) ?: false

    private fun restartLoop(reason: String) {
        val old = loop
        loop = scope.launch {
            old?.cancelAndJoin() // 이전 루프(소켓 포함)가 완전히 정리된 뒤 시작 → 동시 연결 방지
            runLoop(reason)
        }
    }

    private suspend fun runLoop(reason: String) {
        var failures = 0
        var windowStart = 0L
        while (currentCoroutineContext().isActive && Prefs.wanted(app)) {
            _state.update { it.copy(status = Status.CONNECTING, attempt = failures + 1, nextRetryAt = 0, detail = if (failures == 0) msg(R.string.status_connecting) else msg(R.string.detail_attempt, failures + 1)) }
            val s = try {
                open()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("연결 실패: ${e.message}")
                null
            }
            if (s != null) {
                if (!currentCoroutineContext().isActive) { s.close(); return }
                val startedAt = System.currentTimeMillis()
                session = s
                _state.update { it.copy(status = Status.CONNECTED, detail = msg(R.string.status_connected), attempt = 0) }
                log("연결됨")
                flushPending(s)
                try {
                    s.closed.await()
                } catch (e: CancellationException) {
                    s.close() // 루프가 취소되면(해제/재시작) 소켓도 함께 정리
                    session = null
                    throw e
                }
                session = null
                if (!Prefs.wanted(app)) return
                val lived = System.currentTimeMillis() - startedAt
                if (lived >= STABLE_MS) {
                    // 충분히 유지된 연결이 끊긴 것: 5분 재시도 창을 새로 시작
                    failures = 0
                    windowStart = 0L
                    _state.update { it.copy(status = Status.WAITING, detail = msg(R.string.detail_dropped)) }
                    log("끊김(${lived / 1000}초 유지) → 재연결")
                    delay(2_000)
                    continue
                }
                // 붙자마자 끊김(글래스가 거절 중 등): 실패로 세어 30초 간격/5분 제한을 적용
                log("연결 직후 끊김(${lived / 1000}초) → 실패로 처리")
            }
            failures++
            val now = System.currentTimeMillis()
            if (failures == 1) windowStart = now
            if (now - windowStart >= GIVE_UP_AFTER_MS) {
                _state.update { it.copy(status = Status.GAVE_UP, detail = msg(R.string.detail_gave_up), nextRetryAt = 0) }
                log("재연결 포기(5분 경과)")
                return
            }
            val wait = QUICK_RETRY_MS.getOrElse(failures - 1) { RETRY_INTERVAL_MS }
            _state.update { it.copy(status = Status.WAITING, nextRetryAt = now + wait, detail = msg(R.string.detail_failed_wait, failures)) }
            delay(wait)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun open(): Session {
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            ?: throw IOException("블루투스 어댑터 없음")
        if (!adapter.isEnabled) throw IOException("폰 블루투스가 꺼져 있음")
        val addr = Prefs.address(app) ?: throw IOException("글래스가 선택되지 않음")
        val dev = adapter.getRemoteDevice(addr)
        _state.update { it.copy(deviceName = dev.name ?: "INMO Air") }
        // 스캔을 하지 않으므로 cancelDiscovery() 불필요 (BLUETOOTH_SCAN 권한도 피함)
        // 공식 앱과 같은 서비스 UUID 로 SDP 조회 후 연결한다.
        // (채널 번호를 추측해서 직접 붙으면 엉뚱한 서비스를 건드려 글래스에 SIM 액세스 팝업이 뜬다)
        val sock = dev.createRfcommSocketToServiceRecord(Protocol.SERVICE_UUID)
        try {
            connectWithTimeout(sock)
        } catch (e: CancellationException) {
            runCatching { sock.close() }
            throw e
        } catch (e: Exception) {
            runCatching { sock.close() }
            throw IOException(e.message ?: "소켓 연결 실패", e)
        }
        val s = Session(sock, addr, dev.name ?: "INMO Air")
        s.start()
        s.send(Protocol.bindStart(addr, s.glassName))
        return s
    }

    private suspend fun connectWithTimeout(sock: BluetoothSocket) {
        val job = scope.async { sock.connect() }
        try {
            withTimeout(CONNECT_TIMEOUT_MS) { job.await() }
        } catch (e: TimeoutCancellationException) {
            runCatching { sock.close() }
            throw IOException("연결 시간 초과(${CONNECT_TIMEOUT_MS / 1000}초)")
        } catch (e: Exception) {
            runCatching { sock.close() } // connect() 블로킹 해제
            throw e
        }
    }

    private fun flushPending(s: Session) {
        scope.launch {
            delay(1_000) // 바인딩이 끝날 시간을 준다
            val now = System.currentTimeMillis()
            val items = synchronized(pending) { pending.toList().also { pending.clear() } }
                .filter { now - it.first <= PENDING_TTL_MS }
            if (items.isNotEmpty()) log("보관된 알림 ${items.size}건 전달")
            for ((i, item) in items.withIndex()) {
                if (!s.send(item.second)) {
                    // 전송 실패: 못 보낸 알림(이 건 포함)은 보관함으로 되돌려 다음 연결 때 다시 시도
                    synchronized(pending) { items.drop(i).reversed().forEach { pending.addFirst(it) } }
                    log("알림 전달 중 끊김 → ${items.size - i}건 다시 보관")
                    break
                }
                delay(300)
            }
        }
    }

    private fun handleMessage(s: Session, raw: String) {
        val o = try { JSONObject(raw) } catch (e: Exception) { log("RX 파싱 실패 len=${raw.length}"); return }
        when (val type = o.optString("type")) {
            "battery_info" -> {
                val b = o.optString("battery").toIntOrNull()
                _state.update { it.copy(battery = b) }
            }
            "volume_info" -> {
                log("RX volume raw=${o.optInt("level")}")
                val pct = Math.round(o.optInt("level") * 100f / Protocol.GLASS_VOLUME_MAX).coerceIn(0, 100)
                _state.update { it.copy(volume = pct) }
            }
            "brightness_info" -> {
                log("RX brightness raw=${o.optInt("level")}")
                val pct = Math.round(o.optInt("level") * 100f / Protocol.GLASS_BRIGHTNESS_MAX).coerceIn(0, 100)
                _state.update { it.copy(brightness = pct) }
            }
            "bind_device" -> {
                log("RX bind_device state=${o.optString("state")}")
                if (o.optString("state") == "bonded") {
                    val local = o.optJSONObject("local")
                    val remote = o.optJSONObject("remote")
                    val phoneAddr = local?.optString("address").orEmpty()
                    if (phoneAddr.isNotEmpty()) {
                        s.send(Protocol.bindBonded(phoneAddr, local?.optString("name"), s.address, remote?.optString("name") ?: s.glassName))
                        log("TX bind_device bonded")
                    }
                }
            }
            "wifi_ssid" -> if (o.optString("contentType") == "glassWifiState") {
                val ssid = o.optString("ssid").takeUnless { it.isBlank() || it == "null" }
                when (val c = o.optString("content")) {
                    "connect" -> {
                        val real = ssid?.takeUnless { it == "unknown ssid" }
                        if (real != null) Prefs.setGlassSsid(Lang.app, real)
                        _state.update { it.copy(wifiState = "connect", wifiSsid = real) }
                    }
                    "enable" -> _state.update { it.copy(wifiState = "enable", wifiSsid = null) }
                    "sendWifiNotSaved" -> _state.update { it.copy(wifiState = "notSaved") }
                    else -> log("RX wifi_ssid content=$c")
                }
            }
            else -> log("RX $type")
        }
    }

    fun log(msg: String) {
        Log.d(TAG, msg)
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        _log.update { (it + "$t $msg").takeLast(300) }
    }

    /** 하나의 RFCOMM 연결. */
    class Session(private val sock: BluetoothSocket, val address: String, val glassName: String) {
        val closed = CompletableDeferred<Unit>()
        private val out: OutputStream = sock.outputStream
        private val input = DataInputStream(sock.inputStream.buffered())
        private val writeLock = Any()

        fun start() {
            scope.launch {
                try {
                    while (true) when (val f = Protocol.read(input)) {
                        is Protocol.Frame.Json -> handleMessage(this@Session, f.text)
                        is Protocol.Frame.File -> handleFile(f.name, f.data)
                    }
                } catch (e: Exception) {
                    log("수신 종료: ${e.message}")
                } finally {
                    close()
                }
            }
        }

        fun send(json: String): Boolean = try {
            synchronized(writeLock) { Protocol.write(out, json) }
            true
        } catch (e: Exception) {
            log("송신 실패: ${e.message}")
            close()
            false
        }

        fun close() {
            runCatching { sock.close() }
            closed.complete(Unit)
        }
    }
}
