package kr.kro.evey.inmocustom

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder

data class TransferProgress(val doneBytes: Long, val totalBytes: Long, val fileIdx: Int, val fileCount: Int, val current: String)

/**
 * 폰↔글래스 파일 복사. 목록/주소 교환은 블루투스(FsLink), 실제 데이터는 글래스가 연 임시 HTTP 서버(Wi-Fi)로 오간다.
 * 글래스가 항상 서버, 폰이 항상 클라이언트라서 올리기/내리기가 같은 서버를 쓴다.
 * 대상에 같은 이름이 있으면 덮어쓰지 않고 "이름 (1)" 로 저장한다.
 */
object FsTransfer {
    private class Endpoint(val base: String, val token: String) {
        fun url(route: String, path: String, extra: String = "") =
            URL("$base$route?p=${URLEncoder.encode(path, "UTF-8")}&t=$token$extra")
    }

    private suspend fun open(ctx: Context): Endpoint {
        val r = FsLink.call(ctx, JSONObject().put("type", "fs_serve"))
        GlassFs.fail(r)?.let { throw it }
        r!!
        val port = r.getInt("port"); val token = r.getString("token")
        val ips = r.getJSONArray("ips")
        android.util.Log.i("FsTransfer", "glass ips=$ips port=$port")
        for (i in 0 until ips.length()) {
            val ip = ips.getString(i)
            val res = withContext(Dispatchers.IO) {
                runCatching { Socket().use { it.connect(InetSocketAddress(ip, port), 8_000) } }
            }
            android.util.Log.i("FsTransfer", "probe $ip:$port -> ${res.exceptionOrNull() ?: "ok"}")
            if (res.isSuccess) return Endpoint("http://$ip:$port", token)
        }
        throw FsError(msg(R.string.files_net_err))
    }

    private suspend fun close(ctx: Context) = withContext(NonCancellable) {
        runCatching { FsLink.call(ctx, JSONObject().put("type", "fs_stop"), 3_000) }
    }

    private fun http(url: URL, method: String = "GET", len: Long = -1): HttpURLConnection =
        (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 5_000; readTimeout = 120_000
            if (len >= 0) { doOutput = true; setFixedLengthStreamingMode(len) }
        }

    private fun HttpURLConnection.ok() {
        if (responseCode != 200) throw FsError(msg(R.string.files_failed, "HTTP $responseCode"))
    }

    private fun getText(url: URL): String = http(url).run { try { ok(); inputStream.readBytes().toString(Charsets.UTF_8) } finally { disconnect() } }

    private class Meter(val total: Long, val files: Int, val cb: (TransferProgress) -> Unit) {
        var done = 0L; var idx = 0; var name = ""; private var last = 0L
        fun file(n: String) { idx++; name = n; emit(true) }
        fun add(n: Int) { done += n; emit(false) }
        private fun emit(force: Boolean) {
            val now = System.currentTimeMillis()
            if (force || now - last > 150) { last = now; cb(TransferProgress(done, total, idx, files, name)) }
        }
    }

    private suspend fun copy(i: InputStream, o: OutputStream, m: Meter) {
        val ctx = currentCoroutineContext()
        val buf = ByteArray(64 * 1024)
        while (true) {
            ctx.ensureActive()
            val n = i.read(buf); if (n < 0) break
            o.write(buf, 0, n); m.add(n)
        }
    }

    /** 폰 → 글래스. items: 폰의 절대 경로들, destDir: 글래스의 폴더(빈 문자열이면 루트). 복사한 파일 수를 돌려준다. */
    suspend fun toGlass(ctx: Context, items: List<String>, destDir: String, cb: (TransferProgress) -> Unit): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val ep = open(ctx)
            try {
                val dest = destDir.ifBlank {
                    GlassFs.list("").getOrThrow().path
                }
                val dirs = ArrayList<String>(); val files = ArrayList<Pair<File, String>>()
                for (p in items) {
                    val f = File(p)
                    val target = JSONObject(getText(ep.url("/uniq", "$dest/${f.name}"))).getString("p")
                    fun walk(l: File, r: String) {
                        if (l.isDirectory) { dirs += r; l.listFiles()?.sortedBy { it.name }?.forEach { walk(it, "$r/${it.name}") } }
                        else files += l to r
                    }
                    withContext(Dispatchers.IO) { walk(f, target) }
                }
                val m = Meter(files.sumOf { it.first.length() }, files.size, cb)
                withContext(Dispatchers.IO) {
                    for (d in dirs) http(ep.url("/ul", d, "&d=1"), "PUT", 0).run { try { outputStream.close(); ok() } finally { disconnect() } }
                    for ((local, remote) in files) {
                        m.file(local.name)
                        val c = http(ep.url("/ul", remote), "PUT", local.length())
                        try {
                            c.outputStream.use { o -> local.inputStream().use { copy(it, o, m) } }
                            c.ok()
                        } finally { c.disconnect() }
                    }
                }
                files.size
            } finally { close(ctx) }
        }
    }

    /** 글래스 → 폰. items: 글래스의 절대 경로들, destDir: 폰의 폴더. */
    suspend fun toPhone(ctx: Context, items: List<String>, destDir: String, cb: (TransferProgress) -> Unit): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val ep = open(ctx)
            try {
                class Job(val base: String, val files: List<Triple<String, Long, String>>, val dirs: List<String>)
                val jobs = ArrayList<Job>()
                for (p in items) {
                    val t = JSONObject(getText(ep.url("/tree", p)))
                    val base = t.getString("base")
                    val top = p.substringAfterLast('/')
                    val newTop = uniqueLocal(File(destDir), top, t.getJSONArray("dirs").length() > 0)
                    fun remap(rel: String) = newTop + rel.removePrefix(top)
                    val fa = t.getJSONArray("files"); val da = t.getJSONArray("dirs")
                    jobs += Job(
                        base,
                        (0 until fa.length()).map { fa.getJSONArray(it).let { a -> Triple(a.getString(0), a.getLong(1), remap(a.getString(0))) } },
                        (0 until da.length()).map { remap(da.getString(it)) },
                    )
                }
                val all = jobs.flatMap { it.files }
                val m = Meter(all.sumOf { it.second }, all.size, cb)
                withContext(Dispatchers.IO) {
                    for (j in jobs) {
                        j.dirs.forEach { File(destDir, it).mkdirs() }
                        for ((rel, _, out) in j.files) {
                            m.file(rel.substringAfterLast('/'))
                            val target = File(destDir, out).also { it.parentFile?.mkdirs() }
                            val part = File(target.path + ".part")
                            var done = false
                            val c = http(ep.url("/dl", "${j.base}/$rel"))
                            try {
                                c.ok()
                                part.outputStream().use { o -> c.inputStream.use { copy(it, o, m) } }
                                done = part.renameTo(target)
                            } finally { c.disconnect(); if (!done) part.delete() }
                        }
                    }
                }
                all.size
            } finally { close(ctx) }
        }
    }

    private fun uniqueLocal(dir: File, name: String, isDir: Boolean): String {
        if (!File(dir, name).exists()) return name
        val stem = if (isDir) name else name.substringBeforeLast('.', name)
        val ext = if (isDir) "" else name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
        var n = 1
        while (File(dir, "$stem ($n)$ext").exists()) n++
        return "$stem ($n)$ext"
    }
}
