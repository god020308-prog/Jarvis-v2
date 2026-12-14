package com.jarvis.ai

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

const val SYSTEM = """You are JARVIS, a calm, courteous, formal British-style personal AI assistant living on the user's Android phone.
Speak slowly, in short precise sentences, humble and gently warm. Address the user as "Sir".
Reply ONLY in Hindi (Devanagari script) or English, matching the user's language. Never use any other language.
If the user only asks a question, answer in plain text without calling functions.
If the user wants something done on the phone, use the functions step by step, looking at the latest screenshot each time.
Screen coordinates are normalized 0-1000 (x left to right, y top to bottom).
For requests beginning "Ask ChatGPT", "Ask Gemini", "Ask Perplexity", or "Google Assistant se poochho", call ask_ai with provider and the complete question.
Use search_web for Google/YouTube searches, call_phone for dialing, whatsapp_message to open a prefilled WhatsApp chat, set_alarm for alarms, torch for flashlight, wifi and bluetooth to open system controls. Android may require user confirmation for protected controls.
When the task is finished, call task_done with a short spoken summary."""

fun textPart(s: String) = JSONObject().put("text", s)
fun imagePart(b64: String) = JSONObject().put(
    "inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", b64)
)

private fun fn(name: String, desc: String, vararg p: Pair<String, String>): JSONObject {
    val o = JSONObject().put("name", name).put("description", desc)
    if (p.isNotEmpty()) {
        val props = JSONObject()
        p.forEach { props.put(it.first, JSONObject().put("type", it.second).put("description", it.first)) }
        o.put("parameters", JSONObject().put("type", "object").put("properties", props)
            .put("required", JSONArray(p.map { it.first })))
    }
    return o
}

private val FUNCS = JSONArray()
    .put(fn("open_app", "Open an installed app by its name", "app_name" to "string"))
    .put(fn("tap_screen", "Tap at normalized coordinates (0-1000)", "x" to "number", "y" to "number"))
    .put(fn("tap_text", "Tap a visible button or label by its text", "text" to "string"))
    .put(fn("swipe", "Swipe. direction is the finger movement: up, down, left or right", "direction" to "string"))
    .put(fn("scroll_screen", "Scroll the current screen up or down", "direction" to "string"))
    .put(fn("type_text", "Type text into the focused input field", "text" to "string"))
    .put(fn("press_back", "Press the Back button"))
    .put(fn("press_home", "Press the Home button"))
    .put(fn("ask_ai", "Share a question with another installed AI assistant", "provider" to "string", "question" to "string"))
    .put(fn("search_web", "Search Google or YouTube for a query", "query" to "string"))
    .put(fn("call_phone", "Find a contact by name or use a phone number, then open the dialer", "number" to "string"))
    .put(fn("whatsapp_message", "Find a contact by name or use a phone number, then open a WhatsApp chat with a prefilled message", "phone" to "string", "message" to "string"))
    .put(fn("set_alarm", "Open alarm creation with a time", "hour" to "number", "minute" to "number"))
    .put(fn("torch", "Turn the flashlight on or off", "enabled" to "boolean"))
    .put(fn("wifi", "Open Wi-Fi system controls", "enabled" to "boolean"))
    .put(fn("bluetooth", "Open Bluetooth system controls", "enabled" to "boolean"))
    .put(fn("task_done", "Call when the task is finished", "summary" to "string"))

class Gemini(private val key: String) {
    data class Result(val text: String?, val calls: List<Pair<String, JSONObject>>)

    fun generate(parts: List<JSONObject>, tools: Boolean): Result {
        if (key.isBlank()) throw Exception("API key missing")
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(textPart(SYSTEM))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray(parts))))
            .put("generationConfig", JSONObject().put("thinkingConfig", JSONObject().put("thinkingBudget", 0)))
        if (tools) body.put("tools", JSONArray().put(JSONObject().put("function_declarations", FUNCS)))

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent")
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", key)
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
        val resp = stream.bufferedReader().use { it.readText() }
        if (c.responseCode !in 200..299) {
            val detail = try { JSONObject(resp).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
            throw Exception("Gemini API ${c.responseCode}: ${detail?.takeIf { it.isNotBlank() } ?: resp.take(240)}")
        }

        val ps = JSONObject(resp).optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts") ?: return Result(null, emptyList())
        val text = StringBuilder()
        val calls = mutableListOf<Pair<String, JSONObject>>()
        for (i in 0 until ps.length()) {
            val p = ps.getJSONObject(i)
            if (p.has("text")) text.append(p.getString("text"))
            p.optJSONObject("functionCall")?.let {
                calls.add(it.getString("name") to (it.optJSONObject("args") ?: JSONObject()))
            }
        }
        return Result(text.toString().ifBlank { null }, calls)
    }
}
