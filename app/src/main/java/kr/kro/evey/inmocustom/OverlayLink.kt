package kr.kro.evey.inmocustom

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.util.UUID
import kotlin.concurrent.thread

/**
 * 글래스에 설치된 오버레이 앱(smart_glasses_overlay)이 여는 전용 RFCOMM 서버로 JSON 을 보낸다.
 * 공식 연결과 별개 UUID. 메시지마다 붙었다 끊는다(드물게 보내는 데이터용).
 * 프레임: 00 00 00 00 + u16 BE 길이 + UTF-8 JSON, 오버레이 앱은 {"type":"ack"} 로 응답.
 */
object OverlayLink {
    private const val TAG = "OverlayLink"
    private const val CONNECT_TIMEOUT_MS = 12_000L
    val UUID_LINK: UUID = UUID.fromString("5b0f1c2e-7a41-4d6e-9d3b-1e0c6a2f8b10")
    private val lock = Mutex()

    @SuppressLint("MissingPermission")
    internal fun connect(ctx: Context): BluetoothSocket? {
        val addr = Prefs.address(ctx) ?: return null
        val sock = try {
            val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            if (adapter == null || !adapter.isEnabled) return null
            adapter.getRemoteDevice(addr).createRfcommSocketToServiceRecord(UUID_LINK)
        } catch (e: Exception) { Log.w(TAG, "socket: $e"); return null }
        // connect() 는 블로킹이라, 시간이 지나면 소켓을 닫아 깨운다
        val watchdog = thread(isDaemon = true) {
            try { Thread.sleep(CONNECT_TIMEOUT_MS); runCatching { sock.close() } } catch (_: InterruptedException) {}
        }
        return try { sock.connect(); sock } catch (e: Exception) {
            Log.w(TAG, "connect failed: $e"); runCatching { sock.close() }; null
        } finally { watchdog.interrupt() }
    }

    internal fun write(sock: BluetoothSocket, json: String) {
        val body = json.toByteArray(Charsets.UTF_8)
        require(body.size <= Protocol.MAX_FRAME) { "too large" }
        sock.outputStream.write(byteArrayOf(0, 0, 0, 0, (body.size shr 8).toByte(), body.size.toByte()) + body)
        sock.outputStream.flush()
    }

    /** 한 번 붙어서 보내고 끊는다(드물게 보내는 데이터용). */
    suspend fun send(ctx: Context, json: String): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val sock = connect(ctx) ?: return@withContext false
            try {
                write(sock, json)
                // 쓰기까지 끝났으면 전달된 것으로 본다(ack 만 못 읽었다고 실패 처리하면 알림이 두 번 갈 수 있다)
                val acked = runCatching { ByteArray(6).also { DataInputStream(sock.inputStream).readFully(it) } }.isSuccess
                Log.i(TAG, "sent ${json.length}B, ack=${acked} (${System.currentTimeMillis() - t0}ms)")
                true
            } catch (e: Exception) {
                Log.w(TAG, "send failed: $e"); false
            } finally { runCatching { sock.close() } }
        }
    }

    // ---- 연결을 열어 둔 채 자주 보내는 용도(길안내). 글래스는 "navi" 메시지에 ack 를 보내지 않는다. ----
    private var keep: BluetoothSocket? = null

    suspend fun sendKeep(ctx: Context, json: String): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            repeat(2) {
                val sock = keep ?: connect(ctx)?.also { keep = it } ?: return@withContext false
                try { write(sock, json); return@withContext true }
                catch (e: Exception) { Log.w(TAG, "keep write failed: $e"); runCatching { sock.close() }; keep = null }
            }
            false
        }
    }

    suspend fun closeKeep() = lock.withLock { runCatching { keep?.close() }; keep = null }
}
