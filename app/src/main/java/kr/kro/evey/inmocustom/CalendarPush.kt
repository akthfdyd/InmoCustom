package kr.kro.evey.inmocustom

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * 폰의 캘린더(오늘·내일)를 글래스 오버레이 앱으로 보낸다.
 * 보내는 때: 글래스 연결 직후, 캘린더가 바뀔 때, 연결돼 있는 동안 30분마다.
 */
object CalendarPush {
    private const val TAG = "CalendarPush"
    private const val MAX_EVENTS = 20
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observer: ContentObserver? = null
    private var watcher: Job? = null
    private var debounce: Job? = null

    fun hasPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun enabled(ctx: Context) = Prefs.calendarPush(ctx) && hasPermission(ctx)

    /** GlassService 가 켜져 있는 동안 동작. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        Log.i(TAG, "start (watcher=${watcher != null})")
        if (watcher != null) return
        observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { pushSoon(app, 5_000) }
        }.also { app.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, it) }
        watcher = scope.launch {
            var wasConnected = false
            while (true) {
                val connected = GlassController.state.value.status == Status.CONNECTED
                if (connected && !wasConnected) { delay(3_000); pushNow(app) } // 바인딩이 끝날 시간
                wasConnected = connected
                delay(if (connected) 30 * 60_000L else 5_000L)
                if (connected && GlassController.state.value.status == Status.CONNECTED) pushNow(app)
            }
        }
    }

    fun stop(ctx: Context) {
        observer?.let { ctx.applicationContext.contentResolver.unregisterContentObserver(it) }
        observer = null
        watcher?.cancel(); watcher = null
    }

    /** 설정을 켰을 때 등 한 번 보낸다. */
    fun pushSoon(ctx: Context, afterMs: Long = 0) {
        val app = ctx.applicationContext
        debounce?.cancel()
        debounce = scope.launch { delay(afterMs); pushNow(app) }
    }

    private suspend fun pushNow(ctx: Context) {
        if (!enabled(ctx) || GlassController.state.value.status != Status.CONNECTED) {
            Log.i(TAG, "skip: enabled=${enabled(ctx)} status=${GlassController.state.value.status}"); return
        }
        val events = runCatching { query(ctx) }.onFailure { Log.w(TAG, "query failed: $it") }.getOrNull() ?: return
        Log.i(TAG, "push ${events.size} events")
        val arr = JSONArray()
        events.take(MAX_EVENTS).forEach {
            arr.put(JSONObject().put("t", it.title.take(60)).put("b", it.begin).put("e", it.end).put("a", it.allDay))
        }
        OverlayLink.send(ctx, JSONObject().put("type", "calendar").put("events", arr).toString())
    }

    private data class Ev(val title: String, val begin: Long, val end: Long, val allDay: Boolean)

    private fun query(ctx: Context): List<Ev> {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val startOfToday = cal.timeInMillis
        val y = cal.get(Calendar.YEAR); val m = cal.get(Calendar.MONTH); val d = cal.get(Calendar.DAY_OF_MONTH)
        cal.add(Calendar.DAY_OF_YEAR, 2)
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .also { ContentUris.appendId(it, startOfToday); ContentUris.appendId(it, cal.timeInMillis) }.build()
        // 종일 일정은 UTC 자정으로 저장돼 있어 "오늘 날짜의 UTC 자정"과 비교해야 어제 끝난 것을 거를 수 있다
        val todayUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(y, m, d, 0, 0, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val now = System.currentTimeMillis()
        val out = mutableListOf<Ev>()
        val workLoc = workingLocationIds(ctx)
        ctx.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_ID),
            // 캘린더 앱에서 "표시"로 되어 있는 캘린더의 일정만, 거절한 일정은 제외
            "${CalendarContract.Instances.VISIBLE} = 1 AND ${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED}",
            null, "${CalendarContract.Instances.BEGIN} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val title = c.getString(0) ?: continue
                val b = c.getLong(1); val e = c.getLong(2); val a = c.getInt(3) != 0
                if (c.getLong(4) in workLoc) continue
                if (!a && e < now) continue
                if (a && e <= todayUtc) continue
                out += Ev(title, b, e, a)
            }
        }
        // 같은 일정이 여러 캘린더에 있으면 한 번만 보낸다
        return out.distinctBy { Triple(it.title, it.begin, it.allDay) }
    }

    /** 구글 캘린더의 "근무 위치"(사무실/재택 등) 일정 id. 캘린더 앱의 일정 목록에는 안 보이는 일정이라 글래스에도 보내지 않는다. */
    private fun workingLocationIds(ctx: Context): Set<Long> {
        val ids = HashSet<Long>()
        runCatching {
            ctx.contentResolver.query(
                android.net.Uri.parse("content://com.android.calendar/extendedproperties"),
                arrayOf("event_id"), "name = ? AND value = ?",
                arrayOf("shared:calendarProviderEventType", "WORKING_LOCATION"), null
            )?.use { c -> while (c.moveToNext()) ids += c.getLong(0) }
        }.onFailure { Log.w("CalendarPush", "working-location lookup failed: $it") }
        return ids
    }
}
