package kr.kro.evey.inmocustom

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/**
 * 화면에 붙이지 않은 WebView 로 네이버를 검색해 AI 브리핑과 결과 목록의 글을 가져온다.
 * AI 브리핑은 늦게 채워지므로 글이 더 바뀌지 않을 때까지 기다린다. 모든 함수는 메인 스레드에서 부른다.
 */
class WebSearcher(private val context: Context, private val main: Handler) {
    private val running = mutableMapOf<String, () -> Unit>()

    /** 실패하면 done 에 null 을 준다. [id] 는 [cancel] 할 때 쓴다. */
    @SuppressLint("SetJavaScriptEnabled")
    fun search(id: String, query: String, done: (String?) -> Unit) {
        cancel(id)
        val view = runCatching { WebView(context) }.getOrElse { return done(null) }
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.webViewClient = WebViewClient()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 2400)
        view.onResume()
        view.resumeTimers()

        val started = SystemClock.elapsedRealtime()
        var last = ""
        var unchanged = 0
        lateinit var poll: Runnable
        fun end() {
            running.remove(id)
            main.removeCallbacks(poll)
            view.stopLoading()
            view.destroy()
        }
        poll = Runnable {
            view.evaluateJavascript(SCRIPT) { result ->
                if (running[id] == null) return@evaluateJavascript
                val page = runCatching { JSONObject(result) }.getOrNull()
                val text = page?.optString("text").orEmpty()
                unchanged = if (text == last) unchanged + 1 else 0
                last = text
                val elapsed = SystemClock.elapsedRealtime() - started
                val settled = elapsed > MIN_MS && text.length > 200 && unchanged >= 3 && !stillWriting(text)
                if (settled || elapsed > MAX_MS) {
                    end()
                    GlassController.log("search ${text.length}자 ${elapsed}ms")
                    done(clean(text).ifEmpty { null })
                } else {
                    main.postDelayed(poll, 700)
                }
            }
        }
        running[id] = ::end
        view.loadUrl("https://m.search.naver.com/search.naver?query=${Uri.encode(query)}")
        main.postDelayed(poll, 1500)
    }

    fun cancel(id: String) {
        running[id]?.invoke()
    }

    fun cancelAll() = running.values.toList().forEach { it() }

    companion object {
        private const val MIN_MS = 4_000L
        private const val MAX_MS = 15_000L
        private const val LIMIT = 6_000

        private const val SCRIPT =
            "(function(){var n=document.querySelector('#ct')||document.body;" +
                "return {url:location.href,text:n?n.innerText:''};})()"

        /** AI 개요를 아직 쓰는 중인지. */
        fun stillWriting(text: String) =
            listOf("생성 중", "생성하는 중", "Generating", "Searching…", "検索しています", "生成中").any { it in text }

        /** 빈 줄과 겹치는 줄을 없애고 길이를 줄인다. */
        fun clean(text: String): String = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .fold(mutableListOf<String>()) { lines, line -> lines.apply { if (lastOrNull() != line) add(line) } }
            .joinToString("\n").take(LIMIT)
    }
}
