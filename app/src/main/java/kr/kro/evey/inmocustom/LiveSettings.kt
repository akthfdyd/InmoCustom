package kr.kro.evey.inmocustom

import android.content.Context
import java.util.Locale

/** LIVE 대화 설정. API 키는 앱 전용 저장소에만 둔다(백업 꺼짐). */
class LiveSettings(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("live", Context.MODE_PRIVATE)

    var key: String
        get() = prefs.getString("geminiKey", "").orEmpty().takeIf(::isKeyText).orEmpty()
        set(value) = prefs.edit().putString("geminiKey", value.trim()).apply()
    val hasKey get() = key.isNotEmpty()

    var model: String
        get() = prefs.getString("liveModel", null)?.takeIf { it.isNotBlank() } ?: "gemini-live-1"
        set(value) = prefs.edit().putString("liveModel", value).apply()

    /** 마지막으로 받은 LIVE 모델 목록. */
    var models: List<String>
        get() = prefs.getStringSet("liveModels", emptySet())!!.sorted()
        set(value) {
            prefs.edit().putStringSet("liveModels", value.toSet()).apply()
            if (value.isNotEmpty() && model !in value) model = value.last()
        }

    var translateModel: String
        get() = prefs.getString("translateModel", null)?.takeIf { it.isNotBlank() } ?: "gemini-4-live-translate"
        set(value) = prefs.edit().putString("translateModel", value).apply()

    var translateModels: List<String>
        get() = prefs.getStringSet("translateModels", emptySet())!!.sorted()
        set(value) {
            prefs.edit().putStringSet("translateModels", value.toSet()).apply()
            if (value.isNotEmpty() && translateModel !in value) translateModel = value.last()
        }

    /** 통역 목소리 선택값. [SPEAKER_VOICE] 면 말하는 사람을 따라 한다. */
    var voiceChoice: String
        get() = prefs.getString("translateVoice", null) ?: voices.first()
        set(value) = prefs.edit().putString("translateVoice", value).apply()
    val translateVoice get() = voiceChoice.takeIf { it != SPEAKER_VOICE }

    var myLanguage: String
        get() = prefs.getString("myLanguage", null) ?: Locale.getDefault().language.let { if (it == "zh") "zh-Hans" else it }
        set(value) = prefs.edit().putString("myLanguage", value).apply()

    var theirLanguage: String
        get() = prefs.getString("theirLanguage", null) ?: "en"
        set(value) = prefs.edit().putString("theirLanguage", value).apply()

    /** 상대방 말을 폰 마이크로 듣는다(실시간·양방향 통역). 내 말은 항상 글래스 마이크를 쓴다. */
    var phoneMic: Boolean
        get() = prefs.getBoolean("phoneMic", false)
        set(value) = prefs.edit().putBoolean("phoneMic", value).apply()

    /** 말로 부탁하면 AI 가 스스로 사진을 찍는다. */
    var voicePhoto: Boolean
        get() = prefs.getBoolean("voicePhoto", true)
        set(value) = prefs.edit().putBoolean("voicePhoto", value).apply()

    var webSearch: Boolean
        get() = prefs.getBoolean("webSearch", true)
        set(value) = prefs.edit().putBoolean("webSearch", value).apply()

    /** 사진 간격(초). -1 이면 말하거나 버튼을 누를 때만, 0 이면 받는 즉시 다음 장. */
    var photoInterval: Int
        get() = prefs.getInt("livePhoto", -1)
        set(value) = prefs.edit().putInt("livePhoto", value).apply()

    companion object {
        /** HTTP 헤더와 URL 에 그대로 넣을 수 있는 글자만 키로 인정한다. */
        fun isKeyText(text: String) = text.isNotEmpty() && text.all { it.code in 33..126 }

        const val SPEAKER_VOICE = "speaker"

        /** Gemini 의 기본 제공 목소리. 앞의 넷은 여성, 뒤의 넷은 남성 음색이다. */
        val voices = listOf("Kore", "Aoede", "Leda", "Zephyr", "Puck", "Charon", "Fenrir", "Orus")

        val languages = listOf(
            "ko" to "한국어", "en" to "English", "zh-Hans" to "简体中文", "zh-Hant" to "繁體中文",
            "ja" to "日本語", "ru" to "Русский", "es" to "Español", "fr" to "Français",
            "de" to "Deutsch", "vi" to "Tiếng Việt", "th" to "ไทย")
    }
}
