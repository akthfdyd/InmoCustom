package kr.kro.evey.inmocustom

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

data class HidState(
    val registered: Boolean = false,
    val connected: Boolean = false,
    val detail: Msg = Msg(R.string.hid_off),
)

/**
 * 폰을 블루투스 HID(마우스+키보드)로 등록해 글래스를 조작한다. 공식 앱의 리모콘과 같은 표준 프로필.
 * 폰은 HID 앱을 하나만 등록할 수 있으므로 공식 앱이 떠 있으면 충돌한다.
 */
@SuppressLint("MissingPermission")
object HidRemote {
    // 공식 앱과 같은 번호: 마우스 = 1(4바이트), 키보드 = 2(2바이트)
    private const val ID_MOUSE = 1
    private const val ID_KEYBOARD = 2

    // 마우스(ID 1: 버튼 3개, X, Y, 휠 = 4바이트) + 키보드(ID 2: 수정키 1 + 키코드 1 = 2바이트)
    private val DESCRIPTOR = intArrayOf(
        0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, ID_MOUSE, 0x09, 0x01, 0xA1, 0x00,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x05, 0x81, 0x01,
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
        0xC0, 0xC0,
        0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, ID_KEYBOARD,
        0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
        0xC0,
    ).map { it.toByte() }.toByteArray()

    /** 글래스 화면(스크린샷 해상도). 마우스 1단위 = 1픽셀로 가정한 커서 추정 위치. */
    const val SCREEN_W = 640
    const val SCREEN_H = 400
    private val _cursor = MutableStateFlow(SCREEN_W / 2f to SCREEN_H / 2f)
    val cursor: StateFlow<Pair<Float, Float>> = _cursor.asStateFlow()
    @Volatile var sensitivity = 1f // 마우스 1단위가 화면 몇 픽셀인지(실측 보정용)

    private val _state = MutableStateFlow(HidState())
    val state: StateFlow<HidState> = _state.asStateFlow()

    private var hid: BluetoothHidDevice? = null
    private var host: BluetoothDevice? = null
    private val executor = Executors.newSingleThreadExecutor()

    private fun log(m: String) = GlassController.log("HID $m")

