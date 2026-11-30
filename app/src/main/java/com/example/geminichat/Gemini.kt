package com.example.geminichat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException

object Gemini {
    private val FALLBACKS = listOf("gemini-2.5-flash-lite", "gemini-3.1-flash-lite")

    fun generate(
        ctx: Context,
        contents: JSONArray,
        system: String,
        json: Boolean = false,
        cancelled: () -> Boolean = { false }
    ): String {
        val prefs = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val key = prefs.getString("key", "") ?: ""
        val main = prefs.getString("model", MainActivity.DEFAULT_MODEL) ?: MainActivity.DEFAULT_MODEL
        val models = (listOf(main) + FALLBACKS).distinct()

        val body = JSONObject()
            .put("systemInstruction", JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
        if (json) {
            body.put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        }

        var lastError = "нет ответа"
        for (model in models) {
            for (attempt in 1..3) {
                if (cancelled()) throw CancellationException()
                val (code, resp) = post(key, model, body.toString())
                if (code in 200..299) return extractText(resp)
                lastError = "HTTP $code ($model): ${errorMessage(resp)}"
                if (code == 400 || code == 401 || code == 403) throw Exception(lastError)
                if (code == 429 || code == 500 || code == 503 || code == 504) {
                    Thread.sleep(1500L * attempt)
                    continue
                }
                break // 404 и прочее: пробуем следующую модель
            }
        }
        throw Exception(lastError)
    }

    private fun post(key: String, model: String, body: String): Pair<Int, String> {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", key)
            conn.connectTimeout = 20000
            conn.readTimeout = 90000
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return Pair(code, resp)
        } finally {
            conn.disconnect()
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