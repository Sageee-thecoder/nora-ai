package com.nora.assistant.assistant

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

interface LiveListener {
    fun onSetupComplete()
    fun onAudio(samples: ShortArray)
    fun onUserTranscript(text: String)
    fun onModelTranscript(text: String)
    fun onInterrupted()
    fun onTurnComplete()
    fun onToolCall(calls: List<Triple<String, String, JSONObject>>)
    fun onError(message: String)
    fun onClosed()
}

class LiveClient(
    private val apiKey: String,
    private val modelId: String,
    private val systemInstruction: String,
    private val toolDeclarations: JSONArray,
    private val listener: LiveListener,
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()
    private var ws: WebSocket? = null
    @Volatile private var setupDone = false
    private val outbox = LinkedBlockingQueue<String>()
    @Volatile private var senderAlive = false

    private val CLOSE_SENTINEL = "__nora_close__"

    fun connect() {
        val url = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent" +
            "?key=${android.net.Uri.encode(apiKey)}"
        val request = Request.Builder().url(url).build()
        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                sendSetup(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handle(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                listener.onError(t.message ?: "connection failed")
                listener.onClosed()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                listener.onClosed()
            }
        })
    }

    private fun sendSetup(webSocket: WebSocket) {
        val setup = JSONObject().put(
            "setup",
            JSONObject()
                .put("model", "models/$modelId")
                .put(
                    "generationConfig",
                    JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                )
                .put("inputAudioTranscription", JSONObject())
                .put("outputAudioTranscription", JSONObject())
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))))
                .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", toolDeclarations)))
        )
        webSocket.send(setup.toString())
    }

    private fun handle(text: String) {
        try {
            val obj = JSONObject(text)
            if (obj.has("setupComplete")) {
                setupDone = true
                startSender()
                listener.onSetupComplete()
                return
            }
            if (obj.has("goAway")) {
                listener.onError("Session expiring soon (goAway)")
                return
            }
            if (obj.has("toolCall")) {
                val calls = ArrayList<Triple<String, String, JSONObject>>()
                val arr = obj.getJSONObject("toolCall").optJSONArray("functionCalls") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val fc = arr.getJSONObject(i)
                    calls.add(Triple(fc.optString("id"), fc.optString("name"), fc.optJSONObject("args") ?: JSONObject()))
                }
                if (calls.isNotEmpty()) listener.onToolCall(calls)
                return
            }
            val sc = obj.optJSONObject("serverContent") ?: return
            if (sc.has("interrupted")) {
                listener.onInterrupted()
            }
            sc.optJSONObject("inputTranscription")?.optString("text")?.let {
                if (it.isNotBlank()) listener.onUserTranscript(it)
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.let {
                if (it.isNotBlank()) listener.onModelTranscript(it)
            }
            val turn = sc.optJSONObject("modelTurn")
            val parts = turn?.optJSONArray("parts")
            parts?.let {
                for (i in 0 until it.length()) {
                    val part = it.getJSONObject(i)
                    val inline = part.optJSONObject("inlineData") ?: continue
                    val b64 = inline.optString("data")
                    if (b64.isNotEmpty()) {
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        val samples = ShortArray(bytes.size / 2)
                        for (j in samples.indices) {
                            samples[j] = ((bytes[2 * j].toInt() and 0xFF) or (bytes[2 * j + 1].toInt() shl 8)).toShort()
                        }
                        listener.onAudio(samples)
                    }
                }
            }
            if (sc.optBoolean("turnComplete")) {
                listener.onTurnComplete()
            }
        } catch (e: Exception) {
            listener.onError("message parse: ${e.message}")
        }
    }

    private fun startSender() {
        if (senderAlive) return
        senderAlive = true
        Thread({
            while (senderAlive) {
                val msg = outbox.poll(200, TimeUnit.MILLISECONDS) ?: continue
                if (msg == CLOSE_SENTINEL) break
                ws?.send(msg)
            }
            senderAlive = false
        }, "nora-ws-send").apply { priority = Thread.NORM_PRIORITY + 1 }.start()
    }

    private fun enqueue(msg: JSONObject) {
        outbox.put(msg.toString())
    }

    fun sendAudio(pcm: ByteArray) {
        if (!setupDone) return
        enqueue(
            JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject()
                        .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))
                        .put("mimeType", "audio/pcm;rate=16000")
                )
            )
        )
    }

    fun sendImage(jpeg: ByteArray) {
        if (!setupDone) return
        enqueue(
            JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "video",
                    JSONObject()
                        .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                        .put("mimeType", "image/jpeg")
                )
            )
        )
    }

    fun sendText(text: String) {
        if (!setupDone) return
        enqueue(JSONObject().put("realtimeInput", JSONObject().put("text", text)))
    }

    fun sendToolResponses(responses: JSONArray) {
        if (!setupDone) return
        enqueue(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)))
    }

    fun close() {
        setupDone = false
        outbox.clear()
        outbox.put(CLOSE_SENTINEL)
        try {
            ws?.close(1000, "done")
        } catch (_: Exception) {}
        ws = null
        client.dispatcher.executorService.shutdown()
    }
}
