package kr.kro.evey.inmocustom

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private fun sp(ctx: Context): SharedPreferences =
        (ctx.applicationContext ?: ctx).getSharedPreferences("inmocustom", Context.MODE_PRIVATE)

    /** 사용자가 "연결 유지"를 켜 둔 상태인가 (켜져 있으면 끊겨도 자동 재연결) */
    fun wanted(ctx: Context) = sp(ctx).getBoolean("wanted", false)
    fun setWanted(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("wanted", v).apply()

    fun address(ctx: Context): String? = sp(ctx).getString("address", null)
    fun setAddress(ctx: Context, v: String?) = sp(ctx).edit().putString("address", v).apply()

    fun naviBridge(ctx: Context) = sp(ctx).getBoolean("naviBridge", true)
    fun setNaviBridge(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("naviBridge", v).apply()

    /** 테마: "system" | "light" | "dark" */
    fun theme(ctx: Context) = sp(ctx).getString("theme", "system") ?: "system"
    fun setTheme(ctx: Context, v: String) = sp(ctx).edit().putString("theme", v).apply()

    /** 표시 언어. 처음 실행이면 시스템 언어(지원 목록에 없으면 영어)로 정해 저장한다. */
    fun lang(ctx: Context): String {
        val p = sp(ctx)
        val saved = p.getString("lang", null)
        if (saved != null && Lang.supported.any { it.first == saved }) return saved
        return Lang.systemDefault().also { p.edit().putString("lang", it).apply() }
    }
    fun setLang(ctx: Context, v: String) = sp(ctx).edit().putString("lang", v).apply()

    /** 글래스가 마지막으로 붙어 있던 Wi-Fi 이름(재연결 버튼이 이 이름으로 접속을 요청) */
    fun glassSsid(ctx: Context): String? = sp(ctx).getString("glassSsid", null)
    fun setGlassSsid(ctx: Context, v: String) = sp(ctx).edit().putString("glassSsid", v).apply()

    /** 사용자가 "내 폰 테더링 이름"으로 지정한 SSID(이름만 저장, 비밀번호는 저장하지 않는다) */
    fun tetherSsid(ctx: Context): String? = sp(ctx).getString("tetherSsid", null)
    fun setTetherSsid(ctx: Context, v: String?) =
        sp(ctx).edit().apply { if (v == null) remove("tetherSsid") else putString("tetherSsid", v) }.apply()

    /** 폰 캘린더를 글래스 오버레이 앱으로 보낼지 */
    fun calendarPush(ctx: Context) = sp(ctx).getBoolean("calendarPush", false)
    fun setCalendarPush(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("calendarPush", v).apply()

    /** 알림을 글래스에 띄우는 방식: "glass"(글래스 기본 알림) | "overlay"(오버레이 앱의 반투명 배너) */
    fun notifyMode(ctx: Context) = sp(ctx).getString("notifyMode", "glass") ?: "glass"
    fun setNotifyMode(ctx: Context, v: String) = sp(ctx).edit().putString("notifyMode", v).apply()

    /** 길안내를 글래스에 띄우는 방식: "glass"(글래스 기본 내비 카드) | "overlay"(오버레이 앱의 작은 HUD) */
    fun naviMode(ctx: Context) = sp(ctx).getString("naviMode", "glass") ?: "glass"
    fun setNaviMode(ctx: Context, v: String) = sp(ctx).edit().putString("naviMode", v).apply()

    fun forwardNotifications(ctx: Context) = sp(ctx).getBoolean("forward", true)
    fun setForwardNotifications(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("forward", v).apply()

    /** 알림 전달에서 제외할 패키지 */
    fun blocked(ctx: Context): Set<String> =
        sp(ctx).getStringSet("blocked", DEFAULT_BLOCKED) ?: DEFAULT_BLOCKED

    fun setBlocked(ctx: Context, v: Set<String>) = sp(ctx).edit().putStringSet("blocked", v).apply()

    private val DEFAULT_BLOCKED = setOf("android", "com.android.systemui", "com.inmo.inmolife")
}
