package com.example.geminichat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

object Gemini {
    private val FALLBACKS = listOf("gemini-2.5-flash-lite", "gemini-2.5-flash", "gemini-3.1-flash-lite")

    @Volatile private var activeConn: HttpURLConnection? = null
    private val goodFor = ConcurrentHashMap<String, Pair<String, Long>>()

    // Мгновенно обрывает текущий сетевой запрос (вызывается при СТОП)
    fun abort() {
        try {
            activeConn?.disconnect()
        } catch (_: Exception) {
        }
    }

    fun generate(
        ctx: Context,
        contents: JSONArray,
        system: String,
        json: Boolean = false,
        fast: Boolean = false,
        model: String? = null,
        cancelled: () -> Boolean = { false }
    ): String {
        val prefs = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val key = prefs.getString("key", "") ?: ""
        val main = model ?: (prefs.getString("model", MainActivity.DEFAULT_MODEL) ?: MainActivity.DEFAULT_MODEL)

        var models = (listOf(main) + FALLBACKS).distinct()
        val g = goodFor[main]
        if (g != null && System.currentTimeMillis() - g.second < 180_000 && g.first in models) {
            models = listOf(g.first) + models.filter { it != g.first }
        }

        var lastError = "нет ответа"
        for (m in models) {
            var thinking = true
            var attempt = 0
            while (attempt < 2) {
                attempt++
                if (cancelled()) throw CancellationException()
                val body = buildBody(contents, system, json, fast && thinking, m)
                val r = try {
                    post(key, m, body.toString(), if (fast) 30000 else 90000)
                } catch (e: IOException) {
                    null
                }
                if (r == null) {
                    if (cancelled()) throw CancellationException()
                    lastError = "нет сети или таймаут ($m)"
                    Thread.sleep(500)
                    continue
                }
                val code = r.first
                val resp = r.second
                if (code in 200..299) {
                    goodFor[main] = Pair(m, System.currentTimeMillis())
                    return extractText(resp)
                }
                lastError = "HTTP $code ($m): ${errorMessage(resp)}"
                if (code == 400 && fast && thinking) {
                    // модель не приняла настройки "без размышлений" — пробуем без них
                    thinking = false
                    attempt--
                    continue
                }
                if (code == 400 || code == 401 || code == 403) throw Exception(lastError)
                if (code == 404) break
                if (attempt < 2) {
                    Thread.sleep(700)
                    continue
                }
            }
        }
        throw Exception(lastError)
    }

    private fun buildBody(
        contents: JSONArray,
        system: String,
        json: Boolean,
        noThinking: Boolean,
        model: String
    ): JSONObject {
        val b = JSONObject()
            .put("systemInstruction", JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
        val gc = JSONObject()
        if (json) gc.put("responseMimeType", "application/json")
        if (noThinking) {
            gc.put("maxOutputTokens", 512)
            val tc = JSONObject()
            if (model.contains("gemini-3")) tc.put("thinkingLevel", "minimal")
            else tc.put("thinkingBudget", 0)
            gc.put("thinkingConfig", tc)
        }
        if (gc.length() > 0) b.put("generationConfig", gc)
        return b
    }

    private fun post(key: String, model: String, body: String, readTimeout: Int): Pair<Int, String> {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        activeConn = conn
        try {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", key)
            conn.connectTimeout = 10000
            conn.readTimeout = readTimeout
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return Pair(code, resp)
        } finally {
            if (activeConn === conn) activeConn = null
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun errorMessage(resp: String): String = try {
        JSONObject(resp).getJSONObject("error").getString("message")
    } catch (e: Exception) {
        resp.take(200)
    }

    private fun extractText(resp: String): String {
        val cands = JSONObject(resp).optJSONArray("candidates")
        if (cands == null || cands.length() == 0) return "(пустой ответ — возможно, заблокирован фильтром)"
        val parts = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
            ?: return "(пустой ответ)"
        val sb = StringBuilder()
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text", ""))
        return sb.toString().trim().ifEmpty { "(пустой ответ)" }
    }
}