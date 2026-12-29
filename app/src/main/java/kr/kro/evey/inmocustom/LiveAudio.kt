package kr.kro.evey.inmocustom

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 통역에 쓰는 폰 쪽 소리 도우미. */

/**
 * 한 출력(글래스 또는 폰 스피커)으로 가는 음성을 거르고, 언제까지 소리가 나는지 계산한다.
 * 통역 모델은 말이 없어도 무음을 보내므로 말 사이의 짧은 쉼만 남기고 버린다.
 * [accept] 는 한 연결의 수신 스레드에서만 부른다.
 */
class SpeechGate {
    private var silence = MAX_GAP
    @Volatile private var until = 0L

    /** 소리가 나는 중이거나 막 끝났는지. 마이크 되울림을 막는 데 쓴다. */
    val playing get() = SystemClock.elapsedRealtime() < until + ECHO_TAIL_MS

    /** 24kHz 16bit mono 조각. 내보낼 것이면 true. */
    fun accept(pcm: ByteArray): Boolean {
        val audible = isAudible(pcm)
        silence = if (audible) 0 else minOf(MAX_GAP, silence + pcm.size)
        if (!audible && silence >= MAX_GAP) return false
        until = maxOf(SystemClock.elapsedRealtime(), until) + pcm.size / 48 // 1ms 당 48바이트
        return true
    }

    /** 남은 음성을 버렸다. */
    fun flushed() {
        until = minOf(until, SystemClock.elapsedRealtime() + 500)
    }

    private fun isAudible(pcm: ByteArray): Boolean {
        var sum = 0.0
        for (i in 0 until pcm.size - 1 step 2) {
            val v = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xff)).toDouble()
            sum += v * v
        }
        return pcm.size >= 2 && sum / (pcm.size / 2) > 150.0 * 150.0
    }

    private companion object {
        const val MAX_GAP = 24_000 // 0.5초
        const val ECHO_TAIL_MS = 1_500L // 블루투스 지연까지 감안한다
    }
}

/** 24kHz PCM 을 폰 스피커로 낸다. */
class PhoneSpeaker(private val context: Context) {
    private val audio = LinkedBlockingDeque<ByteArray>()
    @Volatile private var running = true

    private val worker = thread(name = "LiveSpeaker", isDaemon = true) {
        val track = AudioTrack.Builder()
            // 폰 스피커는 통화 용도라야 들렸다(M88s 앱에서 귀로 확인).
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(24000)
            .build()
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?.let { track.setPreferredDevice(it) }
        // 버퍼가 다 차기 전에도 재생이 시작되게 한다. 짧은 말이 남지 않는다.
        if (android.os.Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(480)
        track.play()
        while (running) {
            val pcm = audio.poll(100, TimeUnit.MILLISECONDS) ?: continue
            var offset = 0
            while (offset < pcm.size && running) {
                val n = track.write(pcm, offset, minOf(4800, pcm.size - offset))
                if (n <= 0) break
                offset += n
            }
        }
        track.release()
    }

    fun play(pcm: ByteArray) = audio.put(pcm)
    fun flush() = audio.clear()
    fun release() { running = false }
}

/** 폰 내장 마이크를 16kHz PCM 100ms 조각으로 읽는다. 권한은 만들기 전에 확인한다. */
@SuppressLint("MissingPermission")
class PhoneMic(context: Context, private val onPcm: (ByteArray) -> Unit) {
    private val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32000)
    @Volatile private var running = true

    init {
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?.let { record.setPreferredDevice(it) }
        record.startRecording()
        thread(name = "LivePhoneMic", isDaemon = true) {
            val chunk = ByteArray(3200)
            var filled = 0
            while (running) {
                val n = record.read(chunk, filled, chunk.size - filled)
                if (n <= 0) break
                filled += n
                if (filled == chunk.size) { onPcm(chunk.copyOf()); filled = 0 }
            }
            record.release()
        }
    }

    fun release() { running = false }
}
