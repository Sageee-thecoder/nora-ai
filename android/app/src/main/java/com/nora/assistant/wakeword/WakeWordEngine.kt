package com.nora.assistant.wakeword

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.nora.assistant.assistant.StatusBus
import java.nio.FloatBuffer
import kotlin.concurrent.withLock
import java.util.concurrent.locks.ReentrantLock

/**
 * Streaming openWakeWord pipeline on ONNX Runtime, mirroring openwakeword's
 * AudioFeatures streaming: 1280-sample (80 ms @ 16 kHz) chunks -> melspectrogram
 * model (with 480 samples of context) -> frames x 32 mel bins -> 76x32 window ->
 * speech embedding (96-d) -> 16-frame window -> wake word model score.
 */
class WakeWordEngine(context: Context, wakeWord: String) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val melSession: OrtSession
    private val embSession: OrtSession
    private val wwSession: OrtSession

    private val lock = ReentrantLock()

    private val melBuf = FloatArray(76 * 32) // init ones
    private val featBuf = FloatArray(16 * 96) // zero-padded history
    private var rawTail = FloatArray(480)
    private var cooldownUntil = 0L
    private var lastScore = 0f

    init {
        melBuf.fill(1f)
        val mel = context.assets.open("wakeword/melspectrogram.onnx").readBytes()
        val emb = context.assets.open("wakeword/embedding_model.onnx").readBytes()
        val ww = context.assets.open("wakeword/$wakeWord.onnx").readBytes()
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        melSession = env.createSession(mel, opts)
        embSession = env.createSession(emb, OrtSession.SessionOptions())
        wwSession = env.createSession(ww, OrtSession.SessionOptions())
    }

    val threshold: Float = 0.45f

    /**
     * Feed one chunk of 16 kHz mono PCM16 audio (typically 1280 samples).
     * Returns true when the wake word fires.
     */
    fun process(chunk: ShortArray, nowMs: Long): Boolean {
        val fired = lock.withLock {
            val x = FloatArray(chunk.size) { chunk[it].toFloat() }
            val combined = rawTail + x
            if (combined.size < 1280) {
                rawTail = combined
                return false
            }
            val input = combined.copyOfRange(maxOf(0, combined.size - 1280 - 480), combined.size)
            rawTail = combined.copyOfRange(maxOf(0, combined.size - 480), combined.size)

            // melspectrogram -> frames x 32 bins (frame count depends on input length)
            val melOut = run(melSession, "input", input, longArrayOf(1, input.size.toLong()))
            val frames = melOut.size / 32
            require(frames in 1..8) { "unexpected mel frame count $frames" }
            System.arraycopy(melBuf, frames * 32, melBuf, 0, (76 - frames) * 32)
            var m = 0
            while (m < frames * 32) {
                melBuf[(76 - frames) * 32 + m] = melOut[m] / 10f + 2f
                m++
            }

            // embedding over last 76x32 window
            val embIn = FloatArray(76 * 32)
            System.arraycopy(melBuf, 0, embIn, 0, 76 * 32)
            val embOut = run(embSession, "input_1", embIn, longArrayOf(1, 76, 32, 1))
            System.arraycopy(featBuf, 96, featBuf, 0, 15 * 96)
            System.arraycopy(embOut, 0, featBuf, 15 * 96, 96)

            if (nowMs < cooldownUntil) return false

            val sc = run(wwSession, "x.1", featBuf, longArrayOf(1, 16, 96))
            lastScore = sc[0]
            StatusBus.setScore(lastScore)
            if (lastScore >= threshold) {
                cooldownUntil = nowMs + 2500
                true
            } else false
        }
        return fired
    }

    fun score(): Float = lastScore

    fun close() {
        runCatching { melSession.close() }
        runCatching { embSession.close() }
        runCatching { wwSession.close() }
    }

    private fun run(session: OrtSession, inputName: String, data: FloatArray, shape: LongArray): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { t ->
            session.run(mapOf(inputName to t)).use { out ->
                @Suppress("UNCHECKED_CAST")
                val raw = (out[0].value as Array<*>)
                return flatten(raw)
            }
        }
    }

    private fun flatten(o: Any): FloatArray = when (o) {
        is FloatArray -> o
        is Array<*> -> {
            val acc = ArrayList<Float>()
            fun walk(a: Any?) {
                when (a) {
                    is FloatArray -> acc.addAll(a.toList())
                    is Array<*> -> a.forEach { walk(it) }
                }
            }
            walk(o)
            acc.toFloatArray()
        }
        else -> FloatArray(0)
    }
}
