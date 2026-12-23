package kr.kro.evey.inmocustom

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 실험(디버그 전용): adb 로 오버레이 앱에 텍스트를 보낸다. */
object LinkTest {
    fun run(ctx: Context, text: String) {
        CoroutineScope(Dispatchers.IO).launch {
            OverlayLink.send(ctx.applicationContext, org.json.JSONObject().put("type", "hud").put("text", text).toString())
        }
    }

    fun notify(ctx: Context, text: String) {
        CoroutineScope(Dispatchers.IO).launch {
            OverlayLink.send(ctx.applicationContext, org.json.JSONObject().put("type", "notify").put("app", "Test")
                .put("title", "배너 시험").put("text", text).toString())
        }
    }

    /** "코드,거리m,다음장소" 형식(예: 3,144,시험장소)으로 길안내 HUD 를 시험한다. 코드 -1 이면 종료. */
    fun navi(ctx: Context, spec: String) {
        CoroutineScope(Dispatchers.IO).launch {
            val p = spec.split(",", limit = 3)
            val json = if (p[0] == "-1") """{"type":"navi","end":true}""" else
                org.json.JSONObject().put("type", "navi").put("code", p[0].toInt()).put("dist", p.getOrNull(1)?.toInt() ?: 0)
                    .put("next", p.getOrNull(2) ?: "").put("title", "test").toString()
            OverlayLink.sendKeep(ctx.applicationContext, json)
        }
    }
}
