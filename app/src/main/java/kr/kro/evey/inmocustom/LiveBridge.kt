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
 *  폰→글래스: R 준비됨, A 음성(24kHz PCM), F 재생 중단, C 촬영 요청, E 오류 문장, S 종료,
 *            T 상태음(lost: AI 끊김, restored: 다시 연결, mic: 마이크가 안 옴), K 링크 깨우기(내용 없음)
 */
/** 글래스를 거쳐 하는 AI 기능. */
enum class LiveMode(val title: Int) {
    TALK(R.string.live_title), TRANSLATE(R.string.ai_translate),
    INTERPRET(R.string.ai_interpret), DUPLEX(R.string.ai_duplex),
}

@SuppressLint("MissingPermission", "StaticFieldLeak") // app context 만 담는다
object LiveBridge {
    private val UUID_LIVE: UUID = UUID.fromString("c3a1f8d2-6b4e-4f0a-9a57-2d8e1b7c4a90")
    private const val PHOTO_TIMEOUT_MS = 10_000L
    private const val MODE_WAIT_MS = 15_000L
    private const val RESUME_WAIT_MS = 60_000L
    private const val MIC_CHECK_MS = 5_000L
    private const val KEEP_AWAKE_MS = 2_000L
    private const val MIC_BYTES_PER_CHECK = 32 * MIC_CHECK_MS // 16kHz 16bit = 1ms 당 32바이트
    private val main = Handler(Looper.getMainLooper())

    /** 대화 중인지(화면 표시용). */
    var active by mutableStateOf(false)
        private set
    var sendingPhoto by mutableStateOf(false)
        private set
    /** 조용히 대화: 글래스 마이크 소리를 보내지 않고 AI 음성도 글래스로 내지 않는다. 대화마다 꺼진 채 시작한다. */
    var quiet by mutableStateOf(false)
        private set
    /** 진행 중인 대화의 종류. */
    var mode by mutableStateOf(LiveMode.TALK)
        private set

    /** 폰에서 고른 종류. 곧 붙어 올 글래스의 접속에 적용한다. 글래스에서 시작하면 LIVE 대화다. */
    private var requested = LiveMode.TALK
    private var requestedAt = 0L

