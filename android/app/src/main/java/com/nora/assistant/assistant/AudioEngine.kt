package com.nora.assistant.assistant

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder

class AudioEngine(
    private val onChunk: (ShortArray) -> Unit,
) {
    @Volatile private var capturing = false
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null

    companion object {
        const val SAMPLE_RATE_IN = 16000
        const val SAMPLE_RATE_OUT = 24000
        const val CHUNK = 1280 // 80 ms
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (capturing) return
        capturing = true
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_IN, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE_IN,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, CHUNK * 4),
        )
        Thread({
            val buf = ShortArray(CHUNK)
            record?.startRecording()
            while (capturing) {
                val n = record?.read(buf, 0, CHUNK) ?: -1
                if (n > 0) {
                    val out = ShortArray(n)
                    System.arraycopy(buf, 0, out, 0, n)
                    onChunk(out)
                } else if (n < 0) break
            }
        }, "nora-mic").apply { priority = Thread.MAX_PRIORITY }.start()

        val outMin = AudioTrack.getMinBufferSize(
            SAMPLE_RATE_OUT, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        track = AudioTrack(
            AudioManager.STREAM_MUSIC,
            SAMPLE_RATE_OUT,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(outMin * 2, SAMPLE_RATE_OUT),
            AudioTrack.MODE_STREAM,
        )
        track?.play()
    }

    fun play(samples: ShortArray) {
        track?.write(samples, 0, samples.size)
    }

    fun stopPlayback() {
        track?.pause()
        track?.flush()
        track?.play()
    }

    fun stop() {
        capturing = false
        runCatching { record?.stop() }
        record?.release()
        record = null
        runCatching { track?.stop() }
        track?.release()
        track = null
    }
}
