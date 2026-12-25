package kr.kro.evey.inmocustom

import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/**
 * INMO Air 폰↔글래스 프로토콜 (reversing_inmo/PROTOCOL.md 참고).
 * 전송: 클래식 BT RFCOMM(SPP). 프레임: 00 00 00 00 + uint16 BE 길이 + UTF-8 JSON(길이 = JSON 바이트 수).
 */
object Protocol {
    /** 공식 앱이 글래스에 접속할 때 쓰는 서비스 UUID (SDP 로 채널을 찾는다. 관측: scn=5). 표준 SPP(0x1101)가 아니다. */
    val SERVICE_UUID: UUID = UUID.fromString("fa87c0d0-afac-11de-8a39-0800200c9a66")
    private val MAGIC = byteArrayOf(0, 0, 0, 0)
    const val MAX_FRAME = 65535

    // 글래스가 올려 주는 원시값 → %
    const val GLASS_VOLUME_MAX = 15      // 관측: 원시 7 ↔ 앱 표시 46%
    const val GLASS_BRIGHTNESS_MAX = 255 // 관측: 원시 255 ↔ 100%

    fun screenshotRequest(): String = JSONObject().put("command", "screenshot").put("type", "lebo_cast_command").toString()

    fun encode(json: String): ByteArray {
        val body = json.toByteArray(Charsets.UTF_8)
        require(body.size <= MAX_FRAME) { "frame too large: ${body.size}" }
        val out = ByteArray(6 + body.size)
        out[4] = (body.size shr 8).toByte()
        out[5] = body.size.toByte()
        System.arraycopy(body, 0, out, 6, body.size)
        return out
    }

    @Throws(IOException::class)
    fun write(os: OutputStream, json: String) {
        os.write(encode(json))
        os.flush()
    }

    sealed interface Frame {
        data class Json(val text: String) : Frame
        data class File(val name: String, val data: ByteArray) : Frame
    }

    const val MAX_FILE = 20 * 1024 * 1024
    private const val TYPE_FILE = 3

    /**
     * 수신 프레임 하나를 읽는다.
     * 스트림이 어긋나면 매직을 찾아 재동기화한다.
     * JSON: 00 00 00 00 + u16 길이 + JSON / 파일: 00 00 00 03 + u16 이름길이 + 이름 + u64 크기 + 데이터
     */
    @Throws(IOException::class)
    fun read(input: DataInputStream): Frame {
        var zeros = 0
        while (true) { // 매직(0x00 x3 + 종류 바이트) 동기화
            val b = input.readUnsignedByte()
            if (b == 0) {
                zeros++
                if (zeros >= 4) return readJson(input)
            } else {
                if (zeros >= 3 && b == TYPE_FILE) return readFile(input)
                zeros = 0
            }
        }
    }

    private fun readJson(input: DataInputStream): Frame {
        val len = input.readUnsignedShort()
        val buf = ByteArray(len)
        input.readFully(buf)
        // 만약 끝에 NUL 이 붙어 오는 변형이 있어도 무시한다
        var end = buf.size
        while (end > 0 && buf[end - 1].toInt() == 0) end--
        return Frame.Json(String(buf, 0, end, Charsets.UTF_8))
    }

