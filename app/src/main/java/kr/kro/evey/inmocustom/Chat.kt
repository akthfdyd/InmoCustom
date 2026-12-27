package kr.kro.evey.inmocustom

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** AI 와 주고받은 대화. 앱 전용 저장소에만 남긴다. 메인 스레드에서만 바꾼다. */
object Chat {
    data class Message(
        val id: Long,
        val time: Long,
        /** 착용자 쪽(보낸 것)이면 true, AI 쪽이면 false. */
        val mine: Boolean,
        val text: String,
        /** 함께 보낸 사진의 파일 이름. */
        val image: String? = null,
        /** 속한 대화방. AI 기능을 한 번 켜서 끌 때까지가 한 방이다. */
        val room: Long = 0,
    )

    private const val LIMIT = 1000
    private const val PAUSE_MS = 6_000L
    private const val BUBBLE_LENGTH = 600

    var messages by mutableStateOf(listOf<Message>())
        private set

    private var folder: File? = null
    private var lastId = 0L

    /** 지금 켜진 AI 기능의 대화방. */
    var room = 0L
        private set

    /** 자막을 이어 붙이는 중인 말풍선. (연결, 내 말 여부) → (id, 마지막 조각 시각) */
    private val open = mutableMapOf<Pair<String, Boolean>, Pair<Long, Long>>()

    /** 저장된 대화를 읽고, 그 뒤의 변경을 같은 곳에 남긴다. 여러 번 불러도 된다. */
    fun load(context: Context) {
        if (folder != null) return
        val directory = File(context.filesDir, "chat").apply { mkdirs() }
        folder = directory
        val saved = runCatching { decode(File(directory, "chat.json").readText()) }.getOrDefault(emptyList())
        messages = saved + messages
        lastId = maxOf(lastId, saved.maxOfOrNull { it.id } ?: 0L)
    }

    fun image(name: String): File? = folder?.let { File(it, name) }

    /** 새 대화방을 연다. 말이 하나도 없으면 목록에 나타나지 않는다. */
    fun newRoom(now: Long = System.currentTimeMillis()) {
        room = maxOf(now, room + 1)
        open.clear()
    }

    /** 대화방 목록. 방마다 시간순 말풍선을 담고, 최근에 말이 오간 방이 앞이다. */
    fun rooms(list: List<Message>): List<List<Message>> =
        list.groupBy { it.room }.values.sortedByDescending { it.last().time }

    fun delete(target: Long) {
        messages.filter { it.room == target }.forEach(::deleteImage)
        messages = messages.filter { it.room != target }
        save()
    }

    fun add(
        mine: Boolean, text: String, photo: ByteArray? = null,
        now: Long = System.currentTimeMillis(), room: Long = this.room,
    ): Long {
        val id = maxOf(now, lastId + 1)
        lastId = id
        val name = photo?.let { bytes -> folder?.let { "$id.jpg".also { name -> File(it, name).writeBytes(bytes) } } }
        val all = messages + Message(id, now, mine, text, name, room)
        all.dropLast(LIMIT).forEach(::deleteImage)
        messages = all.takeLast(LIMIT)
        save()
        return id
    }

    fun update(id: Long, text: String) {
        messages = messages.map { if (it.id == id) it.copy(text = text) else it }
        save()
    }

    /** 실시간 자막 조각. 같은 사람이 이어서 말하는 동안에는 한 말풍선에 붙인다. */
    fun stream(channel: String, mine: Boolean, piece: String, now: Long = System.currentTimeMillis()) {
        val key = channel to mine
        val current = open[key]?.takeIf { now - it.second < PAUSE_MS }
            ?.let { (id, _) -> messages.lastOrNull { it.id == id } }
            ?.takeIf { it.text.length < BUBBLE_LENGTH }
        val id = if (current == null) add(mine, piece.trimStart(), now = now)
        else current.id.also { update(it, current.text + piece) }
        open[key] = id to now
    }

    /** 한 차례가 끝났다. 다음 조각부터는 새 말풍선이다. */
    fun endTurn(channel: String) {
        open.remove(channel to true)
        open.remove(channel to false)
    }

    /** AI 의 말이 끊겼다. 끼어든 사용자의 말풍선은 그대로 이어 간다. */
    fun interrupted(channel: String) {
        open.remove(channel to false)
    }

    fun clear() {
        messages.forEach(::deleteImage)
        messages = emptyList()
        open.clear()
        save()
    }

    private fun deleteImage(message: Message) {
        message.image?.let { image(it)?.delete() }
    }

    private fun save() {
        val directory = folder ?: return
        val temporary = File(directory, "chat.json.tmp")
        temporary.writeText(encode(messages))
        temporary.renameTo(File(directory, "chat.json"))
    }

    fun encode(list: List<Message>): String = JSONArray().apply {
        list.forEach {
            put(JSONObject().put("id", it.id).put("time", it.time).put("mine", it.mine)
                .put("text", it.text).putOpt("image", it.image).put("room", it.room))
        }
    }.toString()

    fun decode(text: String): List<Message> {
        val array = JSONArray(text)
        return (0 until array.length()).map { index ->
            val o = array.getJSONObject(index)
            Message(o.getLong("id"), o.getLong("time"), o.getBoolean("mine"), o.getString("text"),
                o.optString("image").ifEmpty { null }, o.optLong("room"))
        }
    }
}
