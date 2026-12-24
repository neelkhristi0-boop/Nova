package com.laughterlabs.nova

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Saved settings. */
object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("nova", Context.MODE_PRIVATE)
    fun aiKey(ctx: Context) = p(ctx).getString("ai_key", "") ?: ""
    fun setAiKey(ctx: Context, key: String) = p(ctx).edit().putString("ai_key", key).apply()
    fun voiceEngine(ctx: Context) = p(ctx).getString("voice_engine", "") ?: ""
    fun setVoiceEngine(ctx: Context, name: String) = p(ctx).edit().putString("voice_engine", name).apply()
    fun wakeEnabled(ctx: Context) = p(ctx).getBoolean("wake", false)
    fun setWakeEnabled(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("wake", on).apply()
}

/** One call to Google's free Gemini API. Fastest model first; if one is busy, used up or retired, the next is tried. */
object Gemini {
    private val models = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3.8-flash", "gemini-3.6-flash")
    @Volatile private var good = 0

    fun ask(ctx: Context, system: String, prompt: String, json: Boolean = false): String {
        val key = Prefs.aiKey(ctx)
        if (key.isBlank()) throw NovaException("I need the free AI key for that. Tap AI brain and paste it.")
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", part(system)))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", part(prompt))))
        var last = 0
        for (k in models.indices) {
            val n = (good + k) % models.size
            // The bigger models think for long by default; the lite ones already use the minimum.
            val config = JSONObject()
            if (json) config.put("responseMimeType", "application/json")
            if ("lite" !in models[n]) config.put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
            val bytes = body.put("generationConfig", config).toString().toByteArray()
            val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models/${models[n]}:generateContent")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", key)
            }
            try {
                conn.outputStream.use { it.write(bytes) }
                last = conn.responseCode
                if (last in 200..299) {
                    val text = answerIn(conn.inputStream.bufferedReader().use { it.readText() })
                    if (text.isNotBlank()) { good = n; return text }
                    continue
                }
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                if ("API_KEY_INVALID" in err || last == 401) throw NovaException("The AI key isn't valid. Tap AI brain and paste it again.")
            } catch (e: java.io.IOException) {
                throw NovaException("I can't reach the internet right now.")
            }
            // Not disconnecting on purpose: the open connection is reused, which makes every next step faster.
        }
        throw NovaException(if (last == 429) "The free AI limit is used up for now. Try again in a minute." else "The AI didn't answer (error $last).")
    }

    private fun part(t: String) = JSONArray().put(JSONObject().put("text", t))

    private fun answerIn(reply: String): String {
        val parts = JSONObject(reply).optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return (0 until parts.length()).map { parts.getJSONObject(it) }
            .filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }.trim()
    }
}

/** Answers questions when phone control is off (then the Agent can't work). No key = Google search. */
class Brain(private val ctx: Context) {
    private val persona = """You are Boba, a fast personal voice assistant on the user's Android phone.
Answer in 1-3 short spoken sentences unless asked for detail. No markdown, no emojis. Use the user's language.
You cannot act on the phone right now. If asked to do something on it, say: turn on phone control in Boba first."""

    fun ask(question: String, reply: (String) -> Unit) {
        if (Prefs.aiKey(ctx).isBlank()) {
            reply(Actions.webSearch(ctx, question) + " Add the free AI key with the AI brain button and I can do this myself.")
            return
        }
        Thread {
            reply(try { Gemini.ask(ctx, persona, question) } catch (e: NovaException) { e.message!! }
                catch (e: Exception) { "My AI brain didn't respond: ${e.message}" })
        }.start()
    }
}
