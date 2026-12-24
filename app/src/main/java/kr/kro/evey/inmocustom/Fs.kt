package kr.kro.evey.inmocustom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.os.Environment
import android.util.Base64
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class FsEntry(val name: String, val dir: Boolean, val size: Long, val mtime: Long)
data class FsListing(val path: String, val root: String, val entries: List<FsEntry>)

/** 화면에 그대로 보여 줄 수 있는 오류. */
class FsError(val m: Msg) : Exception()

interface FsSource {
    suspend fun list(path: String): Result<FsListing>
    suspend fun thumb(path: String, mtime: Long): Bitmap?
}

object Thumbs {
    private val IMAGE = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")
    private val VIDEO = setOf("mp4", "mkv", "webm", "3gp", "mov", "avi")
    fun has(name: String) = name.substringAfterLast('.', "").lowercase().let { it in IMAGE || it in VIDEO }

    /** 같은 파일의 썸네일은 한 번만 만든다/받는다. 키: 출처+경로+수정시각. */
    val cache = object : LruCache<String, Bitmap>(64) {}
    val none = HashSet<String>() // 썸네일이 없다고 확인된 키

    fun make(f: File, px: Int): Bitmap? = try {
        val ext = f.extension.lowercase()
        if (Build.VERSION.SDK_INT >= 29) {
            when (ext) {
                in IMAGE -> ThumbnailUtils.createImageThumbnail(f, Size(px, px), null)
                in VIDEO -> ThumbnailUtils.createVideoThumbnail(f, Size(px, px), null)
                else -> null
            }
        } else when (ext) {
            in IMAGE -> {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                var s = 1
                while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
            }
            in VIDEO -> MediaMetadataRetriever().run {
                try { setDataSource(f.path); getFrameAtTime(0) } finally { release() }
            }
            else -> null
        }
    } catch (_: Exception) { null }
}

object PhoneFs : FsSource {
    val root: String get() = Environment.getExternalStorageDirectory().path
    private val gate = Semaphore(3)

    override suspend fun list(path: String): Result<FsListing> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(path.ifBlank { root })
            val all = dir.listFiles() ?: throw FsError(msg(R.string.files_phone_denied))
            val sorted = all.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            FsListing(dir.path, root, sorted.map { FsEntry(it.name, it.isDirectory, it.length(), it.lastModified()) })
        }
    }

    override suspend fun thumb(path: String, mtime: Long): Bitmap? = gate.withPermit {
        withContext(Dispatchers.IO) { Thumbs.make(File(path), 144) }
    }
}

object GlassFs : FsSource {
    private val gate = Semaphore(2) // 블루투스 대역폭이 작으니 동시에 두 장까지만

    fun fail(r: JSONObject?): FsError? = when {
        r == null -> FsError(msg(R.string.files_glass_err))
        r.optString("err") == "perm" -> FsError(msg(R.string.files_glass_perm))
        r.has("err") -> FsError(msg(R.string.files_failed, r.optString("err")))
        else -> null
    }

    override suspend fun list(path: String): Result<FsListing> = runCatching {
        val ctx = Lang.app
        val out = ArrayList<FsEntry>()
        var off = 0
        var base = ""; var root = ""
        while (off >= 0) {
            val r = FsLink.call(ctx, JSONObject().put("type", "fs_list").put("path", path).put("off", off))
            fail(r)?.let { throw it }
            r!!
            base = r.optString("path"); root = r.optString("root")
            val a = r.getJSONArray("entries")
            for (i in 0 until a.length()) a.getJSONObject(i).let { out += FsEntry(it.getString("n"), it.getBoolean("d"), it.getLong("s"), it.getLong("m")) }
            off = r.optInt("next", -1)
        }
        FsListing(base, root, out)
    }

    override suspend fun thumb(path: String, mtime: Long): Bitmap? = gate.withPermit {
        val r = FsLink.call(Lang.app, JSONObject().put("type", "fs_thumb").put("path", path).put("px", 96)) ?: return@withPermit null
        val b = Base64.decode(r.optString("b64"), Base64.DEFAULT)
        if (b.isEmpty()) null else BitmapFactory.decodeByteArray(b, 0, b.size)
    }
}