    private fun readFile(input: DataInputStream): Frame {
        val nameLen = input.readUnsignedShort()
        val nameBytes = ByteArray(nameLen)
        input.readFully(nameBytes)
        val size = input.readLong()
        require(size in 0..MAX_FILE) { "파일 크기 이상: $size" }
        val data = ByteArray(size.toInt())
        input.readFully(data)
        val name = String(nameBytes, Charsets.UTF_8).substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "file" }
        return Frame.File(name, data)
    }

    // ---- 메시지 빌더 ----
    fun volume(percent: Int) = JSONObject()
        .put("level", percent.coerceIn(0, 100)).put("type", "volume_info").toString()

    fun brightness(percent: Int) = JSONObject()
        .put("level", percent.coerceIn(0, 100)).put("type", "brightness_info").toString()

    // ---- 글래스 Wi-Fi (공식 앱 "Wi-Fi 설정" 과 같은 메시지) ----
    private fun wifi(contentType: String, content: String?, ssid: String?, pwd: String?) = JSONObject()
        .put("content", content ?: JSONObject.NULL).put("contentType", contentType).put("isApOpen", false)
        .put("pwd", pwd ?: JSONObject.NULL).put("ssid", ssid ?: JSONObject.NULL).put("type", "wifi_ssid").toString()

    /** 글래스의 현재 Wi-Fi 상태를 묻는다. */
    fun wifiQuery() = wifi("query_glass_wlan", null, null, null)
    /** 글래스에 저장된 네트워크면 그 네트워크로 접속하고, 없으면 sendWifiNotSaved 로 답한다(비밀번호 불필요). */
    fun wifiConnectSaved(ssid: String) = wifi("query_wifi_isSaved", "PSK", ssid, null)
    /** SSID 와 비밀번호로 접속시킨다(WPA/PSK). */
    fun wifiSet(ssid: String, pwd: String) = wifi("wlan_set", "PSK", ssid, pwd)

    private fun party(address: String?, name: String?): Any =
        if (address == null) JSONObject.NULL else JSONObject()
            .put("activeTime", JSONObject.NULL)
            .put("address", address)
            .put("model", JSONObject.NULL)
            .put("name", name ?: JSONObject.NULL)
            .put("platform", JSONObject.NULL)
            .put("sn", JSONObject.NULL)
            .put("version", JSONObject.NULL)

    /** 연결 직후 폰→글래스: state=binding, local=글래스 */
    fun bindStart(glassAddress: String, glassName: String) = JSONObject()
        .put("bondedTime", JSONObject.NULL)
        .put("local", party(glassAddress, glassName))
        .put("remote", JSONObject.NULL)
        .put("state", "binding")
        .put("type", "bind_device").toString()

    /** 글래스가 bonded 로 응답하면 같은 정보를 전체 필드로 되돌려 준다. */
    fun bindBonded(phoneAddr: String, phoneName: String?, glassAddr: String, glassName: String?) = JSONObject()
        .put("bondedTime", JSONObject.NULL)
        .put("local", party(phoneAddr, phoneName))
        .put("remote", party(glassAddr, glassName))
        .put("state", "bonded")
        .put("type", "bind_device").toString()

    fun notification(packageName: String, title: String, content: String, timeMs: Long) = JSONObject()
        .put("content", content)
        .put("icon", JSONObject.NULL)
        .put("labelName", JSONObject.NULL)
        .put("packageName", packageName)
        .put("time", timeMs.toString())
        .put("title", title)
        .put("type", "phonenotify_info").toString()

    /** 공식 앱이 내비 중 글래스로 보내는 안내 메시지(navi_info_im). 회전 아이콘은 글래스가 mTurnType 코드로 그린다. */
    fun navi(
        turnType: Int, nextRoad: String?, curRoad: String?, turnDist: Int, pathDist: Int, pathSec: Int,
        speed: Int = 0, state: String? = null, mapType: Int = 0,
    ) = JSONObject()
        .put("CurrentSpeed", speed)
        .put("mCurRoadRetainDistance", turnDist)
        .put("mCurrentRoadName", curRoad ?: JSONObject.NULL)
        .put("mNextRoadName", nextRoad ?: JSONObject.NULL)
        .put("mPathRetainDistance", pathDist)
        .put("mPathRetainTime", pathSec)
        .put("mTtsText", JSONObject.NULL)
        .put("mTurnIcon", JSONObject.NULL)
        .put("mTurnType", turnType)
        .put("mTurnTypeStr", JSONObject.NULL)
        .put("naviMapType", mapType)
        .put("naviState", state ?: JSONObject.NULL)
        .put("naviTravelType", 0)
        .put("type", "navi_info_im").toString()
}
