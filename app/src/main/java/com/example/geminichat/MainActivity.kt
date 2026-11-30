package com.example.geminichat

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : Activity() {

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_AGENT_MODEL = "gemini-2.5-flash-lite"
        const val DEFAULT_SYS = "Ты — полезный и дружелюбный ИИ-ассистент. Отвечай на языке пользователя."
        const val REQ_VOICE = 100
    }

    // палитра
    private val BG = Color.parseColor("#0E1120")
    private val SURFACE = Color.parseColor("#171B30")
    private val SURFACE2 = Color.parseColor("#1F2440")
    private val STROKE = Color.parseColor("#2C3358")
    private val TEXT = Color.parseColor("#ECEEF9")
    private val MUTED = Color.parseColor("#8C93B8")
    private val ACCENT = Color.parseColor("#7C5CFF")
    private val ACCENT2 = Color.parseColor("#4F8CFF")
    private val GOOD = Color.parseColor("#35D07F")
    private val WARN = Color.parseColor("#FFB547")
    private val BAD = Color.parseColor("#FF5C7A")
    private val HEADER_TOP = Color.parseColor("#232852")
    private val HEADER_BOTTOM = Color.parseColor("#141831")
    private val AGENT_BG = Color.parseColor("#1A1F3D")
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendBtn: TextView
    private lateinit var phoneMode: Switch
    private lateinit var statusView: TextView
    private var agentBubble: TextView? = null
    private val history = JSONArray()
    private var busy = false
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    private val ticker = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 1500)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    // ---------- помощники оформления ----------

    private fun label(text: String, sizeSp: Float, color: Int, tf: Typeface): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            typeface = tf
        }

    private fun rounded(fill: Int, radius: Float, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radius
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun ripple(fill: Int, radius: Float, stroke: Int = 0): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
            rounded(fill, radius, stroke),
            rounded(Color.WHITE, radius)
        )

    private fun gradRipple(radius: Float): RippleDrawable {
        val g = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(ACCENT, ACCENT2))
            .apply { cornerRadius = radius }
        return RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#44FFFFFF")),
            g,
            rounded(Color.WHITE, radius)
        )
    }

    private fun circleBtn(text: String, sizeDp: Int, gradient: Boolean, onClick: () -> Unit): TextView =
        label(text, 18f, Color.WHITE, Fonts.bold).apply {
            gravity = Gravity.CENTER
            background = if (gradient) gradRipple(dp(sizeDp) / 2f) else ripple(SURFACE2, dp(sizeDp) / 2f, STROKE)
            setOnClickListener { onClick() }
        }

    private fun pill(text: String, onClick: () -> Unit): TextView =
        label(text, 12f, Color.WHITE, Fonts.semi).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = ripple(ACCENT, dp(14).toFloat())
            setOnClickListener { onClick() }
        }

    // ---------- создание экрана ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Fonts.init(this)
        window.setBackgroundDrawable(ColorDrawable(BG))
        window.statusBarColor = HEADER_TOP
        window.navigationBarColor = BG

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            fitsSystemWindows = true
        }

        // --- шапка ---
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(12), dp(16))
            val rr = dp(26).toFloat()
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(HEADER_TOP, HEADER_BOTTOM)
            ).apply { cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, rr, rr, rr, rr) }
        }
        val logo = label("G", 20f, Color.WHITE, Fonts.bold).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(ACCENT, ACCENT2)
            ).apply { shape = GradientDrawable.OVAL }
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(44), dp(44)))

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titleCol.addView(label("Gemini Chat", 19f, TEXT, Fonts.bold))
        statusView = label("●", 11f, MUTED, Fonts.medium)
        titleCol.addView(statusView)
        header.addView(titleCol, LinearLayout.LayoutParams(0, WRAP, 1f))

        header.addView(
            circleBtn("🗑", 42, false) { clearChat() },
            LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(8) }
        )
        header.addView(
            circleBtn("⚙", 42, false) { showSettings() },
            LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(8) }
        )
        root.addView(header)

        // --- карточка режима ---
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = rounded(SURFACE, dp(16).toFloat(), STROKE)
        }
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        phoneMode = Switch(this).apply {
            thumbTintList = ColorStateList(states, intArrayOf(ACCENT, MUTED))
            trackTintList = ColorStateList(
                states,
                intArrayOf(Color.parseColor("#557C5CFF"), Color.parseColor("#33FFFFFF"))
            )
            setOnCheckedChangeListener { _, _ -> refreshStatus() }
        }
        val cardText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        cardText.addView(label("Управление телефоном", 14f, TEXT, Fonts.semi))
        cardText.addView(label("ИИ сам нажимает и вводит текст", 11f, MUTED, Fonts.regular))
        card.addView(phoneMode)
        card.addView(cardText, LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(pill("Доступы") { showPermissions() })
        root.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(12), dp(12), dp(12), 0)
        })

        // --- чат ---
        chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        scroll = ScrollView(this).apply {
            addView(chat)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // --- ввод ---
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(10), dp(6), dp(10), dp(10))
        }
        input = EditText(this).apply {
            hint = "Сообщение или команда…"
            setHintTextColor(MUTED)
            setTextColor(TEXT)
            typeface = Fonts.regular
            textSize = 15f
            maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = rounded(SURFACE, dp(24).toFloat(), STROKE)
        }
        val mic = circleBtn("🎤", 46, false) { startVoice() }
        sendBtn = circleBtn("➤", 46, true) { submit() }
        bar.addView(input, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(mic, LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(8) })
        bar.addView(sendBtn, LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(8) })
        root.addView(bar)

        setContentView(root)

        AgentService.listener = {
            agentBubble?.text = AgentService.logs.joinToString("\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }

        addBubble("Привет! Я твоя нейросеть на базе Gemini. Включи «Управление телефоном» и продиктуй команду 🎤", false)
        if (AgentService.logs.isNotEmpty()) {
            agentBubble = addBubble(AgentService.logs.joinToString("\n"), false, true)
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        refreshStatus()
        if (prefs.getString("key", "").isNullOrBlank()) showSettings()
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDestroy() {
        AgentService.listener = null
        super.onDestroy()
    }

    private fun refreshStatus() {
        val a11y = AgentService.instance != null
        val overlay = Settings.canDrawOverlays(this)
        val (txt, col) = when {
            !phoneMode.isChecked -> Pair("● Режим чата", ACCENT2)
            !a11y -> Pair("● Спец. возможности не подключены", WARN)
            !overlay -> Pair("● Нужно разрешение «Поверх окон»", WARN)
            else -> Pair("● Готов управлять телефоном", GOOD)
        }
        statusView.text = txt
        statusView.setTextColor(col)
    }

    // ---------- пузыри ----------

    private fun addBubble(text: String, isUser: Boolean, agent: Boolean = false): TextView {
        val r = dp(20).toFloat()
        val s = dp(6).toFloat()
        val bg: GradientDrawable = if (isUser) {
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(ACCENT, ACCENT2))
        } else {
            GradientDrawable().apply {
                setColor(if (agent) AGENT_BG else SURFACE2)
                setStroke(dp(1), if (agent) ACCENT else STROKE)
            }
        }
        bg.cornerRadii = if (isUser) floatArrayOf(r, r, r, r, s, s, r, r)
        else floatArrayOf(r, r, r, r, r, r, s, s)

        val tv = TextView(this).apply {
            this.text = text
            textSize = 15f
            typeface = Fonts.regular
            setLineSpacing(0f, 1.15f)
            setTextIsSelectable(true)
            setTextColor(TEXT)
            maxWidth = (resources.displayMetrics.widthPixels * 0.82).toInt()
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = bg
        }
        val lp = LinearLayout.LayoutParams(WRAP, WRAP).apply {
            setMargins(dp(4), dp(5), dp(4), dp(5))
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

    // ---------- окна (настройки / доступы) ----------

    private fun sheet(title: String, content: View, actions: List<Pair<String, () -> Unit>>) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
            background = rounded(SURFACE, dp(24).toFloat(), STROKE)
        }
        box.addView(label(title, 18f, TEXT, Fonts.bold))
        box.addView(content, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        val holder = ScrollView(this).apply { addView(box) }
        val dlg = AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK).setView(holder).create()

        actions.forEachIndexed { i, (name, action) ->
            val primary = i == 0
            val b = label(name, 14f, if (primary) Color.WHITE else TEXT, Fonts.semi).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = if (primary) gradRipple(dp(14).toFloat()) else ripple(SURFACE2, dp(14).toFloat())
                setOnClickListener {
                    dlg.dismiss()
                    action()
                }
            }
            box.addView(b, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        }

        dlg.show()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.93).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    private fun field(value: String, hint: String, rows: Int = 1): EditText =
        EditText(this).apply {
            setText(value)
            this.hint = hint
            setHintTextColor(MUTED)
            setTextColor(TEXT)
            typeface = Fonts.regular
            textSize = 14f
            if (rows == 1) {
                setSingleLine()
            } else {
                minLines = rows
                gravity = Gravity.TOP or Gravity.START
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(SURFACE2, dp(12).toFloat(), STROKE)
        }

    private fun addLabeled(parent: LinearLayout, title: String, v: View) {
        parent.addView(label(title, 12f, MUTED, Fonts.medium).apply {
            setPadding(dp(4), dp(10), 0, dp(4))
        })
        parent.addView(v)
    }

    private fun showSettings() {
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val keyEt = field(prefs.getString("key", "") ?: "", "AIza…")
        val modelEt = field(prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL, DEFAULT_MODEL)
        val agentEt = field(
            prefs.getString("agent_model", DEFAULT_AGENT_MODEL) ?: DEFAULT_AGENT_MODEL,
            DEFAULT_AGENT_MODEL
        )
        val sysEt = field(prefs.getString("sys", DEFAULT_SYS) ?: DEFAULT_SYS, "Характер нейросети", 3)
        addLabeled(form, "API-ключ Gemini", keyEt)
        addLabeled(form, "Модель для чата", modelEt)
        addLabeled(form, "Модель для управления телефоном (flash-lite быстрее, flash умнее)", agentEt)
        addLabeled(form, "Системный промпт для чата", sysEt)

        sheet("Настройки", form, listOf(
            "Сохранить" to {
                prefs.edit()
                    .putString("key", keyEt.text.toString().trim())
                    .putString("model", modelEt.text.toString().trim().ifEmpty { DEFAULT_MODEL })
                    .putString("agent_model", agentEt.text.toString().trim().ifEmpty { DEFAULT_AGENT_MODEL })
                    .putString("sys", sysEt.text.toString().trim().ifEmpty { DEFAULT_SYS })
                    .apply()
            },
            "Отмена" to { }
        ))
    }

    private fun statusRow(text: String, ok: Boolean): TextView =
        label((if (ok) "✅  " else "❌  ") + text, 13f, if (ok) GOOD else BAD, Fonts.medium).apply {
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun openBattery() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun showPermissions() {
        val a11y = AgentService.instance != null
        val overlay = Settings.canDrawOverlays(this)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(statusRow("Специальные возможности подключены", a11y))
        body.addView(statusRow("Поверх других окон (кнопка СТОП)", overlay))
        body.addView(label(
            "Если переключатель в настройках включён, а здесь ❌ — выключи и включи его заново. " +
                    "На Xiaomi/Redmi/POCO ещё включи «Автозапуск» для приложения, поставь батарею " +
                    "«Без ограничений» и не смахивай приложение из недавних.",
            12f, MUTED, Fonts.regular
        ).apply { setPadding(0, dp(8), 0, 0) })

        sheet("Доступы", body, listOf(
            "Спец. возможности" to { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            "Поверх других окон" to {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            },
            "Батарея и автозапуск" to { openBattery() },
            "Закрыть" to { }
        ))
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
        val svc = AgentService.instance
        if (svc == null) {
            toast("Спец. возможности не подключены. Открой «Доступы».")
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
        agentBubble = addBubble("⏳ Запускаю…", false, true)

        File(filesDir, "stop.flag").delete()
        File(filesDir, "stop.ready").delete()
        try {
            startForegroundService(Intent(this, StopService::class.java))
            startForegroundService(Intent(this, KeepAliveService::class.java))
        } catch (e: Exception) {
            toast("Не удалось запустить кнопку СТОП: ${e.message}")
            return
        }
        svc.runTask(cmd)
        handler.postDelayed({ moveTaskToBack(true) }, 400)
    }

    private fun sendChat(text: String) {
        if (busy) return
        input.setText("")
        hideKeyboard()
        while (history.length() > 24) {
            history.remove(0)
            history.remove(0)
        }
        history.put(msg("user", text))
        addBubble(text, true)
        val pending = addBubble("…", false)
        busy = true
        sendBtn.alpha = 0.5f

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
                    sendBtn.alpha = 1f
                    scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
                }
            }
        }.start()
    }

    private fun msg(role: String, text: String) = JSONObject()
        .put("role", role)
        .put("parts", JSONArray().put(JSONObject().put("text", text)))
}