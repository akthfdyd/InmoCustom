package kr.kro.evey.inmocustom

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 다른 앱의 "공유"로 받은 링크를 글래스(오버레이 앱)에서 열도록 보낸다. 화면은 없다. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        publishShareShortcut(app) // 다시 등록하면 사용 기록이 남아 직접 공유 줄의 앞쪽에 놓이기 쉽다
        val url = Regex("""https?://\S+""").find(intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty())?.value
        if (url == null) {
            Toast.makeText(app, Lang.s(R.string.share_no_link), Toast.LENGTH_SHORT).show()
        } else {
            CoroutineScope(Dispatchers.IO).launch {
                val ok = OverlayLink.send(app, org.json.JSONObject().put("type", "open").put("url", url).toString())
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, Lang.s(if (ok) R.string.share_sent else R.string.share_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
        finish()
    }
}

/** 공유 창 맨 윗줄(직접 공유)에 이 앱을 올리는 바로가기. res/xml/shortcuts.xml 의 share-target 과 짝이다. */
fun publishShareShortcut(ctx: Context) {
    val shortcut = ShortcutInfoCompat.Builder(ctx, "share_glasses")
        .setShortLabel(Lang.s(R.string.share_label))
        .setIcon(IconCompat.createWithResource(ctx, R.drawable.ic_launcher))
        .setIntent(Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
        .setCategories(setOf("kr.kro.evey.inmocustom.category.SHARE_TARGET"))
        .setLongLived(true)
        .build()
    ShortcutManagerCompat.pushDynamicShortcut(ctx, shortcut)
}