    /** 글래스와의 블루투스가 끊겨 끝난 대화. 곧 다시 붙으면 이어받는다. */
    private class Resume(val kind: LiveMode, val handle: String?, val at: Long)
    private var resume: Resume? = null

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
        // 끝난 줄 모르는 이전 대화가 남아 있으면 글래스가 끊겨 다시 붙은 것이다.
        session?.let { resume = it.snapshot() }
        session?.end()
        val asked = requestedAt != 0L && SystemClock.elapsedRealtime() - requestedAt < MODE_WAIT_MS
        val last = resume?.takeIf { !asked && SystemClock.elapsedRealtime() - it.at < RESUME_WAIT_MS }
        resume = null
        val chosen = if (asked) requested else last?.kind ?: LiveMode.TALK
        requestedAt = 0
        val next = Session(app, socket, chosen, last?.handle)
        session = next
        mode = chosen
        quiet = false
        active = true
        next.start() // 바로 실패해 끝나도 위 상태가 먼저 있어야 정리된다
    }

    fun stop() {
        main.post { session?.end() }
    }

    /** 메인 스레드에서 부른다. */
    fun muteTalk(on: Boolean) {
        session?.quiet(on)
    }

    /** 글로 쓴 말을 LIVE 대화에 보낸다. 지금 보낼 수 없으면 false. 메인 스레드에서 부른다. */
    fun sendText(text: String): Boolean = session?.text(text) == true

    /** 대화 중에 지금 보이는 장면 한 장을 보낸다. */
    fun sendPhoto() {
        main.post { session?.onePhoto() }
    }

    /** 폰으로 찍은 사진을 LIVE 대화에 보낸다. 메인 스레드에서 부른다. */
    fun sendPhonePhoto(jpeg: ByteArray): Boolean = session?.phonePhoto(jpeg) == true

    private class Session(
        private val app: Context,
        private val socket: BluetoothSocket,
        private val kind: LiveMode,
        private val resumeHandle: String?,
    ) {
        private val settings = LiveSettings(app)
        private val outbox = LinkedBlockingDeque<Pair<Char, ByteArray>>()
        private val searcher = WebSearcher(app, main)
        private val wakeLock = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "inmocustom:live")
        @Volatile private var live: LiveSession? = null
        /** 양방향 통역에서 상대 언어로 옮기는 두 번째 연결. 그 밖에는 없다. */
        @Volatile private var toThem: LiveSession? = null
        /** 상대방 말을 폰 마이크로 듣는지. 대화를 시작할 때 정한다. */
        private val usePhoneMic = settings.phoneMic && (kind == LiveMode.TRANSLATE || kind == LiveMode.DUPLEX)
        private val glassGate = SpeechGate()
        private val phoneGate = SpeechGate()
        private var speaker: PhoneSpeaker? = null
        private var phoneMic: PhoneMic? = null
        @Volatile private var ended = false
        private var ready = false
        private val photoCalls = mutableMapOf<String, String>()
        private var photoWaiter: ((ByteArray?) -> Unit)? = null
        /** AI 가 부른 촬영의 결과를 기다리는 중. 이때 들리는 소리를 보내면 AI 가 끼어들기로 보고 호출을 취소한다. */
        @Volatile private var awaitingTool = false
        @Volatile private var silent = false
        private val photoTimeout = Runnable { photoArrived(null) }
        private var micBytes = 0L
        private var startedAt = 0L
        private var micChecked = 0L
        private var micSilentWarned = false
        private var micExpected = true
        private val micCheck = object : Runnable {
            override fun run() {
                if (ended) return
                val got = micBytes - micChecked
                micChecked = micBytes
                if (micExpected && got < MIC_BYTES_PER_CHECK * 7 / 10) {
                    GlassController.log("글래스 마이크 수신 부족: ${got * 100 / MIC_BYTES_PER_CHECK}%")
                }
                if (micExpected && got == 0L) {
                    if (!micSilentWarned) status("mic")
                    micSilentWarned = true
                } else micSilentWarned = false
                main.postDelayed(this, MIC_CHECK_MS)
            }
        }

        private fun status(name: String) = put('T', name.toByteArray())

        /**
         * 폰이 보낼 것이 없으면 블루투스가 절전(sniff, 500ms 간격)에 들어가 글래스의 마이크 전송이 거의 멈춘다.
         * 그러면 AI 가 답하지 않아 계속 절전에 머문다. 작은 프레임을 주기적으로 보내 깨워 둔다.
         */
        private val keepAwake = object : Runnable {
            override fun run() {
                if (ended) return
                put('K')
                main.postDelayed(this, KEEP_AWAKE_MS)
            }
        }

        private fun linkChanged(lost: Boolean) = status(if (lost) "lost" else "restored")

        private fun resetTools() {
            photoCalls.clear()
            awaitingTool = false
        }

        fun start() {
            wakeLock.acquire(60 * 60 * 1000L)
            Chat.newRoom()
            startedAt = SystemClock.elapsedRealtime()
            GlassController.log(Lang.s(if (kind == LiveMode.TALK) R.string.live_started else kind.title))
            thread(name = "LiveWrite", isDaemon = true) { writeLoop() }
            main.postDelayed(keepAwake, KEEP_AWAKE_MS)
            if (!settings.hasKey) return fail(Lang.s(R.string.live_no_key))
            thread(name = "LiveRead", isDaemon = true) { readLoop() }
            if (kind != LiveMode.TALK) return startTranslate()
            val photoTool = settings.voicePhoto && settings.photoInterval < 0
            val session = LiveSession(
                key = settings.key,
                setup = { GeminiJson.liveSetup(settings.model, Lang.s(R.string.live_system), it, photoTool, settings.webSearch) },
                main = main,
                onReady = {
                    if (ended || ready) return@LiveSession
                    ready = true
                    put('R')
                    startMicCheck()
                    if (settings.photoInterval >= 0) nextPhoto()
                },
                onAudio = { if (!silent) put('A', it) },
                onInterrupted = {
                    outbox.removeAll { it.first == 'A' }
                    put('F')
                    Chat.interrupted("live")
                },
                onTranscript = { fromUser, text -> if (!ended) Chat.stream("live", fromUser, text) },
                onFailed = { if (!ended) fail(Lang.s(R.string.live_failed, it)) },
                onLink = ::linkChanged,
                onReset = ::resetTools,
                log = GlassController::log,
                watchResponse = true,
                initialHandle = resumeHandle,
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

        // ── 통역: 통역 모델은 목표 언어로 들리는 소리는 다시 말하지 않는다.

        private fun startTranslate() {
            if (usePhoneMic && app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return fail(Lang.s(R.string.mic_permission))
            if (kind != LiveMode.TRANSLATE) speaker = PhoneSpeaker(app)
            val count = if (kind == LiveMode.DUPLEX) 2 else 1
            var connected = 0

            fun connect(target: String, toPhone: Boolean, channel: String, showInput: Boolean): LiveSession {
                var counted = false
                val gate = if (toPhone) phoneGate else glassGate
                return LiveSession(
                    key = settings.key,
                    setup = { GeminiJson.translateSetup(settings.translateModel, target, settings.translateVoice) },
                    main = main,
                    onReady = {
                        if (ended || counted) return@LiveSession
                        counted = true
                        if (++connected < count) return@LiveSession
                        ready = true
                        micExpected = !(usePhoneMic && kind == LiveMode.TRANSLATE)
                        startMicCheck()
                        // 되울림은 폰이 막으므로 글래스는 마이크를 끄지 않는다.
                        put('R', JSONObject().put("mute", false).put("camera", false)
                            .put("mic", !(usePhoneMic && kind == LiveMode.TRANSLATE)).toString().toByteArray())
                        if (usePhoneMic) phoneMic = PhoneMic(app) { pcm ->
                            // 내 말을 옮긴 소리가 폰 스피커로 나가는 동안은 폰 마이크를 막는다.
                            live?.sendAudio(pcm, mute = phoneGate.playing)
                        }
                    },
                    onAudio = {
                        if (!ended && gate.accept(it)) { if (toPhone) speaker?.play(it) else put('A', it) }
                    },
                    onInterrupted = {
                        if (toPhone) speaker?.flush() else { outbox.removeAll { f -> f.first == 'A' }; put('F') }
                        gate.flushed()
                        Chat.interrupted(channel)
                    },
                    onTranscript = { fromUser, text ->
                        if (!ended && (showInput || !fromUser)) Chat.stream(channel, fromUser, text)
                    },
                    onTurnComplete = { Chat.endTurn(channel) },
                    onFailed = { if (!ended) fail(Lang.s(R.string.live_failed, it)) },
                    onLink = ::linkChanged,
                    log = GlassController::log,
                )
            }

            val first = when (kind) {
                LiveMode.INTERPRET -> connect(settings.theirLanguage, toPhone = true, "them", showInput = true)
                else -> connect(settings.myLanguage, toPhone = false, "me", showInput = true)
            }
            live = first
            // 폰 마이크를 쓰면 두 연결이 서로 다른 소리를 듣는다. 그때는 내 말의 자막도 남긴다.
            if (kind == LiveMode.DUPLEX) toThem = connect(settings.theirLanguage, toPhone = true, "them", showInput = usePhoneMic)
            first.connect()
            toThem?.connect()
        }

        private fun LiveSession.sendAudio(pcm: ByteArray, mute: Boolean = false) =
            send(GeminiJson.realtime("audio", "audio/pcm;rate=16000", if (mute) ByteArray(pcm.size) else pcm))

        /** 글래스 마이크의 100ms 조각을 지금 대화에 맞게 보낸다. */
        private fun feedGlassesMic(pcm: ByteArray) {
            when (kind) {
                LiveMode.TALK -> live?.sendAudio(pcm, mute = awaitingTool || silent)
                LiveMode.TRANSLATE -> if (!usePhoneMic) live?.sendAudio(pcm)
                LiveMode.INTERPRET -> live?.sendAudio(pcm)
                LiveMode.DUPLEX -> {
                    // 한쪽 번역음을 다른 연결이 다시 번역하지 않게, 소리가 나는 동안은 무음을 보낸다.
                    if (!usePhoneMic) live?.sendAudio(pcm, mute = phoneGate.playing)
                    toThem?.sendAudio(pcm, mute = phoneGate.playing || glassGate.playing)
                }
            }
        }

        private fun startMicCheck() {
            micChecked = micBytes
            main.removeCallbacks(micCheck)
            main.postDelayed(micCheck, MIC_CHECK_MS)
        }

        /** 글래스와의 블루투스가 예고 없이 끊겼다. 다시 붙을 때를 위해 대화를 기억한다. */
        fun snapshot() = Resume(kind, live?.handle, SystemClock.elapsedRealtime())

        private fun linkDropped(why: String) {
            if (ended) return
            GlassController.log("글래스 LIVE 연결 끊김: $why")
            resume = snapshot()
            end()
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
            main.removeCallbacks(micCheck)
            main.removeCallbacks(keepAwake)
            photoWaiter = null
            searcher.cancelAll()
            live?.close()
            toThem?.close()
            phoneMic?.release()
            speaker?.release()
            // 폰 마이크를 쓰느라 올린 서비스 유형을 되돌린다.
            if (usePhoneMic) runCatching { app.startService(GlassService.micIntent(app, false)) }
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
                main.post { linkDropped("송신 ${e.message}") }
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
                                feedGlassesMic(chunk.toByteArray())
                                chunk.reset()
                            }
                        }
                        'P' -> main.post { photoArrived(body.takeIf { it.isNotEmpty() }) }
                        'S' -> break
                    }
                }
            } catch (e: Exception) {
                main.post { linkDropped("수신 ${e.message}") }
                return
            }
            main.post {
                if (!ended) GlassController.log("글래스에서 LIVE 종료")
                end()
            }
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

        fun quiet(on: Boolean) {
            if (ended || kind != LiveMode.TALK) return
            silent = on
            quiet = on
            if (on) { // 지금 나오는 소리도 멈춘다
                outbox.removeAll { it.first == 'A' }
                put('F')
            }
        }

        fun text(text: String): Boolean {
            // 촬영 결과를 기다릴 때 말을 보내면 AI 가 그 호출을 취소한다.
            if (ended || !ready || kind != LiveMode.TALK || awaitingTool) return false
            Chat.endTurn("live")
            Chat.add(true, text)
            live?.send(GeminiJson.realtimeText(text))
            return true
        }

        fun phonePhoto(jpeg: ByteArray): Boolean {
            if (ended || !ready || kind != LiveMode.TALK) return false
            deliver(jpeg)
            // 영상만 보내면 AI 가 글래스 사진과 구분하지 못하고 다시 찍을 수 있어 말로도 알린다.
            live?.send(GeminiJson.realtimeText(
                "I just sent you a close-up photo taken with my phone. Use that photo for my next question and do not " +
                    "call take_photo for it. For now, only say very briefly that you received it, in my language."))
            return true
        }

        fun onePhoto() {
            if (ended || !ready || kind != LiveMode.TALK || photoWaiter != null) return // 이미 찍는 중이면 그 사진으로 함께 답한다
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
    suspend fun ask(ctx: Context, start: Boolean, kind: LiveMode = LiveMode.TALK): Boolean {
        if (start) { requested = kind; requestedAt = SystemClock.elapsedRealtime() }
        val sent = OverlayLink.send(ctx,
            JSONObject().put("type", "live").put("action", if (start) "start" else "stop").toString())
        if (!sent) requestedAt = 0
        return sent
    }
}
