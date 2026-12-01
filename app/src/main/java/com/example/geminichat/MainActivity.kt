package com.example.geminichat

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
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
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

// ---------- фон: плавающие синие свечения на чёрном ----------

class GlowView(ctx: Context) : View(ctx) {

    private class Orb(val color: Int, val fx: Int, val fy: Int, val ox: Float, val oy: Float, val rf: Float)

    private val orbs = listOf(
        Orb(Color.parseColor("#1F6BFF"), 1, 1, 0f, 1.3f, 0.80f),
        Orb(Color.parseColor("#0A84FF"), 2, 1, 2.1f, 0.4f, 0.66f),
        Orb(Color.parseColor("#3D5AFE"), 1, 2, 4.0f, 2.6f, 0.62f)
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shaders: List<RadialGradient> = emptyList()
    private var radii = FloatArray(3)
    private var phase = 0f

    private val anim = ValueAnimator.ofFloat(0f, 6.2831855f).apply {
        duration = 45000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val base = max(w, h).toFloat()
        radii = FloatArray(orbs.size) { base * orbs[it].rf }
        shaders = orbs.mapIndexed { i, o ->
            val c = o.color
            val inner = Color.argb(0x5C, Color.red(c), Color.green(c), Color.blue(c))
            val mid = Color.argb(0x20, Color.red(c), Color.green(c), Color.blue(c))
            RadialGradient(
                0f, 0f, radii[i],
                intArrayOf(inner, mid, Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        if (shaders.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in orbs.indices) {
            val o = orbs[i]
            val cx = w * (0.5f + 0.5f * cos(phase * o.fx + o.ox))
            val cy = h * (0.5f + 0.5f * sin(phase * o.fy + o.oy))
            paint.shader = shaders[i]
            c.save()
            c.translate(cx, cy)
            c.drawCircle(0f, 0f, radii[i], paint)
            c.restore()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            if (!anim.isStarted) anim.start()
        } else {
            anim.cancel()
        }
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        super.onDetachedFromWindow()
    }
}

// ---------- значки, нарисованные кодом ----------

class IconDrawable(private val kind: String, tint: Int) : Drawable() {

    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(c: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()).toFloat()
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        p.strokeWidth = s * 0.085f
        p.style = Paint.Style.STROKE
        when (kind) {
            "send" -> {
                c.drawLine(cx, cy + s * 0.28f, cx, cy - s * 0.28f, p)
                val head = Path()
                head.moveTo(cx - s * 0.22f, cy - s * 0.06f)
                head.lineTo(cx, cy - s * 0.30f)
                head.lineTo(cx + s * 0.22f, cy - s * 0.06f)
                c.drawPath(head, p)
            }
            "mic" -> {
                c.drawRoundRect(
                    RectF(cx - s * 0.12f, cy - s * 0.34f, cx + s * 0.12f, cy + s * 0.06f),
                    s * 0.12f, s * 0.12f, p
                )
                c.drawArc(
                    RectF(cx - s * 0.24f, cy - s * 0.20f, cx + s * 0.24f, cy + s * 0.22f),
                    15f, 150f, false, p
                )
                c.drawLine(cx, cy + s * 0.22f, cx, cy + s * 0.34f, p)
                c.drawLine(cx - s * 0.10f, cy + s * 0.34f, cx + s * 0.10f, cy + s * 0.34f, p)
            }
            "trash" -> {
                c.drawLine(cx - s * 0.28f, cy - s * 0.18f, cx + s * 0.28f, cy - s * 0.18f, p)
                c.drawLine(cx - s * 0.08f, cy - s * 0.28f, cx + s * 0.08f, cy - s * 0.28f, p)
                c.drawLine(cx - s * 0.08f, cy - s * 0.28f, cx - s * 0.08f, cy - s * 0.18f, p)
                c.drawLine(cx + s * 0.08f, cy - s * 0.28f, cx + s * 0.08f, cy - s * 0.18f, p)
                val body = Path()
                body.moveTo(cx - s * 0.21f, cy - s * 0.18f)
                body.lineTo(cx - s * 0.17f, cy + s * 0.30f)
                body.lineTo(cx + s * 0.17f, cy + s * 0.30f)
                body.lineTo(cx + s * 0.21f, cy - s * 0.18f)
                c.drawPath(body, p)
            }
            "settings" -> {
                val y1 = cy - s * 0.16f
                val y2 = cy + s * 0.16f
                c.drawLine(cx - s * 0.30f, y1, cx + s * 0.30f, y1, p)
                c.drawLine(cx - s * 0.30f, y2, cx + s * 0.30f, y2, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx + s * 0.12f, y1, s * 0.10f, p)
                c.drawCircle(cx - s * 0.12f, y2, s * 0.10f, p)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        p.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        p.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

// ---------- главный экран ----------

class MainActivity : Activity() {

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_AGENT_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_SYS = "Ты — Mega, полезный и дружелюбный ИИ-ассистент. Отвечай на языке пользователя."
        const val REQ_VOICE = 100
        const val REQ_MIC = 2
    }

    // палитра: чёрный AMOLED, белый, синий
    private val TEXT = Color.parseColor("#F5F7FF")
    private val MUTED = Color.parseColor("#8B93A7")
    private val BLUE = Color.parseColor("#2B7BFF")
    private val BLUE2 = Color.parseColor("#4DB2FF")
    private val BLUE_DEEP = Color.parseColor("#1450FF")
    private val GLASS = Color.parseColor("#14FFFFFF")
    private val GLASS_STROKE = Color.parseColor("#2AFFFFFF")
    private val BLUE_GLASS = Color.parseColor("#1F2B7BFF")
    private val BLUE_STROKE = Color.parseColor("#702B7BFF")
    private val GOOD = Color.parseColor("#34D399")
    private val WARN = Color.parseColor("#FFB547")
    private val BAD = Color.parseColor("#FF5C7A")
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendBtn: ImageView
    private lateinit var phoneMode: Switch
    private lateinit var wakeSwitch: Switch
    private lateinit var statusView: TextView
    private var agentBubble: TextView? = null
    private val history = JSONArray()
    private var busy = false
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    private val ticker = object : Runnable {
        override fun run() {
            refreshStatus()
            if (wakeSwitch.isChecked != WakeService.running) wakeSwitch.isChecked = WakeService.running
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

    private fun blueGrad(radius: Float): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(BLUE_DEEP, BLUE2))
            .apply { cornerRadius = radius }

    private fun ripple(content: Drawable, radius: Float): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
            content,
            rounded(Color.WHITE, radius)
        )

    // style: 0 — стекло, 1 — синяя кнопка со свечением, 2 — без фона
    private fun iconBtn(kind: String, sizeDp: Int, style: Int, onClick: () -> Unit): ImageView =
        ImageView(this).apply {
            setImageDrawable(IconDrawable(kind, Color.WHITE))
            val pad = (dp(sizeDp) * 0.27f).toInt()
            setPadding(pad, pad, pad, pad)
            val r = dp(sizeDp) / 2f
            background = when (style) {
                1 -> ripple(blueGrad(r), r)
                0 -> ripple(rounded(GLASS, r, GLASS_STROKE), r)
                else -> ripple(rounded(Color.TRANSPARENT, r), r)
            }
            if (style == 1 && Build.VERSION.SDK_INT >= 28) {
                elevation = dp(8).toFloat()
                outlineSpotShadowColor = BLUE
                outlineAmbientShadowColor = BLUE
            }
            contentDescription = kind
            setOnClickListener { onClick() }
        }

    private fun pill(text: String, onClick: () -> Unit): TextView =
        label(text, 12f, Color.WHITE, Fonts.semi).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = ripple(blueGrad(dp(14).toFloat()), dp(14).toFloat())
            setOnClickListener { onClick() }
        }

    // ---------- создание экрана ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Fonts.init(this)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val frame = FrameLayout(this)
        frame.addView(GlowView(this), FrameLayout.LayoutParams(MATCH, MATCH))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        frame.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))

        // --- шапка (стекло) ---
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = rounded(GLASS, dp(26).toFloat(), GLASS_STROKE)
        }
        val logoBox = FrameLayout(this).apply {
            background = rounded(Color.BLACK, dp(14).toFloat(), GLASS_STROKE)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        val logoImg = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher_foreground)
            scaleType = ImageView.ScaleType.FIT_XY
        }
        logoBox.addView(logoImg, FrameLayout.LayoutParams(dp(66), dp(66), Gravity.CENTER))
        header.addView(logoBox, LinearLayout.LayoutParams(dp(44), dp(44)))

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titleCol.addView(label("Mega", 21f, Color.WHITE, Fonts.bold))
        statusView = label("●", 11f, MUTED, Fonts.medium)
        titleCol.addView(statusView)
        header.addView(titleCol, LinearLayout.LayoutParams(0, WRAP, 1f))

        header.addView(
            iconBtn("trash", 42, 0) { clearChat() },
            LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(8) }
        )
        header.addView(
            iconBtn("settings", 42, 0) { showSettings() },
            LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(8) }
        )
        root.addView(header, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(10), dp(8), dp(10), 0)
        })

        // --- карточка режима (стекло) ---
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = rounded(GLASS, dp(20).toFloat(), GLASS_STROKE)
        }
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        phoneMode = Switch(this).apply {
            thumbTintList = ColorStateList(states, intArrayOf(BLUE2, MUTED))
            trackTintList = ColorStateList(
                states,
                intArrayOf(Color.parseColor("#662B7BFF"), Color.parseColor("#33FFFFFF"))
            )
            setOnCheckedChangeListener { _, _ -> refreshStatus() }
        }
        val cardText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        cardText.addView(label("Управление телефоном", 14f, Color.WHITE, Fonts.semi))
        cardText.addView(label("ИИ сам нажимает и вводит текст", 11f, MUTED, Fonts.regular))
        card.addView(phoneMode)
        card.addView(cardText, LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(pill("Доступы") { showPermissions() })
        root.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(10), dp(10), dp(10), 0)
        })

        // --- карточка игрового режима (стекло) ---
        val gameCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = rounded(GLASS, dp(20).toFloat(), GLASS_STROKE)
        }
        wakeSwitch = Switch(this).apply {
            thumbTintList = ColorStateList(states, intArrayOf(BLUE2, MUTED))
            trackTintList = ColorStateList(
                states,
                intArrayOf(Color.parseColor("#662B7BFF"), Color.parseColor("#33FFFFFF"))
            )
            isChecked = WakeService.running
            setOnCheckedChangeListener { btn, on ->
                if (btn.isPressed) {
                    if (on) enableWake() else stopWake()
                }
            }
        }
        val gameText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        gameText.addView(label("Игровой режим", 14f, Color.WHITE, Fonts.semi))
        gameText.addView(label("Скажи «Привет Мега» — ИИ играет за тебя", 11f, MUTED, Fonts.regular))
        gameCard.addView(wakeSwitch)
        gameCard.addView(gameText, LinearLayout.LayoutParams(0, WRAP, 1f))
        gameCard.addView(pill("Играть") { startGameNow() })
        root.addView(gameCard, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(10), dp(8), dp(10), 0)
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

        // --- поле ввода (стекло) ---
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = rounded(GLASS, dp(30).toFloat(), GLASS_STROKE)
        }
        input = EditText(this).apply {
            hint = "Сообщение или команда…"
            setHintTextColor(MUTED)
            setTextColor(Color.WHITE)
            typeface = Fonts.regular
            textSize = 15f
            maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = null
            setPadding(dp(14), dp(10), dp(8), dp(10))
        }
        val mic = iconBtn("mic", 42, 2) { startVoice() }
        sendBtn = iconBtn("send", 44, 1) { submit() }
        bar.addView(input, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(mic, LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(2) })
        bar.addView(sendBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4) })
        root.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(10), dp(4), dp(10), dp(10))
        })

        setContentView(frame)

        AgentService.listener = {
            agentBubble?.text = AgentService.logs.joinToString("\n")
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }

        addBubble("Привет! Я Mega — твоя нейросеть на базе Gemini. Включи «Управление телефоном» и продиктуй команду, либо включи игровой режим и скажи «Привет Мега» в игре.", false)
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
            WakeService.running -> Pair("● Слушаю «Привет Мега»", GOOD)
            !phoneMode.isChecked -> Pair("● Режим чата", BLUE2)
            !a11y -> Pair("● Спец. возможности не подключены", WARN)
            !overlay -> Pair("● Нужно разрешение «Поверх окон»", WARN)
            else -> Pair("● Готов управлять телефоном", GOOD)
        }
        statusView.text = txt
        statusView.setTextColor(col)
    }

    // ---------- игровой режим ----------

    private fun enableWake() {
        if (Build.VERSION.SDK_INT < 30) {
            toast("Игровой режим работает на Android 11 и новее")
            wakeSwitch.isChecked = false
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        startWake()
    }

    private fun startWake() {
        try {
            startForegroundService(Intent(this, WakeService::class.java))
            toast("Слушаю «Привет Мега». Микрофон включён, это видно в уведомлении.")
        } catch (e: Exception) {
            toast("Не удалось включить прослушивание: ${e.message}")
            wakeSwitch.isChecked = false
        }
    }

    private fun stopWake() {
        stopService(Intent(this, WakeService::class.java))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startWake()
            } else {
                wakeSwitch.isChecked = false
                toast("Без доступа к микрофону слушать «Привет Мега» нельзя")
            }
        }
    }

    private fun startGameNow() {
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
        AgentService.logs.clear()
        val err = svc.beginGame("")
        if (err != null) {
            toast(err)
            return
        }
        addBubble("Игровой режим", true)
        agentBubble = addBubble("⏳ Открой игру — я начну сам", false, true)
        handler.postDelayed({ moveTaskToBack(true) }, 300)
    }

    // ---------- пузыри ----------

    private fun addBubble(text: String, isUser: Boolean, agent: Boolean = false): TextView {
        val r = dp(20).toFloat()
        val s = dp(6).toFloat()
        val bg: GradientDrawable = when {
            isUser -> GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(BLUE_DEEP, BLUE2))
            agent -> GradientDrawable().apply {
                setColor(BLUE_GLASS)
                setStroke(dp(1), BLUE_STROKE)
            }
            else -> GradientDrawable().apply {
                setColor(GLASS)
                setStroke(dp(1), GLASS_STROKE)
            }
        }
        bg.cornerRadii = if (isUser) floatArrayOf(r, r, r, r, s, s, r, r)
        else floatArrayOf(r, r, r, r, r, r, s, s)

        val tv = TextView(this).apply {
            this.text = text
            textSize = if (agent) 13f else 15f
            typeface = Fonts.regular
            setLineSpacing(0f, 1.15f)
            setTextIsSelectable(true)
            setTextColor(if (isUser) Color.WHITE else TEXT)
            maxWidth = (resources.displayMetrics.widthPixels * 0.82).toInt()
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = bg
        }
        val lp = LinearLayout.LayoutParams(WRAP, WRAP).apply {
            setMargins(dp(4), dp(5), dp(4), dp(5))
            gravity = if (isUser) Gravity.END else Gravity.START
        }
        tv.alpha = 0f
        tv.translationY = dp(12).toFloat()
        chat.addView(tv, lp)
        tv.animate().alpha(1f).translationY(0f).setDuration(240).start()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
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

    // ---------- окна с размытием фона ----------

    private fun sheet(title: String, content: View, actions: List<Pair<String, () -> Unit>>) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
        }
        box.addView(label(title, 20f, Color.WHITE, Fonts.bold))
        box.addView(content, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        val holder = ScrollView(this).apply {
            addView(box)
            isVerticalScrollBarEnabled = false
        }
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setContentView(holder)

        actions.forEachIndexed { i, (name, action) ->
            val primary = i == 0
            val r = dp(16).toFloat()
            val b = label(name, 14f, Color.WHITE, Fonts.semi).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(13), dp(12), dp(13))
                background = if (primary) ripple(blueGrad(r), r)
                else ripple(rounded(GLASS, r, GLASS_STROKE), r)
                setOnClickListener {
                    dlg.dismiss()
                    action()
                }
            }
            box.addView(b, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        }

        dlg.window?.let { w ->
            w.setBackgroundDrawable(rounded(Color.parseColor("#C0040408"), dp(28).toFloat(), GLASS_STROKE))
            w.setLayout((resources.displayMetrics.widthPixels * 0.93).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            if (Build.VERSION.SDK_INT >= 31) {
                w.setBackgroundBlurRadius(90)
                val a = w.attributes
                a.flags = a.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                a.blurBehindRadius = 40
                a.dimAmount = 0.55f
                w.attributes = a
            }
        }
        dlg.show()
    }

    private fun field(value: String, hint: String, rows: Int = 1): EditText =
        EditText(this).apply {
            setText(value)
            this.hint = hint
            setHintTextColor(MUTED)
            setTextColor(Color.WHITE)
            typeface = Fonts.regular
            textSize = 14f
            if (rows == 1) {
                setSingleLine()
            } else {
                minLines = rows
                gravity = Gravity.TOP or Gravity.START
            }
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = rounded(GLASS, dp(14).toFloat(), GLASS_STROKE)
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
        val gameEt = field(prefs.getString("game_model", "") ?: "", "по умолчанию как для управления")
        val sysEt = field(prefs.getString("sys", DEFAULT_SYS) ?: DEFAULT_SYS, "Характер нейросети", 3)
        addLabeled(form, "API-ключ Gemini", keyEt)
        addLabeled(form, "Модель для чата", modelEt)
        addLabeled(form, "Модель для управления телефоном (lite быстрее, flash умнее)", agentEt)
        addLabeled(form, "Модель для игр (нужна поддержка картинок)", gameEt)
        addLabeled(form, "Системный промпт для чата", sysEt)

        sheet("Настройки", form, listOf(
            "Сохранить" to {
                prefs.edit()
                    .putString("key", keyEt.text.toString().trim())
                    .putString("model", modelEt.text.toString().trim().ifEmpty { DEFAULT_MODEL })
                    .putString("agent_model", agentEt.text.toString().trim().ifEmpty { DEFAULT_AGENT_MODEL })
                    .putString("game_model", gameEt.text.toString().trim())
                    .putString("sys", sysEt.text.toString().trim().ifEmpty { DEFAULT_SYS })
                    .apply()
            },
            "Отмена" to { }
        ))
    }

    private fun statusRow(text: String, ok: Boolean): TextView =
        label((if (ok) "●  " else "○  ") + text, 13f, if (ok) GOOD else BAD, Fonts.medium).apply {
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
        val mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(statusRow("Специальные возможности подключены", a11y))
        body.addView(statusRow("Поверх других окон (кнопка СТОП)", overlay))
        body.addView(statusRow("Микрофон (для «Привет Мега»)", mic))
        body.addView(label(
            "Если переключатель в настройках включён, а здесь не горит — выключи и включи его заново. " +
                    "На Xiaomi/Redmi/POCO ещё включи «Автозапуск» для приложения, поставь батарею " +
                    "«Без ограничений» и не смахивай приложение из недавних. " +
                    "Пока ИИ работает, кнопка громкости вниз тоже останавливает его.",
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
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }.start()
    }

    private fun msg(role: String, text: String) = JSONObject()
        .put("role", role)
        .put("parts", JSONArray().put(JSONObject().put("text", text)))
}