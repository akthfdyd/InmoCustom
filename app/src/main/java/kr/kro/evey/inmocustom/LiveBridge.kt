package kr.kro.evey.inmocustom

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.UUID
import java.util.concurrent.LinkedBlockingDeque
import kotlin.concurrent.thread

/**
 * LIVE 대화의 폰 쪽. 글래스(오버레이 앱)가 대화를 시작할 때 이 서버에 붙고, 끊으면 끝난다.
 * 글래스는 마이크·카메라·스피커만 맡고 Gemini 접속은 폰이 한다.
 * 프레임: 종류 1바이트 + 길이 4바이트(BE) + 내용.
 *  글래스→폰: A 마이크(16kHz PCM), P 사진(JPEG, 빈 내용이면 실패), S 종료
 *  폰→글래스: R 준비됨, A 음성(24kHz PCM), F 재생 중단, C 촬영 요청, E 오류 문장, S 종료
 */
@SuppressLint("MissingPermission", "StaticFieldLeak") // app context 만 담는다
object LiveBridge {
    private val UUID_LIVE: UUID = UUID.fromString("c3a1f8d2-6b4e-4f0a-9a57-2d8e1b7c4a90")
    private const val PHOTO_TIMEOUT_MS = 10_000L
    private val main = Handler(Looper.getMainLooper())

    /** 대화 중인지(화면 표시용). */
    var active by mutableStateOf(false)
        private set
    var sendingPhoto by mutableStateOf(false)
        private set

    @Volatile private var listening = false
    private var server: BluetoothServerSocket? = null
    private var session: Session? = null

    /** 서비스가 켜져 있는 동안 글래스의 접속을 기다린다. */
    fun listen(ctx: Context) {
        if (listening) return
        listening = true
        val app = ctx.applicationContext
        thread(name = "LiveServer", isDaemon = true) {
            val adapter = app.getSystemService(BluetoothManager::class.java).adapter
            while (listening) {
                try {
                    if (adapter == null || !adapter.isEnabled) { Thread.sleep(5_000); continue }
                    val s = adapter.listenUsingRfcommWithServiceRecord("InmoLive", UUID_LIVE)
                    server = s
                    while (listening) {
                        val socket = s.accept()
                        // 설정해 둔 글래스만 받는다.
                        if (socket.remoteDevice?.address != Prefs.address(app)) { socket.close(); continue }
                        main.post { begin(app, socket) }
                    }
                } catch (e: Exception) {
                    if (listening) runCatching { Thread.sleep(3_000) }
                } finally {
                    runCatching { server?.close() }
                }
            }
        }
    }

    fun shutdown() {
        listening = false
        runCatching { server?.close() }
        stop()
    }

    private fun begin(app: Context, socket: BluetoothSocket) {
        session?.end()
        val next = Session(app, socket)
        session = next
        active = true
        next.start() // 바로 실패해 끝나도 위 상태가 먼저 있어야 정리된다
    }

    fun stop() {
        main.post { session?.end() }
    }

    /** 대화 중에 지금 보이는 장면 한 장을 보낸다. */
    fun sendPhoto() {
        main.post { session?.onePhoto() }
    }

    private class Session(private val app: Context, private val socket: BluetoothSocket) {
        private val settings = LiveSettings(app)
        private val outbox = LinkedBlockingDeque<Pair<Char, ByteArray>>()
        private val searcher = WebSearcher(app, main)
        private val wakeLock = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "inmocustom:live")
        private var live: LiveSession? = null
        @Volatile private var ended = false
        private var ready = false
        private val photoCalls = mutableMapOf<String, String>()
        private var photoWaiter: ((ByteArray?) -> Unit)? = null
        /** AI 가 부른 촬영의 결과를 기다리는 중. 이때 들리는 소리를 보내면 AI 가 끼어들기로 보고 호출을 취소한다. */
        @Volatile private var awaitingTool = false
        private val photoTimeout = Runnable { photoArrived(null) }
        private var micBytes = 0L
        private var startedAt = 0L

        fun start() {
            wakeLock.acquire(60 * 60 * 1000L)
            Chat.newRoom()
            startedAt = SystemClock.elapsedRealtime()
            GlassController.log(Lang.s(R.string.live_started))
            thread(name = "LiveWrite", isDaemon = true) { writeLoop() }
            if (!settings.hasKey) return fail(Lang.s(R.string.live_no_key))
            thread(name = "LiveRead", isDaemon = true) { readLoop() }
            val photoTool = settings.voicePhoto && settings.photoInterval < 0
            val session = LiveSession(
                key = settings.key,
                setup = { GeminiJson.liveSetup(settings.model, Lang.s(R.string.live_system), it, photoTool, settings.webSearch) },
                main = main,
                onReady = {
                    if (ended || ready) return@LiveSession
                    ready = true
                    put('R')
                    if (settings.photoInterval >= 0) nextPhoto()
                },
                onAudio = { put('A', it) },
                onInterrupted = {
                    outbox.removeAll { it.first == 'A' }
                    put('F')
                    Chat.interrupted("live")
                },
                onTranscript = { fromUser, text -> if (!ended) Chat.stream("live", fromUser, text) },
                onFailed = { if (!ended) fail(Lang.s(R.string.live_failed, it)) },
                onToolCall = { call, name, args ->
                    if (ended) return@LiveSession
                    GlassController.log("tool $name")
                    when (name) {
                        GeminiJson.TAKE_PHOTO -> { photoCalls[call] = name; awaitingTool = true; onePhoto() }
                        GeminiJson.WEB_SEARCH -> search(call, args.optString("query"))
                        else -> live?.send(GeminiJson.toolResponse(call, name, ok = false))
                    }
                },
                onToolCancel = {
                    photoCalls.remove(it)
                    awaitingTool = photoCalls.isNotEmpty()
                    searcher.cancel(it)
                },
                onTurnComplete = { Chat.endTurn("live") },
            )
            live = session
            session.connect()
        }

