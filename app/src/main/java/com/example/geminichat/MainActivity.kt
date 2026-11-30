package com.example.geminichat

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_SYS = "Ты — полезный и дружелюбный ИИ-ассистент. Отвечай на языке пользователя."
    }

    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendBtn: Button
    private val history = JSONArray()
    private var busy = false
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F4F5F7"))
            fitsSystemWindows = true
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(8), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        val title = TextView(this).apply {
            text = "Gemini Chat"
            textSize = 20f
            setTextColor(Color.BLACK)
        }
        bar.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val clearBtn = Button(this).apply {
            text = "Очистить"
            setOnClickListener { clearChat() }
        }
        val setBtn = Button(this).apply {
            text = "⚙"
            setOnClickListener { showSettings() }
        }
        bar.addView(clearBtn)
        bar.addView(setBtn)
        root.addView(bar)

        chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        scroll = ScrollView(this).apply { addView(chat) }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(Color.WHITE)
        }
        input = EditText(this).apply {
            hint = "Сообщение…"
            maxLines = 5
        }
        sendBtn = Button(this).apply {
            text = "➤"
            setOnClickListener { send() }
        }
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sendBtn)
        root.addView(row)

        setContentView(root)

        addBubble("Привет! Я твоя нейросеть на базе Gemini. Чем помочь?", false)
        if (prefs.getString("key", "").isNullOrBlank()) {
            showSettings()
        }
    }

    private fun addBubble(text: String, isUser: Boolean): TextView {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 16f
            setTextIsSelectable(true)
            setTextColor(if (isUser) Color.WHITE else Color.BLACK)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor(if (isUser) "#1A73E8" else "#FFFFFF"))
            }
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(if (isUser) 48 else 4), dp(4), dp(if (isUser) 4 else 48), dp(4))
            gravity = if (isUser) Gravity.END else Gravity.START
        }
        chat.addView(tv, lp)
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        return tv
    }

    private fun clearChat() {
        history.let { while (it.length() > 0) it.remove(0) }
        chat.removeAllViews()
        addBubble("Чат очищен. О чём поговорим?", false)
    }

    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
        }
        val keyEt = EditText(this).apply {
            hint = "Gemini API key"
            setText(prefs.getString("key", ""))
            setSingleLine()
        }
        val modelEt = EditText(this).apply {
            hint = "Модель"
            setText(prefs.getString("model", DEFAULT_MODEL))
            setSingleLine()
        }
        val sysEt = EditText(this).apply {
            hint = "Системный промпт (характер нейросети)"
            setText(prefs.getString("sys", DEFAULT_SYS))
            minLines = 3
        }
        box.addView(keyEt)
        box.addView(modelEt)
        box.addView(sysEt)

        AlertDialog.Builder(this)
            .setTitle("Настройки")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                prefs.edit()
                    .putString("key", keyEt.text.toString().trim())
                    .putString("model", modelEt.text.toString().trim().ifEmpty { DEFAULT_MODEL })
                    .putString("sys", sysEt.text.toString().trim().ifEmpty { DEFAULT_SYS })
                    .apply()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun send() {
        if (busy) return
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        if (prefs.getString("key", "").isNullOrBlank()) {
            showSettings()
            return
        }
        input.setText("")
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)

        history.put(msg("user", text))
        addBubble(text, true)
        val pending = addBubble("…", false)
        busy = true
        sendBtn.isEnabled = false

        Thread {
            try {
                val answer = callGemini()
                history.put(msg("model", answer))
                runOnUiThread { pending.text = answer }
            } catch (e: Exception) {
                history.remove(history.length() - 1)
                runOnUiThread { pending.text = "Ошибка: ${e.message}" }
            } finally {
                runOnUiThread {
                    busy = false
                    sendBtn.isEnabled = true
                    scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
                }
            }
        }.start()
    }

    private fun msg(role: String, text: String) = JSONObject()
        .put("role", role)
        .put("parts", JSONArray().put(JSONObject().put("text", text)))

    private fun callGemini(): String {
        val key = prefs.getString("key", "") ?: ""
        val model = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        val sys = prefs.getString("sys", DEFAULT_SYS) ?: DEFAULT_SYS

        val body = JSONObject()
            .put("systemInstruction", JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", sys))))
            .put("contents", history)

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("x-goog-api-key", key)
        conn.connectTimeout = 20000
        conn.readTimeout = 90000
        conn.doOutput = true
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = stream.bufferedReader().use { it.readText() }

        if (code !in 200..299) {
            val m = try {
                JSONObject(resp).getJSONObject("error").getString("message")
            } catch (e: Exception) { resp }
            throw Exception("HTTP $code: $m")
        }

        val cands = JSONObject(resp).optJSONArray("candidates")
        if (cands == null || cands.length() == 0) return "(пустой ответ — возможно, заблокирован фильтром)"
        val parts = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
            ?: return "(пустой ответ)"
        val sb = StringBuilder()
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text", ""))
        return sb.toString().trim().ifEmpty { "(пустой ответ)" }
    }
}