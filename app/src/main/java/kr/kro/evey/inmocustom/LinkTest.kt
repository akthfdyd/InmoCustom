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
}