    /** HID 프로필을 얻고 앱을 등록한다. */
    fun start(ctx: Context) {
        if (hid != null) { register(); return }
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return
        _state.update { it.copy(detail = msg(R.string.hid_requesting)) }
        adapter.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                hid = proxy as BluetoothHidDevice
                log("프로필 연결됨")
                register()
            }
            override fun onServiceDisconnected(profile: Int) {
                hid = null
                _state.update { HidState(detail = msg(R.string.hid_profile_lost)) }
            }
        }, BluetoothProfile.HID_DEVICE)
    }

    private fun register() {
        val h = hid ?: return
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "InmoCustom Remote", "INMO remote", "InmoCustom",
            BluetoothHidDevice.SUBCLASS1_COMBO, DESCRIPTOR,
        )
        val ok = h.registerApp(sdp, null, null, executor, object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                log("앱 등록 상태=$registered")
                _state.update { it.copy(registered = registered, detail = msg(if (registered) R.string.hid_registered_hint else R.string.hid_unregistered)) }
            }
            override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
                log("연결 상태=$state (${device?.address})")
                val c = state == BluetoothProfile.STATE_CONNECTED
                if (c) host = device
                _state.update { it.copy(connected = c, detail = msg(when (state) {
                    BluetoothProfile.STATE_CONNECTED -> R.string.hid_connected
                    BluetoothProfile.STATE_CONNECTING -> R.string.hid_connecting
                    else -> if (it.registered) R.string.hid_registered_hint else R.string.hid_off })) }
            }
        })
        log("registerApp 요청 → $ok")
        if (!ok) _state.update { it.copy(detail = msg(R.string.hid_register_failed)) }
    }

    fun connect(ctx: Context) {
        val h = hid ?: return
        val addr = Prefs.address(ctx) ?: return
        val dev = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter.getRemoteDevice(addr)
        host = dev
        log("글래스 HID 연결 요청 → ${h.connect(dev)}")
    }

    fun stop() {
        val h = hid ?: return
        runCatching { h.unregisterApp() }
        _state.update { HidState() }
    }

    // ---- 입력 ----
    private fun send(id: Int, data: ByteArray): Boolean {
        val h = hid ?: return false
        val d = host ?: return false
        return h.sendReport(d, id, data)
    }

    // 이동량은 합산해 두고, 전송 스레드가 쌓인 만큼만 가져간다(손가락이 빨라도 뒤늦게 따라오지 않게).
    private val moveLock = Any()
    private var pendX = 0
    private var pendY = 0
    private var pendButtons = 0
    private var pumping = false
    private const val STEP = 10   // 보고서 1개당 최대 이동량(40을 한 번에 보내면 제스처로 오인된 적이 있어 작게 유지)
    private const val STEP_MS = 8L

    /** 상대 이동(합산 후 작은 단위로 흘려보냄). */
    fun move(dx: Int, dy: Int, buttons: Int = 0, wheel: Int = 0) {
        _cursor.update { (x, y) -> (x + dx * sensitivity).coerceIn(0f, SCREEN_W - 1f) to (y + dy * sensitivity).coerceIn(0f, SCREEN_H - 1f) }
        synchronized(moveLock) {
            pendX += dx; pendY += dy; pendButtons = buttons
            if (pumping) return
            pumping = true
        }
        executor.execute { pump() }
    }

    private fun pump() {
        while (true) {
            val sx: Int; val sy: Int; val b: Int
            synchronized(moveLock) {
                if (pendX == 0 && pendY == 0) { pumping = false; return }
                sx = pendX.coerceIn(-STEP, STEP); sy = pendY.coerceIn(-STEP, STEP)
                pendX -= sx; pendY -= sy; b = pendButtons
            }
            send(ID_MOUSE, byteArrayOf(b.toByte(), sx.toByte(), sy.toByte(), 0))
            Thread.sleep(STEP_MS)
        }
    }

    /** 커서를 왼쪽 위 모서리로 보내 기준점을 맞춘다(추정 위치를 0,0 으로). */
    fun homeCursor() = move(-(SCREEN_W * 2), -(SCREEN_H * 2))

    /** 추정 위치에서 목표 픽셀까지 이동. */
    fun moveTo(tx: Float, ty: Float) {
        val (cx, cy) = _cursor.value
        move(Math.round((tx - cx) / sensitivity), Math.round((ty - cy) / sensitivity))
    }

    /** 버튼 상태만 바꾼다(1=왼쪽, 2=오른쪽, 0=모두 뗌). 이동 보고서와 같은 큐로 보내 순서를 지킨다. */
    fun buttons(b: Int) = executor.execute { send(ID_MOUSE, byteArrayOf(b.toByte(), 0, 0, 0)) }

    fun click(button: Int = 1) {
        send(ID_MOUSE, byteArrayOf(button.toByte(), 0, 0, 0))
        send(ID_MOUSE, byteArrayOf(0, 0, 0, 0))
    }

    private const val SHIFT = 0x02

    /** 문자 → (HID 키코드, Shift 필요 여부). 한글 등 보낼 수 없는 문자는 null. */
    private fun usageOf(c: Char): Pair<Int, Boolean>? {
        return when (c) {
            in 'a'..'z' -> (c - 'a' + 4) to false
            in 'A'..'Z' -> (c - 'A' + 4) to true
            in '1'..'9' -> (c - '1' + 0x1E) to false
            '0' -> 0x27 to false
            '!' -> 0x1E to true; '@' -> 0x1F to true; '#' -> 0x20 to true; '$' -> 0x21 to true
            '%' -> 0x22 to true; '^' -> 0x23 to true; '&' -> 0x24 to true; '*' -> 0x25 to true
            '(' -> 0x26 to true; ')' -> 0x27 to true
            ' ' -> 0x2C to false; '\n' -> 0x28 to false; '\t' -> 0x2B to false
            '-' -> 0x2D to false; '_' -> 0x2D to true; '=' -> 0x2E to false; '+' -> 0x2E to true
            '[' -> 0x2F to false; '{' -> 0x2F to true; ']' -> 0x30 to false; '}' -> 0x30 to true
            '\\' -> 0x31 to false; '|' -> 0x31 to true; ';' -> 0x33 to false; ':' -> 0x33 to true
            '\'' -> 0x34 to false; '"' -> 0x34 to true; ',' -> 0x36 to false; '<' -> 0x36 to true
            '.' -> 0x37 to false; '>' -> 0x37 to true; '/' -> 0x38 to false; '?' -> 0x38 to true
            '`' -> 0x35 to false; '~' -> 0x35 to true
            else -> null
        }
    }

    fun canType(c: Char) = usageOf(c) != null

    /** 문자열을 순서대로 보낸다(보낼 수 없는 문자는 건너뜀). 호출 스레드는 막지 않는다. */
    fun typeText(t: String) {
        executor.execute {
            for (c in t) {
                val (u, shift) = usageOf(c) ?: continue
                key(u, if (shift) SHIFT else 0)
                Thread.sleep(15)
            }
        }
    }

    fun key(usage: Int, modifiers: Int = 0) {
        send(ID_KEYBOARD, byteArrayOf(modifiers.toByte(), usage.toByte()))
        send(ID_KEYBOARD, ByteArray(2))
    }
}