        private fun fail(message: String) {
            GlassController.log(message)
            put('E', message.toByteArray())
            end()
        }

        fun end() {
            if (ended) return
            ended = true
            main.removeCallbacks(photoTimeout)
            photoWaiter = null
            searcher.cancelAll()
            live?.close()
            outbox.removeAll { it.first == 'A' }
            put('S') // 쓰기 스레드가 이것까지 보내고 소켓을 닫는다
            if (wakeLock.isHeld) wakeLock.release()
            if (session === this) {
                session = null
                active = false
                sendingPhoto = false
            }
            GlassController.log(
                Lang.s(R.string.live_stopped) + " (${(SystemClock.elapsedRealtime() - startedAt) / 1000}s, mic ${micBytes / 1024}KB)")
        }

        private fun put(type: Char, body: ByteArray = ByteArray(0)) {
            outbox.put(type to body)
        }

        private fun writeLoop() {
            try {
                val out = socket.outputStream
                while (true) {
                    val (type, body) = outbox.take()
                    val n = body.size
                    out.write(byteArrayOf(type.code.toByte(), (n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + body)
                    out.flush()
                    if (type == 'S') break
                }
                Thread.sleep(300) // 마지막 프레임이 나갈 시간
            } catch (e: Exception) {
                main.post { end() }
            } finally {
                runCatching { socket.close() }
            }
        }

        private fun readLoop() {
            val chunk = ByteArrayOutputStream()
            try {
                val input = DataInputStream(socket.inputStream)
                while (true) {
                    val type = input.readByte().toInt().toChar()
                    val size = input.readInt()
                    require(size in 0..4_000_000)
                    val body = ByteArray(size).also { input.readFully(it) }
                    when (type) {
                        'A' -> {
                            micBytes += size
                            chunk.write(body)
                            if (chunk.size() >= 3200) { // 100ms
                                val pcm = chunk.toByteArray()
                                live?.send(GeminiJson.realtime("audio", "audio/pcm;rate=16000",
                                    if (awaitingTool) ByteArray(pcm.size) else pcm))
                                chunk.reset()
                            }
                        }
                        'P' -> main.post { photoArrived(body.takeIf { it.isNotEmpty() }) }
                        'S' -> break
                    }
                }
            } catch (_: Exception) {
            }
            main.post { end() }
        }

        private fun requestPhoto(done: (ByteArray?) -> Unit) {
            sendingPhoto = true
            photoWaiter = done
            put('C')
            main.postDelayed(photoTimeout, PHOTO_TIMEOUT_MS)
        }

        private fun photoArrived(bytes: ByteArray?) {
            main.removeCallbacks(photoTimeout)
            val waiter = photoWaiter ?: return
            photoWaiter = null
            sendingPhoto = false
            if (!ended) waiter(bytes)
        }

        private fun deliver(bytes: ByteArray) {
            live?.send(GeminiJson.realtime("video", "image/jpeg", bytes))
            Chat.add(true, "", bytes)
            GlassController.log("photo ${bytes.size / 1024}KB")
        }

        fun onePhoto() {
            if (ended || !ready || photoWaiter != null) return // 이미 찍는 중이면 그 사진으로 함께 답한다
            requestPhoto { bytes ->
                if (bytes == null) GlassController.log(Lang.s(R.string.live_photo_failed)) else deliver(bytes)
                respondPhotoCalls(bytes)
            }
        }

        private fun respondPhotoCalls(jpeg: ByteArray?) {
            photoCalls.forEach { (call, name) ->
                live?.send(GeminiJson.photoResponse(call, name, jpeg))
            }
            photoCalls.clear()
            awaitingTool = false
        }

        private fun nextPhoto() {
            if (ended) return
            val started = SystemClock.elapsedRealtime()
            requestPhoto { bytes ->
                bytes?.let(::deliver)
                // 초당 1장 제한을 넘지 않게 한다. 실패하면 잠시 쉰다.
                val rest = settings.photoInterval * 1000L - (SystemClock.elapsedRealtime() - started)
                main.postDelayed({ nextPhoto() }, maxOf(rest, if (bytes == null) 3000L else 1000L))
            }
        }

        private fun search(call: String, query: String) {
            if (query.isBlank()) { live?.send(GeminiJson.searchResponse(call, null)); return }
            val line = "🔎 $query"
            GlassController.log(line)
            Chat.add(false, line)
            searcher.search(call, query) { text ->
                if (!ended) live?.send(GeminiJson.searchResponse(call, text))
            }
        }
    }

    /** 글래스에 LIVE 시작/종료를 부탁한다(폰 화면의 버튼). 글래스가 이 서버로 다시 붙어 온다. */
    suspend fun ask(ctx: Context, start: Boolean): Boolean =
        OverlayLink.send(ctx, JSONObject().put("type", "live").put("action", if (start) "start" else "stop").toString())
}
