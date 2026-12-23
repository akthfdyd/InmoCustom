package kr.kro.evey.inmocustom

import android.app.Notification
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 네이버지도 길안내 알림을 읽어 공식 앱과 같은 navi_info_im 으로 글래스에 보낸다. */
object NaviBridge {
    const val NAVER = "com.nhn.android.nmap"
    @Volatile private var active = false
    @Volatile private var lastJson: String? = null
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    private var beat: kotlinx.coroutines.Job? = null
    private const val BEAT_MS = 1_500L // 글래스 안내 카드는 새 메시지가 계속 와야 유지된다(몇 초 뒤 사라짐)

    @Volatile private var lastOverlayJson: String? = null
    private fun overlayMode() = Prefs.naviMode(Lang.app) == "overlay"

    private fun startBeat() {
        if (beat?.isActive == true) return
        beat = scope.launch {
            var tick = 0
            while (active) {
                delay(BEAT_MS)
                if (overlayMode()) {
                    // 오버레이 HUD 는 8초 동안 신호가 없으면 스스로 지운다 → 안내가 이어지는 동안 3초마다 마지막 값을 다시 보낸다
                    if (++tick % 2 == 0) lastOverlayJson?.let { OverlayLink.sendKeep(Lang.app, it) }
                } else lastJson?.let { GlassController.sendRaw(it) }
            }
        }
    }
    @Volatile private var lastKey = ""
    private val _info = kotlinx.coroutines.flow.MutableStateFlow("")
    val info: kotlinx.coroutines.flow.StateFlow<String> = _info

    fun isNaverNavi(sbn: StatusBarNotification) =
        sbn.packageName == NAVER && (sbn.notification.channelId ?: "").contains("NAVIGATION", ignoreCase = true)

    data class Turn(val code: Int, val known: Boolean)

    /** 안내 제목(예: "OO에서 오른쪽 방향")에서 회전 코드를 뽑는다. 모르는 문구는 직진(1)으로 두고 known=false. */
    fun turnOf(title: String): Turn {
        val t = title.replace(" ", "")
        Regex("(\\d+)번째출구").find(t)?.let { return Turn(50 + it.groupValues[1].toInt().coerceIn(1, 9), true) }
        return when {
            "도착" in t || "목적지" in t -> Turn(60, true)
            "회전교차로" in t || "로터리" in t -> Turn(51, true)
            "유턴" in t || "U턴" in t -> Turn(4, true)
            "좌회전" in t || "왼쪽" in t -> Turn(2, true)
            "우회전" in t || "오른쪽" in t -> Turn(3, true)
            "직진" in t -> Turn(1, true)
            else -> Turn(1, false)
        }
    }

    /** "144m 남음", "1.2km 남음" → 미터 */
    fun meters(text: String): Int? {
        val m = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(km|m|킬로미터|미터)").find(text) ?: return null
        val v = m.groupValues[1].toDouble()
        return if (m.groupValues[2].startsWith("k") || m.groupValues[2] == "킬로미터") (v * 1000).toInt() else v.toInt()
    }

    fun onPosted(sbn: StatusBarNotification) {
        val e = sbn.notification.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isEmpty()) return
        val key = "$title|$text"
        if (key == lastKey) return
        lastKey = key

        val turn = turnOf(title)
        val dist = meters(text) ?: 0
        val next = title.substringBefore("에서", "").takeIf { it.isNotBlank() }
        if (!turn.known) GlassController.log("내비: 모르는 안내 문구 \"$title\" / \"$text\"")
        val overlay = overlayMode()
        val oJson = org.json.JSONObject().put("type", "navi").put("code", turn.code).put("dist", dist)
            .put("next", next ?: "").put("title", title).toString()
        // 오버레이 모드: 전용 연결(열어 둠)로 보낸다. 닿지 않으면 이번 안내만 글래스 기본 카드로 대신 보낸다.
        var viaOverlay = false
        if (overlay) {
            lastOverlayJson = oJson
            active = true
            val app = Lang.app
            scope.launch {
                if (!OverlayLink.sendKeep(app, oJson)) sendGlassCard(turn.code, next, dist)
            }
            viaOverlay = true
        }
        val ok = if (viaOverlay) true else sendGlassCard(turn.code, next, dist)
        startBeat()
        _info.value = Lang.s(R.string.navi_info, Lang.s(if (ok) R.string.navi_sent else R.string.navi_no_glass), turn.code, dist, title)
        GlassController.log("내비 ${_info.value}")
    }

    private var glassStarted = false
    private fun sendGlassCard(code: Int, next: String?, dist: Int): Boolean {
        if (!glassStarted) {
            GlassController.sendRaw(Protocol.navi(0, null, null, 0, 0, 0, state = "StartNavigation", mapType = 4))
            glassStarted = true
        }
        // 알림에는 전체 남은 거리/시간이 없어 다음 회전까지의 거리로 채운다(시간은 0)
        val json = Protocol.navi(code, next, null, dist, dist, 0)
        lastJson = json
        return GlassController.sendRaw(json)
    }

    private fun endOverlay() {
        lastOverlayJson = null
        val app = Lang.app
        scope.launch {
            OverlayLink.sendKeep(app, "{\"type\":\"navi\",\"end\":true}")
            OverlayLink.closeKeep()
        }
    }

    /** 스위치를 끌 때: 재전송을 멈춘다. */
    fun stop() { endOverlay(); active = false; glassStarted = false; lastKey = ""; lastJson = null; beat?.cancel() }

    fun onRemoved() {
        if (!active) return
        endOverlay()
        active = false; glassStarted = false; lastKey = ""; lastJson = null; beat?.cancel()
        _info.value = Lang.s(R.string.navi_ended)
        GlassController.log("내비: 네이버지도 안내 알림 종료")
    }
}
