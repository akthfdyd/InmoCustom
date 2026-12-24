package kr.kro.evey.inmocustom

import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.DataInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 파일 관리용 요청/응답 채널. 글래스 오버레이 앱과 RFCOMM 연결을 열어 둔 채
 * fs_* 요청을 보내고 id 가 같은 fs_r 응답을 기다린다. 파일 관리 화면이 열려 있는 동안만 연결을 유지한다.
 */
object FsLink {
    private const val TAG = "FsLink"
    private var sock: BluetoothSocket? = null
    private val connLock = Mutex()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject?>>()
    private val nextId = AtomicInteger(1)

    private suspend fun ensure(ctx: Context): BluetoothSocket? = connLock.withLock {
        sock?.takeIf { it.isConnected }?.let { return@withLock it }
        val s = withContext(Dispatchers.IO) { OverlayLink.connect(ctx) } ?: return@withLock null
        sock = s
        thread(isDaemon = true, name = "FsLink-rx") { readLoop(s) }
        s
    }

    private fun readLoop(s: BluetoothSocket) {
        try {
            val input = DataInputStream(s.inputStream)
            while (true) {
                val hdr = ByteArray(6).also { input.readFully(it) }
                val len = ((hdr[4].toInt() and 0xff) shl 8) or (hdr[5].toInt() and 0xff)
                val body = ByteArray(len).also { input.readFully(it) }
                val o = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrNull() ?: continue
                if (o.optString("type") == "fs_r") pending.remove(o.optInt("id"))?.complete(o)
            }
        } catch (e: Exception) {
            Log.i(TAG, "closed: $e")
        } finally {
            runCatching { s.close() }
            if (sock === s) sock = null
            pending.values.forEach { it.complete(null) }
            pending.clear()
        }
    }

    /** 응답이 안 오거나 연결이 안 되면 null. 연결이 끊겨 있었으면 한 번 다시 붙어 본다. */
    suspend fun call(ctx: Context, req: JSONObject, timeoutMs: Long = 15_000): JSONObject? {
        repeat(2) {
            val s = ensure(ctx) ?: return null
            val id = nextId.getAndIncrement()
            val d = CompletableDeferred<JSONObject?>()
            pending[id] = d
            try {
                withContext(Dispatchers.IO) { synchronized(s) { OverlayLink.write(s, req.put("id", id).toString()) } }
                val r = withTimeoutOrNull(timeoutMs) { d.await() }
                if (r != null) return r
                if (sock === s && s.isConnected) { runCatching { s.close() }; return null } // 응답이 없으면 연결을 버린다
            } catch (e: Exception) {
                Log.w(TAG, "call failed: $e"); runCatching { s.close() }
            } finally { pending.remove(id) }
        }
        return null
    }

    fun close() {
        runCatching { sock?.close() }
        sock = null
    }
}
