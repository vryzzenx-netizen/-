package com.example.geminichat

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : Activity() {

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_SYS = "Ты — полезный и дружелюбный ИИ-ассистент. Отвечай на языке пользователя."
        const val REQ_VOICE = 100
    }

    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendBtn: Button
    private lateinit var phoneMode: Switch
    private var agentBubble: TextView? = null
    private val history = JSONArray()
    private var busy = false
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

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
            setPadding(dp(16), dp(10), dp(8), dp(6))
            setBackgroundColor(Color.WHITE)
        }
        val title = TextView(this).apply {
            text = "Gemini Chat"
            textSize = 20f
            setTextColor(Color.BLACK)
        }
        bar.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply {
            text = "Очистить"
            setOnClickListener { clearChat() }
        })
        bar.addView(Button(this).apply {
            text = "⚙"
            setOnClickListener { showSettings() }
        })
        root.addView(bar)

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), dp(8))
            setBackgroundColor(Color.WHITE)
        }
        phoneMode = Switch(this).apply { text = "📱 Управлять телефоном" }
        modeRow.addView(phoneMode, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        modeRow.addView(Button(this).apply {
            text = "Доступы"
            setOnClickListener { showPermissions() }
        })
        root.addView(modeRow)

        chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        scroll = ScrollView(this).apply { addView(chat) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(Color.WHITE)
        }
        input = EditText(this).apply {
            hint = "Сообщение или команда…"
            maxLines = 5
        }
        val micBtn = Button(this).apply {
            text = "🎤"
            setOnClickListener { startVoice() }
        }
        sendBtn = Button(this).apply {
            text = "➤"
            setOnClickListener { submit() }
        }
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(micBtn)
        row.addView(sendBtn)
        root.addView(row)

        setContentView(root)

        AgentService.listener = {
            agentBubble?.text = AgentService.logs.joinToString("\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }

        addBubble("Привет! Я твоя нейросеть на базе Gemini. Включи переключатель «Управлять телефоном» и скажи, что сделать.", false)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (prefs.getString("key", "").isNullOrBlank()) showSettings()
    }

    override fun onDestroy() {
        AgentService.listener = null
        super.onDestroy()
    }

    // ---------- UI ----------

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

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun clearChat() {
        while (history.length() > 0) history.remove(0)
        chat.removeAllViews()
        agentBubble = null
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
            hint = "Системный промпт для режима чата"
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

    private fun showPermissions() {
        val a11y = AgentService.instance != null
        val overlay = Settings.canDrawOverlays(this)
        val status = "Специальные возможности: " + (if (a11y) "✅ включены" else "❌ выключены") + "\n" +
                "Поверх других окон (кнопка СТОП): " + (if (overlay) "✅ разрешено" else "❌ не разрешено") +
                "\n\nБез обоих пунктов управление телефоном не запустится."
        AlertDialog.Builder(this)
            .setTitle("Доступы")
            .setMessage(status)
            .setPositiveButton("Спец. возможности") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNeutralButton("Поверх окон") { _, _ ->
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    // ---------- голос ----------

    private fun startVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Говори команду")
        try {
            startActivityForResult(i, REQ_VOICE)
        } catch (e: Exception) {
            toast("На телефоне нет службы распознавания речи Google")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK) {
            val t = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!t.isNullOrBlank()) {
                input.setText(t)
                submit()
            }
        }
    }

    // ---------- отправка ----------

    private fun submit() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        if (prefs.getString("key", "").isNullOrBlank()) {
            showSettings()
            return
        }
        if (phoneMode.isChecked) runPhoneTask(text) else sendChat(text)
    }

    private fun runPhoneTask(cmd: String) {
        if (AgentService.instance == null) {
            toast("Сначала включи «Специальные возможности» для этого приложения")
            showPermissions()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("Нужно разрешение «Поверх других окон»: без кнопки СТОП я не запущусь")
            showPermissions()
            return
        }
        input.setText("")
        hideKeyboard()
        addBubble(cmd, true)
        AgentService.logs.clear()
        agentBubble = addBubble("⏳ Запускаю…", false)

        File(filesDir, "stop.flag").delete()
        startForegroundService(Intent(this, StopService::class.java))
        Handler(Looper.getMainLooper()).postDelayed({
            AgentService.instance?.runTask(cmd)
            moveTaskToBack(true)
        }, 800)
    }

    private fun sendChat(text: String) {
        if (busy) return
        input.setText("")
        hideKeyboard()
        history.put(msg("user", text))
        addBubble(text, true)
        val pending = addBubble("…", false)
        busy = true
        sendBtn.isEnabled = false

        Thread {
            try {
                val sys = prefs.getString("sys", DEFAULT_SYS) ?: DEFAULT_SYS
                val answer = Gemini.generate(this, history, sys)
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
}