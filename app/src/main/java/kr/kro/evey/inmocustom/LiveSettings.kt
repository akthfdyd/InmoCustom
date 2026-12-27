package kr.kro.evey.inmocustom

import android.content.Context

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
    }
}
