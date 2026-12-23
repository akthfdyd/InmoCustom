package kr.kro.evey.inmocustom

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 다른 앱의 "공유"로 받은 링크를 글래스(오버레이 앱)에서 열도록 보낸다. 화면은 없다. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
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
