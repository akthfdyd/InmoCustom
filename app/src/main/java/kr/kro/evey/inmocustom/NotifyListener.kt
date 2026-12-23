package kr.kro.evey.inmocustom

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/** 폰 알림을 글래스로 전달한다. 연결이 끊겨 있으면 컨트롤러가 큐에 보관한다. */
class NotifyListener : NotificationListenerService() {
    private val recent = LinkedHashMap<String, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        GlassController.init(this)
    }

    override fun onListenerConnected() {
        if (Prefs.wanted(this)) {
            runCatching { GlassService.start(this) } // 프로세스가 죽었다 살아난 경우 서비스 복구
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (NaviBridge.isNaverNavi(sbn)) NaviBridge.onRemoved()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // 네이버지도 길안내는 일반 알림이 아니라 내비 메시지로 변환(켜져 있을 때), 꺼져 있어도 일반 알림으로는 보내지 않는다
        if (NaviBridge.isNaverNavi(sbn)) {
            if (Prefs.naviBridge(this)) NaviBridge.onPosted(sbn)
            return
        }
        if (!Prefs.forwardNotifications(this)) return
        val pkg = sbn.packageName
        if (pkg == packageName || pkg in Prefs.blocked(this)) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (sbn.isOngoing) return

        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        // 같은 알림이 갱신으로 연달아 오는 것 방지
        val key = "$pkg|$title|$text"
        val now = System.currentTimeMillis()
        synchronized(recent) {
            recent.entries.removeAll { now - it.value > 3_000 }
            if (recent.containsKey(key)) return
            recent[key] = now
        }
        if (Prefs.notifyMode(this) == "overlay") {
            val app = applicationContext
            val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault("")
            val json = JSONObject().put("type", "notify").put("app", label)
                .put("title", title.take(80)).put("text", text.take(200)).toString()
            val time = sbn.postTime
            scope.launch {
                // 오버레이 앱에 닿지 않으면(꺼져 있거나 연결 실패) 글래스 기본 알림으로 대신 보낸다
                if (!OverlayLink.send(app, json)) GlassController.sendNotification(pkg, title.take(200), text.take(1000), time)
            }
        } else GlassController.sendNotification(pkg, title.take(200), text.take(1000), sbn.postTime)
    }
}
