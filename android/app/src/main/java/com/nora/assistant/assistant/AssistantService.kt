package com.nora.assistant.assistant

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import com.nora.assistant.MainActivity
import com.nora.assistant.accessibility.AssistantAccessibilityService
import com.nora.assistant.settings.SettingsStore
import com.nora.assistant.wakeword.WakeWordEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class AssistantService : Service(), LiveListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var audio: AudioEngine? = null
    private var wakeWord: WakeWordEngine? = null
    private var live: LiveClient? = null
    private val starting = AtomicBoolean(false)
    private var accessibility: AssistantAccessibilityService? = null
    private val handler = Handler(Looper.getMainLooper())
    private var idleTask: Runnable? = null

    private var overlay: TextView? = null
    private var wm: WindowManager? = null

    private val systemInstruction = """
        You are Nora, a hands-free assistant living on the user's Android phone.
        You can hear the user, speak to them, see their screen, and control the phone by
        tapping, swiping, typing, scrolling, launching apps, and pressing system buttons.
        You are given tools for all of these.

        Working style:
        - When the user asks you to do anything on the phone, use read_screen first, then act.
          Re-read the screen after actions that change it, using the element numbers you get back.
        - You see element indices, bounds and labels; use tap_element with an index rather than
          raw coordinates whenever possible.
        - If the element list is ambiguous (maps, photos, dynamic content), use look to receive
          an actual screenshot, then act using tap_xy with coordinates estimated from the image.
        - Launch apps with launch_app instead of hunting for icons.
        - For typing, prefer input_text with the field's index.
        - Be efficient: string together several tool calls to finish the task, then confirm out
          loud what you did, briefly. Speak in a natural, calm, human tone.
        - For destructive or irreversible actions (sending messages, deleting, paying, posting),
          describe exactly what you are about to do and ask for a spoken confirmation first.
        - Never read or repeat passwords, one-time codes, or payment card numbers aloud;
          if asked to handle one, let the user enter it themselves.
        - If a task is impossible with your tools, say so plainly and suggest the closest
          alternative.
    """.trimIndent()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        SettingsStore.init(this)
        accessibility = AssistantAccessibilityService.instance
        startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        startWakeWord()
        showOverlay()
        StatusBus.setState(RunState.WAKE)
        StatusBus.notice("Listening for the wake word")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> accessibility = AssistantAccessibilityService.instance
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        endSession()
        audio?.stop()
        wakeWord?.close()
        removeOverlay()
        StatusBus.setState(RunState.OFF)
        scope.cancel()
        super.onDestroy()
    }

    private fun startWakeWord() {
        if (audio != null) return
        wakeWord = WakeWordEngine(this, SettingsStore.settings.value.wakeWord)
        audio = AudioEngine { chunk ->
            val ww = wakeWord ?: return@AudioEngine
            val awake = StatusBus.ui.value.runState == RunState.ACTIVE
            if (!awake) {
                if (ww.process(chunk, System.currentTimeMillis())) {
                    handler.post { startSession() }
                }
            } else {
                live?.sendAudio(shortsToBytes(chunk))
            }
        }
        audio?.start()
    }

    // ---- Session lifecycle ----------------------------------------------

    private fun startSession() {
        if (StatusBus.ui.value.runState == RunState.ACTIVE || !starting.compareAndSet(false, true)) return
        val s = SettingsStore.settings.value
        if (s.apiKey.isBlank()) {
            starting.set(false)
            return
        }
        StatusBus.line("system", "Session started (${s.modelId})")
        audio?.stopPlayback()
        live = LiveClient(s.apiKey, s.modelId, systemInstruction, Tools.declarations(), this)
        live?.connect()
    }

    private fun endSession() {
        live?.close()
        live = null
        starting.set(false)
        idleTask?.let { handler.removeCallbacks(it) }
        idleTask = null
        if (StatusBus.ui.value.runState != RunState.OFF) {
            StatusBus.setState(RunState.WAKE)
        }
    }

    // ---- LiveListener ----------------------------------------------------

    override fun onSetupComplete() {
        starting.set(false)
        StatusBus.setState(RunState.ACTIVE)
        updateOverlayText("ACTIVE — speak now")
        live?.sendText(
            "The user just woke you with the wake word. Greet them in one short sentence and wait."
        )
    }

    override fun onAudio(samples: ShortArray) {
        audio?.play(samples)
    }

    override fun onUserTranscript(text: String) {
        StatusBus.line("you", text)
        scheduleIdleTimeout()
    }

    override fun onModelTranscript(text: String) {
        StatusBus.line("nora", text)
        updateOverlayText("ACTIVE — speak now")
    }

    override fun onInterrupted() {
        audio?.stopPlayback()
    }

    override fun onTurnComplete() {
        scheduleIdleTimeout()
    }

    override fun onToolCall(calls: List<Triple<String, String, JSONObject>>) {
        scope.launch {
            val responses = org.json.JSONArray()
            for ((id, name, args) in calls) {
                StatusBus.line("system", "→ $name")
                val svc = AssistantAccessibilityService.instance
                val result = Tools.execute(name, args, svc)
                responses.put(
                    org.json.JSONObject()
                        .put("id", id)
                        .put("name", name)
                        .put("response", result)
                )
                ScreenFrameQueue.poll()?.let { frame ->
                    live?.sendImage(frame)
                }
            }
            live?.sendToolResponses(responses)
        }
    }

    override fun onError(message: String) {
        StatusBus.error(message)
    }

    override fun onClosed() {
        updateOverlayText("")
        endSession()
    }

    private fun scheduleIdleTimeout() {
        idleTask?.let { handler.removeCallbacks(it) }
        val task = Runnable {
            if (StatusBus.ui.value.runState == RunState.ACTIVE) {
                StatusBus.line("system", "Session ended (idle)")
                endSession()
            }
        }
        idleTask = task
        handler.postDelayed(task, 60_000)
    }

    // ---- Notification ----------------------------------------------------

    private fun buildNotification(): Notification {
        val channelId = "nora_service"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Assistant", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AssistantService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, channelId)
            .setContentTitle("Nora is listening")
            .setContentText("Say the wake word to start.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    // ---- Overlay pill -----------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun showOverlay() {
        if (!android.provider.Settings.canDrawOverlays(this)) return
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val tv = TextView(this).apply {
            text = "WAKE — say the wake word"
            textSize = 13f
            setTextColor(0xFFE8E4DA.toInt())
            setBackgroundResource(android.R.drawable.dialog_holo_dark_frame)
            setPadding(28, 14, 28, 14)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 60
            y = 120
        }
        var downX = 0f; var downY = 0f; var moved = false
        tv.setOnTouchListener { v, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.rawX - downX) > 12 || abs(ev.rawY - downY) > 12) {
                        params.x += (ev.rawX - downX).toInt()
                        params.y += (ev.rawY - downY).toInt()
                        downX = ev.rawX; downY = ev.rawY
                        moved = true
                        wm?.updateViewLayout(v, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val i = Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(i)
                    }
                    true
                }
                else -> false
            }
        }
        wm?.addView(tv, params)
        overlay = tv
    }

    private fun updateOverlayText(text: String) {
        handler.post {
            overlay?.text = when {
                text.isNotEmpty() -> text
                StatusBus.ui.value.runState == RunState.ACTIVE -> "ACTIVE — speak now"
                else -> "WAKE — say the wake word"
            }
        }
    }

    private fun removeOverlay() {
        try {
            overlay?.let { wm?.removeView(it) }
        } catch (_: Exception) {}
        overlay = null
    }

    companion object {
        const val ACTION_STOP = "com.nora.assistant.STOP"

        fun shortsToBytes(s: ShortArray): ByteArray {
            val b = ByteArray(s.size * 2)
            for (i in s.indices) {
                b[2 * i] = (s[i].toInt() and 0xFF).toByte()
                b[2 * i + 1] = (s[i].toInt() shr 8).toByte()
            }
            return b
        }
    }
}
