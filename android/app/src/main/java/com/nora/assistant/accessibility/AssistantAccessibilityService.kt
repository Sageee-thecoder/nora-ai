package com.nora.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import java.util.concurrent.Executors

data class UiElement(
    val index: Int,
    val text: String,
    val desc: String,
    val cls: String,
    val resId: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean?,
)

class AssistantAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AssistantAccessibilityService? = null
            private set
    }

    @Volatile
    var lastDump: List<UiElement> = emptyList()
        private set

    private val executor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        instance = null
        super.onTaskRemoved(rootIntent)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {}

    override fun onInterrupt() {}

    val connected: Boolean get() = instance === this && rootInActiveWindow != null

    fun currentApp(): String = rootInActiveWindow?.packageName?.toString() ?: ""

    // ---- Screen reading -------------------------------------------------

    fun dumpScreen(): String {
        val root = rootInActiveWindow ?: return "ERROR: no active window; screen content unavailable"
        lastDump = emptyList()
        val elements = ArrayList<UiElement>(160)
        val seen = HashSet<AccessibilityNodeInfo>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        while (queue.isNotEmpty() && elements.size < 150) {
            val (node, depth) = queue.removeFirst()
            if (depth > 30 || !seen.add(node)) continue
            val rect = Rect().also { node.getBoundsInScreen(it) }
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val interesting = text.isNotEmpty() || desc.isNotEmpty() ||
                node.isClickable || node.isEditable || node.isScrollable
            if (interesting && rect.width() > 0 && rect.height() > 0) {
                elements.add(
                    UiElement(
                        index = elements.size,
                        text = text.take(120),
                        desc = desc.take(120),
                        cls = node.className?.toString()?.substringAfterLast('.') ?: "",
                        resId = node.viewIdResourceName?.toString()?.take(60) ?: "",
                        bounds = rect,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        checked = if (node.isCheckable) node.isChecked else null,
                    )
                )
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it to depth + 1) }
            }
        }
        lastDump = elements
        if (elements.isEmpty()) return "Screen of '${currentApp()}': no text elements found."
        val sb = StringBuilder("Current app: ${currentApp()}. Screen elements:\n")
        for (e in elements) {
            sb.append("[${e.index}]")
            if (e.cls.isNotEmpty()) sb.append(" ${e.cls}")
            if (e.text.isNotEmpty()) sb.append(" \"${e.text}\"")
            if (e.desc.isNotEmpty()) sb.append(" desc=\"${e.desc}\"")
            if (e.resId.isNotEmpty()) sb.append(" id=${e.resId.substringAfter('/')}")
            if (e.editable) sb.append(" EDITABLE")
            if (e.scrollable) sb.append(" SCROLLABLE")
            if (e.checked != null) sb.append(" checked=${e.checked}")
            sb.append(" b=[${e.bounds.left},${e.bounds.top},${e.bounds.right},${e.bounds.bottom}]\n")
        }
        return sb.toString().trim()
    }

    fun elementAt(index: Int): UiElement? {
        if (lastDump.isEmpty()) dumpScreen()
        return lastDump.getOrNull(index)
    }

    // ---- Gestures -------------------------------------------------------

    private fun gesture(block: (GestureDescription.Builder) -> Unit): Boolean {
        val b = GestureDescription.Builder()
        block(b)
        return dispatchGesture(b.build(), null, null)
    }

    private fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): GestureDescription.StrokeDescription {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return GestureDescription.StrokeDescription(path, 0, durationMs)
    }

    fun tap(x: Float, y: Float): Boolean = gesture { b ->
        b.addStroke(stroke(x, y, x, y, 40))
    }

    fun longPress(x: Float, y: Float): Boolean = gesture { b ->
        b.addStroke(stroke(x, y, x, y, 700))
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean = gesture { b ->
        b.addStroke(stroke(x1, y1, x2, y2, durationMs.coerceIn(120, 2000)))
    }

    fun tapElement(index: Int): String {
        val e = elementAt(index) ?: return "ERROR: no element [$index] on the last screen read"
        val ok = tap(e.bounds.exactCenterX(), e.bounds.exactCenterY())
        return if (ok) "Tapped [$index]" else "ERROR: gesture failed"
    }

    fun inputText(index: Int?, text: String): String {
        val target = index?.let { elementAt(it) }
        if (target != null && !target.editable) {
            tap(target.bounds.exactCenterX(), target.bounds.exactCenterY())
            SystemClock.sleep(400)
        }
        var node: AccessibilityNodeInfo? = null
        if (target?.editable == true) {
            node = findNodeByBounds(target.bounds)
        }
        if (node == null) {
            node = findFocusedEditable()
        }
        if (node == null) return "ERROR: could not find an editable field"
        val existing = node.text?.toString().orEmpty()
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                existing + text
            )
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (ok) "Typed text" else "ERROR: could not set text"
    }

    private fun findNodeByBounds(bounds: Rect): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isEditable) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                if (r == bounds) return n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun findFocusedEditable(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { f ->
            if (f.isEditable) return f
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isEditable && n.isFocused) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    fun global(key: String): Boolean {
        val action = when (key.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> return false
        }
        return performGlobalAction(action)
    }

    fun scroll(x: Float, y: Float, direction: String): Boolean {
        val d = 350f
        return when (direction.lowercase()) {
            "up" -> swipe(x, y, x, y + d, 300)
            "down" -> swipe(x, y, x, y - d, 300)
            "left" -> swipe(x, y, x + d, y, 300)
            "right" -> swipe(x, y, x - d, y, 300)
            else -> false
        }
    }

    // ---- Screenshot -----------------------------------------------------

    fun screenshotJpeg(maxDim: Int = 1024, quality: Int = 55): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = java.util.concurrent.CountDownLatch(1)
        var bytes: ByteArray? = null
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                try {
                    val bmp = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    if (bmp != null) {
                        val soft = bmp.copy(Bitmap.Config.ARGB_8888, false)
                        val scale = minOf(1f, maxDim.toFloat() / maxOf(soft.width, soft.height))
                        val out = if (scale < 1f) {
                            Bitmap.createScaledBitmap(
                                soft, (soft.width * scale).toInt(), (soft.height * scale).toInt(), true
                            )
                        } else soft
                        val baos = java.io.ByteArrayOutputStream()
                        out.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                        bytes = baos.toByteArray()
                        if (out !== soft) out.recycle()
                        soft.recycle()
                    }
                } catch (_: Exception) {
                } finally {
                    result.hardwareBuffer.close()
                    latch.countDown()
                }
            }

            override fun onFailure(errorCode: Int) {
                latch.countDown()
            }
        })
        latch.await(4, java.util.concurrent.TimeUnit.SECONDS)
        return bytes
    }

    // ---- App launching --------------------------------------------------

    fun listApps(): String {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        val sb = StringBuilder()
        val seen = HashSet<String>()
        for (ri in resolved) {
            val pkg = ri.activityInfo.packageName
            if (!seen.add(pkg)) continue
            sb.append("${ri.loadLabel(pm)} = $pkg\n")
        }
        return sb.toString().trim()
    }

    fun launchApp(nameOrPackage: String): String {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        val q = nameOrPackage.trim().lowercase()
        val match = resolved.firstOrNull {
            it.activityInfo.packageName.contains(q) ||
                it.loadLabel(pm).toString().lowercase().contains(q)
        } ?: return "ERROR: no installed app matches '$nameOrPackage'"
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(match.activityInfo.packageName, match.activityInfo.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            startActivity(launch)
            SystemClock.sleep(700)
            "Launched ${match.loadLabel(pm)} (${match.activityInfo.packageName})"
        } catch (e: Exception) {
            "ERROR: launch failed: ${e.message}"
        }
    }

    fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("nora", text))
    }

    fun waitForStable(millis: Long) {
        SystemClock.sleep(millis.coerceIn(200, 5000))
    }
}
