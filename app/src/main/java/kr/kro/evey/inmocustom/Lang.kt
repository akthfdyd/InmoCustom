package kr.kro.evey.inmocustom

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import java.util.Locale

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.app = this
        Chat.load(this)
    }
}

/** 앱 표시 언어. 시스템 언어와 무관하게 앱 설정을 따른다(액티비티·서비스 공통). */
object Lang {
    /** 지원 언어 코드와 그 언어로 쓴 이름(설정 화면 표시용). */
    val supported = listOf("ko" to "한국어", "en" to "English", "zh" to "中文", "ja" to "日本語", "ru" to "Русский")

    lateinit var app: Context

    /** 시스템 언어가 지원 목록에 있으면 그것, 없으면 영어. */
    fun systemDefault(): String {
        val l = Locale.getDefault().language
        return if (supported.any { it.first == l }) l else "en"
    }

    /** 이 언어로 리소스를 읽는 컨텍스트(액티비티 attachBaseContext 용). */
    fun wrap(base: Context): Context {
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale(Prefs.lang(base)))
        return base.createConfigurationContext(cfg)
    }

    private var cached: Pair<String, Context>? = null

    private fun localized(): Context {
        val code = Prefs.lang(app)
        cached?.let { if (it.first == code) return it.second }
        return wrap(app).also { cached = code to it }
    }

    fun s(@StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) localized().getString(id) else localized().getString(id, *args)
}

/** 상태에 저장하는 "나중에 번역할 문장". 화면에 그릴 때 현재 언어로 바꾼다. */
data class Msg(@StringRes val id: Int, val args: List<Any> = emptyList()) {
    fun text(): String = Lang.s(id, *args.toTypedArray())
}

fun msg(@StringRes id: Int, vararg a: Any) = Msg(id, a.toList())
