package com.nora.assistant.assistant

import com.nora.assistant.accessibility.AssistantAccessibilityService
import org.json.JSONArray
import org.json.JSONObject

object Tools {

    fun declarations(): JSONArray {
        fun decl(name: String, desc: String, params: JSONObject? = null): JSONObject {
            val o = JSONObject().put("name", name).put("description", desc)
            if (params != null && params.length() > 0) o.put("parameters", params)
            return o
        }
        fun props(vararg pairs: Pair<String, Pair<String, String>>): JSONObject {
            val properties = JSONObject()
            val required = JSONArray()
            for ((pname, pval) in pairs) {
                properties.put(pname, JSONObject().put("type", pval.first).put("description", pval.second))
                required.put(pname)
            }
            return JSONObject().put("type", "OBJECT").put("properties", properties).put("required", required)
        }
        return JSONArray().put(
            decl("read_screen", "Read the current screen: app name and a numbered list of visible elements. Call this first whenever you need to see what is on screen.")
        ).put(
            decl("tap_element", "Tap a numbered element from the last read_screen result.", props("index" to ("INTEGER" to "element index, e.g. 7")))
        ).put(
            decl("tap_xy", "Tap raw screen coordinates.", props("x" to ("NUMBER" to "x pixels"), "y" to ("NUMBER" to "y pixels")))
        ).put(
            decl("long_press", "Long press raw coordinates.", props("x" to ("NUMBER" to "x pixels"), "y" to ("NUMBER" to "y pixels")))
        ).put(
            decl("swipe", "Drag from one point to another.", props(
                "x1" to ("NUMBER" to "start x"),
                "y1" to ("NUMBER" to "start y"),
                "x2" to ("NUMBER" to "end x"),
                "y2" to ("NUMBER" to "end y"),
                "duration_ms" to ("INTEGER" to "gesture duration, 120-2000"),
            ))
        ).put(
            decl("input_text", "Type text into an editable field (appends to its current text).", props(
                "text" to ("STRING" to "text to type"),
                "index" to ("INTEGER" to "optional element index of the field from read_screen"),
            ))
        ).put(
            decl("press", "Press a system button: back, home, recents, notifications, quick_settings.", props("key" to ("STRING" to "back|home|recents|notifications|quick_settings")))
        ).put(
            decl("scroll", "Scroll the screen in a direction.", props("direction" to ("STRING" to "up|down|left|right")))
        ).put(
            decl("launch_app", "Open an installed app by name or package.", props("app" to ("STRING" to "app name, e.g. Messages or com.example.app")))
        ).put(
            decl("list_apps", "List installed launchable apps with their package names.")
        ).put(
            decl("look", "Take a screenshot and send it to your vision so you can see the screen as pixels. Use when the element list is not enough (maps, photos, diagrams).")
        ).put(
            decl("wait", "Wait for the screen to settle (e.g. while something loads), then read the screen.", props("ms" to ("INTEGER" to "milliseconds, 200-5000")))
        ).put(
            decl("get_state", "Get the current app package and whether accessibility control is connected.")
        )
    }

    /** Execute one function call; returns the JSON object for `response`. */
    fun execute(name: String, args: JSONObject, svc: AssistantAccessibilityService?): JSONObject {
        if (svc == null || !svc.connected) {
            return JSONObject().put("error", "accessibility service not connected; ask the user to enable Nora in accessibility settings")
        }
        return try {
            when (name) {
                "read_screen" -> JSONObject().put("screen", svc.dumpScreen())
                "tap_element" -> {
                    val r = svc.tapElement(args.optInt("index", -1))
                    svc.waitForStable(500)
                    JSONObject().put("result", r).put("screen", svc.dumpScreen())
                }
                "tap_xy" -> {
                    val ok = svc.tap(args.optDouble("x", 0.0).toFloat(), args.optDouble("y", 0.0).toFloat())
                    svc.waitForStable(500)
                    JSONObject().put("result", if (ok) "tapped" else "gesture failed").put("screen", svc.dumpScreen())
                }
                "long_press" -> {
                    val ok = svc.longPress(args.optDouble("x", 0.0).toFloat(), args.optDouble("y", 0.0).toFloat())
                    svc.waitForStable(500)
                    JSONObject().put("result", if (ok) "long pressed" else "gesture failed")
                }
                "swipe" -> {
                    val ok = svc.swipe(
                        args.optDouble("x1", 0.0).toFloat(), args.optDouble("y1", 0.0).toFloat(),
                        args.optDouble("x2", 0.0).toFloat(), args.optDouble("y2", 0.0).toFloat(),
                        args.optLong("duration_ms", 300)
                    )
                    svc.waitForStable(600)
                    JSONObject().put("result", if (ok) "swiped" else "gesture failed").put("screen", svc.dumpScreen())
                }
                "input_text" -> {
                    val idx = if (args.has("index") && !args.isNull("index")) args.optInt("index") else null
                    val r = svc.inputText(idx, args.optString("text", ""))
                    svc.waitForStable(300)
                    JSONObject().put("result", r)
                }
                "press" -> {
                    val ok = svc.global(args.optString("key", ""))
                    svc.waitForStable(600)
                    JSONObject().put("result", if (ok) "pressed" else "unknown key").put("screen", svc.dumpScreen())
                }
                "scroll" -> {
                    val ok = svc.scroll(540f, 1200f, args.optString("direction", "down"))
                    svc.waitForStable(600)
                    JSONObject().put("result", if (ok) "scrolled" else "bad direction").put("screen", svc.dumpScreen())
                }
                "launch_app" -> {
                    val r = svc.launchApp(args.optString("app", ""))
                    svc.waitForStable(600)
                    JSONObject().put("result", r)
                }
                "list_apps" -> JSONObject().put("apps", svc.listApps())
                "look" -> {
                    val jpeg = svc.screenshotJpeg()
                    if (jpeg == null) {
                        JSONObject().put("error", "screenshot unavailable")
                    } else {
                        ScreenFrameQueue.offer(jpeg)
                        JSONObject().put("result", "screenshot captured and delivered to your vision; look at the latest image")
                    }
                }
                "wait" -> {
                    svc.waitForStable(args.optLong("ms", 1000))
                    JSONObject().put("screen", svc.dumpScreen())
                }
                "get_state" -> JSONObject()
                    .put("app", svc.currentApp())
                    .put("accessibility_connected", svc.connected)
                else -> JSONObject().put("error", "unknown tool $name")
            }
        } catch (e: Exception) {
            JSONObject().put("error", "${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

object ScreenFrameQueue {
    @Volatile private var pending: ByteArray? = null

    fun offer(jpeg: ByteArray) {
        pending = jpeg
    }

    fun poll(): ByteArray? {
        val p = pending
        pending = null
        return p
    }
}
