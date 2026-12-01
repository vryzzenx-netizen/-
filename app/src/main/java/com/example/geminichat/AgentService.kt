package com.example.geminichat

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AgentService : AccessibilityService() {

    companion object {
        @Volatile var instance: AgentService? = null
        val logs = CopyOnWriteArrayList<String>()
        @Volatile var listener: (() -> Unit)? = null

        const val ACTION_STOP = "com.example.geminichat.STOP"
        const val MAX_STEPS = 15
        const val MAX_ELEMENTS = 70

        // Сюда ИИ не заходит
        val BLOCKED = setOf(
            "com.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.miui.securitycenter",
            "com.miui.packageinstaller",
            "com.lbe.security.miui"
        )

        val SYSTEM = """
You control an Android phone through accessibility on behalf of its owner. Be fast and decisive.
Each turn you get: TASK, DONE SO FAR, optionally INSTALLED APPS, and SCREEN (numbered elements).
Reply with ONE JSON object and nothing else. Always include "thought" (max 8 words, Russian) and "action".
Actions:
{"thought":"...","action":"open_app","app":"<exact name from INSTALLED APPS>"}
{"thought":"...","action":"click","id":<number from SCREEN>}
{"thought":"...","action":"tap","id":<number from SCREEN>}   (real finger tap at the element's center; use it when click changed nothing)
{"thought":"...","action":"type","id":<number of input field>,"text":"...","submit":true}
{"thought":"...","action":"scroll","direction":"down"}   (or "up")
{"thought":"...","action":"back"}   {"thought":"...","action":"home"}   {"thought":"...","action":"wait"}
{"thought":"...","action":"done","message":"<short result, Russian>"}
{"thought":"...","action":"fail","message":"<reason, Russian>"}
Rules:
- One action per turn. Use only ids that exist in SCREEN.
- Elements marked item="A | B | C" are whole list items (a video, a chat, a message row); the parts are the texts inside it. Click the item whose text matches what the owner asked for (video title, chat name).
- The owner may name apps in Russian (хром = Chrome, ютуб = YouTube, телеграм = Telegram, настройки = Settings). Map them to names from INSTALLED APPS.
- To search: type the query with submit=true. If Enter did not work, click the search button.
- If the wanted item is not visible, scroll down and look again. If the screen looks empty or still loading, use wait.
- If a click did not change the screen, try tap on the same id, or on a neighbouring element of the same item.
- When the goal is visibly reached, answer done at once. No extra steps.
- Never enter or read passwords or card numbers. Never confirm payments, purchases, transfers, deletions or send messages unless TASK explicitly asks for exactly that; otherwise answer fail.
- If an action fails twice, try another way; if impossible answer fail.
- Screens marked as closed are not available: use back, home or open_app.
""".trimIndent()
    }

    private class Snap(val text: String, val nodes: HashMap<Int, AccessibilityNodeInfo>)

    private val ui = Handler(Looper.getMainLooper())
    private val runId = AtomicInteger(0)
    @Volatile private var worker: Thread? = null
    @Volatile private var receiverRegistered = false
    @Volatile private var lastEventPkg: String? = null

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            cancelTask("⏹ Остановлено кнопкой СТОП")
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            if (!receiverRegistered) {
                val f = IntentFilter(ACTION_STOP)
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(stopReceiver, f, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    registerReceiver(stopReceiver, f)
                }
                receiverRegistered = true
            }
        } catch (t: Throwable) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val p = event.packageName?.toString()
            if (p != null && p != packageName && p != "com.android.systemui") lastEventPkg = p
        }
    }

    override fun onInterrupt() {}

    // Кнопка громкости вниз — аппаратный стоп на время работы ИИ
    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && worker?.isAlive == true) {
            if (event.action == KeyEvent.ACTION_DOWN) cancelTask("⏹ Остановлено кнопкой громкости")
            return true
        }
        return false
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        runId.incrementAndGet()
        abortNet()
        worker?.interrupt()
        if (instance === this) instance = null
        if (receiverRegistered) {
            try {
                unregisterReceiver(stopReceiver)
            } catch (_: Throwable) {
            }
            receiverRegistered = false
        }
        stopHelpers(true)
    }

    private fun stopHelpers(includeStopButton: Boolean) {
        try {
            stopService(Intent(this, KeepAliveService::class.java))
        } catch (_: Throwable) {
        }
        if (includeStopButton) {
            try {
                stopService(Intent(this, StopService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    private fun abortNet() {
        Thread {
            Gemini.abort()
            GameBot.abortActive()
        }.start()
    }

    // ---------- управление задачей ----------

    private fun startWorker(body: (Int) -> Unit) {
        val id = runId.incrementAndGet() // делает недействительной любую старую задачу
        abortNet()
        worker?.interrupt()
        val t = Thread { body(id) }
        t.isDaemon = true
        t.setUncaughtExceptionHandler { _, e -> log(id, "❌ Сбой: ${e.message}") }
        worker = t
        t.start()
    }

    fun runTask(task: String) = startWorker { id -> agentLoop(task, id) }

    // Запуск игрового режима. Возвращает текст ошибки или null.
    fun beginGame(extra: String): String? {
        if (Build.VERSION.SDK_INT < 30) return "Игровой режим работает на Android 11 и новее"
        if (!Settings.canDrawOverlays(this)) return "Нужно разрешение «Поверх других окон» (кнопка СТОП)"
        try {
            File(filesDir, "stop.flag").delete()
            File(filesDir, "stop.ready").delete()
            startForegroundService(Intent(this, StopService::class.java))
            startForegroundService(Intent(this, KeepAliveService::class.java))
        } catch (e: Throwable) {
            return "Не удалось запустить кнопку СТОП: ${e.message}"
        }
        logs.clear()
        startWorker { id -> gameLoop(extra, id) }
        return null
    }

    fun cancelTask(msg: String) {
        runId.incrementAndGet()
        abortNet()
        worker?.interrupt()
        stopHelpers(true)
        logRaw(msg)
    }

    private fun isCancelled(id: Int) = id != runId.get() || File(filesDir, "stop.flag").exists()

    private fun log(id: Int, m: String) {
        if (id == runId.get()) logRaw(m)
    }

    private fun logRaw(m: String) {
        logs.add(m)
        while (logs.size > 40) logs.removeAt(0)
        ui.post { listener?.invoke() }
    }

    private fun toast(id: Int, m: String) {
        if (id != runId.get()) return
        ui.post {
            try {
                Toast.makeText(applicationContext, m, Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
            }
        }
    }

    private fun foregroundPkg(): String? {
        val p = try {
            rootInActiveWindow?.packageName?.toString()
        } catch (e: Throwable) {
            null
        }
        return p ?: lastEventPkg
    }

    // ---------- игровой режим ----------

    private fun gameLoop(extra: String, id: Int) {
        try {
            log(id, "🎮 Игровой режим")
            var waited = 0
            while (!File(filesDir, "stop.ready").exists()) {
                if (isCancelled(id)) throw CancellationException()
                if (waited >= 5000) {
                    log(id, "⚠ Кнопка СТОП не появилась — для безопасности остановлено")
                    return
                }
                Thread.sleep(100)
                waited += 100
            }
            val bot = GameBot(
                this,
                { isCancelled(id) },
                { m ->
                    log(id, m)
                    if (m.startsWith("⏹") || m.startsWith("⚠") || m.startsWith("⏱")) toast(id, m)
                },
                { foregroundPkg() }
            )
            bot.run(extra)
        } catch (e: CancellationException) {
        } catch (e: InterruptedException) {
        } catch (e: Throwable) {
            log(id, "❌ Ошибка: ${e.message}")
        } finally {
            if (id == runId.get()) stopHelpers(true)
        }
    }

    // ---------- главный цикл обычного режима ----------

    private fun agentLoop(task: String, id: Int) {
        val done = ArrayList<String>()
        try {
            log(id, "▶ $task")
            val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
            val agentModel = (prefs.getString("agent_model", "") ?: "").ifBlank { MainActivity.DEFAULT_AGENT_MODEL }
            val apps = installedApps().map { it.first }.sorted().take(120).joinToString(", ")
            var snap = snapshot()

            // Без кнопки СТОП на экране ИИ не работает
            var waited = 0
            while (!File(filesDir, "stop.ready").exists()) {
                if (isCancelled(id)) throw CancellationException()
                if (waited >= 5000) {
                    log(id, "⚠ Кнопка СТОП не появилась — для безопасности остановлено")
                    return
                }
                Thread.sleep(100)
                waited += 100
            }

            var showApps = true
            for (step in 1..MAX_STEPS) {
                if (isCancelled(id)) throw CancellationException()

                val sb = StringBuilder()
                sb.append("TASK: ").append(task).append("\n\n")
                if (done.isNotEmpty()) {
                    sb.append("DONE SO FAR:\n").append(done.takeLast(6).joinToString("\n")).append("\n\n")
                }
                if (showApps) sb.append("INSTALLED APPS: ").append(apps).append("\n\n")
                sb.append("SCREEN:\n").append(snap.text)
                showApps = false

                val contents = JSONArray().put(
                    JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", sb.toString())))
                )
                val reply = Gemini.generate(
                    this, contents, SYSTEM,
                    json = true, fast = true, model = agentModel,
                    cancelled = { isCancelled(id) }
                )
                if (isCancelled(id)) throw CancellationException()

                val j = try {
                    JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1))
                } catch (e: Exception) {
                    null
                }
                if (j == null) {
                    done.add("$step. (ответ не распознан — ответь одним JSON-объектом)")
                    continue
                }

                val action = j.optString("action")
                log(id, "• $step. ${describe(j)}")

                if (action == "done") {
                    val m = j.optString("message")
                    log(id, "✅ $m")
                    toast(id, "✅ $m")
                    return
                }
                if (action == "fail") {
                    val m = j.optString("message")
                    log(id, "⚠ $m")
                    toast(id, "⚠ $m")
                    return
                }

                if (isCancelled(id)) throw CancellationException()
                val before = snap.text.hashCode()
                var result = perform(j, snap)

                var next = when (action) {
                    "open_app" -> settle(900, 3500, id)
                    "wait" -> settle(1200, 3500, id)
                    "type" -> settle(500, 3000, id)
                    else -> settle(350, 2500, id)
                }

                // Клик «прошёл», но экран не изменился (так бывает в Telegram и YouTube) — делаем тап
                if (action == "click" && result == "нажато" && next.text.hashCode() == before) {
                    val node = snap.nodes[j.optInt("id", -1)]
                    if (node != null && !node.isCheckable && !node.isEditable &&
                        !isBlocked(currentPkg())
                    ) {
                        if (gestureTap(node)) {
                            result = "нажато, экран не изменился — сделан тап по центру элемента"
                            next = settle(350, 2500, id)
                        }
                    }
                }

                val c = JSONObject(j.toString())
                c.remove("thought")
                done.add("$step. $c -> $result")
                if (result.startsWith("приложение не найдено")) showApps = true
                snap = next
            }
            log(id, "⏱ Достигнут лимит в $MAX_STEPS шагов")
            toast(id, "⏱ Лимит шагов")
        } catch (e: CancellationException) {
        } catch (e: InterruptedException) {
        } catch (e: Throwable) {
            log(id, "❌ Ошибка: ${e.message}")
        } finally {
            if (id == runId.get()) stopHelpers(true)
        }
    }

    private fun describe(j: JSONObject): String = when (j.optString("action")) {
        "open_app" -> "открываю «${j.optString("app")}»"
        "click" -> "нажимаю элемент ${j.optInt("id")}"
        "tap" -> "тап по элементу ${j.optInt("id")}"
        "type" -> "ввожу «${j.optString("text")}»"
        "scroll" -> "прокручиваю ${j.optString("direction")}"
        "back" -> "назад"
        "home" -> "на рабочий стол"
        "wait" -> "жду"
        else -> j.optString("action")
    }

    // Ждём, пока экран перестанет меняться и наполнится (но не дольше maxMs)
    private fun settle(minMs: Long, maxMs: Long, id: Int): Snap {
        Thread.sleep(minMs)
        var snap = snapshot()
        var last = snap.text.hashCode()
        val deadline = System.currentTimeMillis() + (maxMs - minMs)
        while (System.currentTimeMillis() < deadline) {
            if (isCancelled(id)) throw CancellationException()
            Thread.sleep(200)
            val s = snapshot()
            val h = s.text.hashCode()
            snap = s
            if (h == last && s.nodes.size >= 3) break
            last = h
        }
        return snap
    }

    // ---------- экран ----------

    private fun isBlocked(pkg: String) = pkg == packageName || pkg in BLOCKED

    private fun currentPkg(): String = try {
        rootInActiveWindow?.packageName?.toString() ?: ""
    } catch (e: Throwable) {
        ""
    }

    private fun canClick(n: AccessibilityNodeInfo): Boolean {
        if (n.isClickable) return true
        return try {
            n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        } catch (e: Throwable) {
            false
        }
    }

    // Склеивает тексты внутри кликабельной карточки (видео, строка чата)
    private fun mergedLabel(node: AccessibilityNodeInfo): String? {
        val parts = ArrayList<String>()
        var clickableInside = false

        fun go(n: AccessibilityNodeInfo, d: Int) {
            if (d > 5 || parts.size >= 5) return
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                if (!c.isVisibleToUser) continue
                if (c.isClickable) clickableInside = true
                val t = c.text?.toString()?.trim().orEmpty()
                val ds = c.contentDescription?.toString()?.trim().orEmpty()
                val s = if (t.isNotEmpty()) t else ds
                if (s.isNotEmpty() && parts.size < 5) parts.add(s.take(45))
                go(c, d + 1)
            }
        }
        go(node, 0)
        if (clickableInside || parts.isEmpty()) return null
        return parts.joinToString(" | ")
    }

    private fun snapshot(): Snap {
        val nodes = HashMap<Int, AccessibilityNodeInfo>()
        val root = (try {
            rootInActiveWindow
        } catch (e: Throwable) {
            null
        }) ?: return Snap("Экран недоступен. Используй wait, home или open_app.", nodes)

        val pkg = root.packageName?.toString() ?: ""
        if (isBlocked(pkg)) {
            return Snap("Экран закрыт для ИИ (приложение $pkg). Используй back, home или open_app.", nodes)
        }
        val screenH = resources.displayMetrics.heightPixels
        val sb = StringBuilder("APP: $pkg\n")
        var n = 0
        var visited = 0

        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (n >= MAX_ELEMENTS || visited >= 500 || depth > 30) return
            visited++
            if (!node.isVisibleToUser) return
            val text = if (node.isPassword) "•••" else (node.text?.toString()?.take(70) ?: "")
            val desc = node.contentDescription?.toString()?.take(90) ?: ""
            val clickable = canClick(node)
            val own = text.isNotBlank() || desc.isNotBlank()

            var label = desc
            var merged = false
            if (clickable && !own && node.isEnabled) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.height() in 1..(screenH * 45 / 100)) {
                    val m = mergedLabel(node)
                    if (m != null) {
                        label = m
                        merged = true
                    }
                }
            }

            val interesting = clickable || node.isEditable || node.isScrollable || own || merged
            if (interesting) {
                n++
                nodes[n] = node
                val cls = node.className?.toString()?.substringAfterLast('.') ?: ""
                sb.append("[").append(n).append("] ").append(cls)
                if (text.isNotBlank()) sb.append(" \"").append(text).append("\"")
                if (label.isNotBlank()) {
                    sb.append(if (merged) " item=\"" else " desc=\"").append(label).append("\"")
                }
                if (clickable) sb.append(" click")
                if (node.isEditable) sb.append(" edit")
                if (node.isScrollable) sb.append(" scroll")
                sb.append("\n")
            }
            if (merged) return // содержимое карточки уже собрано в одну строку
            for (i in 0 until node.childCount) {
                if (n >= MAX_ELEMENTS) break
                val c = node.getChild(i) ?: continue
                walk(c, depth + 1)
            }
        }
        walk(root, 0)
        return Snap(sb.toString(), nodes)
    }

    // ---------- действия ----------

    private fun perform(j: JSONObject, snap: Snap): String {
        return try {
            val a = j.optString("action")
            if ((a == "click" || a == "tap" || a == "type" || a == "scroll") && isBlocked(currentPkg())) {
                return "экран закрыт для ИИ"
            }
            when (a) {
                "open_app" -> openApp(j.optString("app"))
                "click" -> {
                    val node = snap.nodes[j.optInt("id", -1)] ?: return "элемент с таким id не найден"
                    clickNode(node)
                }
                "tap" -> {
                    val node = snap.nodes[j.optInt("id", -1)] ?: return "элемент с таким id не найден"
                    if (node.packageName?.toString() == packageName) return "запрещено"
                    node.refresh()
                    if (gestureTap(node)) "тап выполнен" else "тап не удался"
                }
                "type" -> typeText(j, snap)
                "scroll" -> scroll(j.optString("direction"))
                "back" -> if (performGlobalAction(GLOBAL_ACTION_BACK)) "ok" else "не удалось"
                "home" -> if (performGlobalAction(GLOBAL_ACTION_HOME)) "ok" else "не удалось"
                "wait" -> {
                    Thread.sleep(800)
                    "ok"
                }
                else -> "неизвестное действие"
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            "ошибка: ${e.message}"
        }
    }

    private fun clickNode(node: AccessibilityNodeInfo): String {
        if (node.packageName?.toString() == packageName) return "запрещено"
        node.refresh()
        var n: AccessibilityNodeInfo? = node
        var hops = 0
        while (n != null && hops < 6) {
            if (n.isEnabled && canClick(n)) {
                if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "нажато"
                break
            }
            n = n.parent
            hops++
        }
        // обычный клик недоступен или не сработал — настоящий тап по центру элемента
        return if (gestureTap(node)) "нажато (тап по центру элемента)" else "не удалось нажать"
    }

    // Тап пальцем по центру элемента из списка экрана. Координаты выбирает код, не модель.
    private fun gestureTap(node: AccessibilityNodeInfo): Boolean {
        return try {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.isEmpty) return false
            val dm = resources.displayMetrics
            val x = r.exactCenterX().coerceIn(1f, dm.widthPixels - 1f)
            val y = r.exactCenterY().coerceIn(1f, dm.heightPixels - 1f)
            val path = Path()
            path.moveTo(x, y)
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
                .build()
            val latch = CountDownLatch(1)
            var ok = false
            val sent = dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok = true
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            }, null)
            if (!sent) return false
            latch.await(2, TimeUnit.SECONDS)
            ok
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Throwable) {
            false
        }
    }

    private fun typeText(j: JSONObject, snap: Snap): String {
        val text = j.optString("text")
        var target: AccessibilityNodeInfo? = snap.nodes[j.optInt("id", -1)]
        if (target == null || !target.isEditable) target = findEditable()
        if (target == null) return "поле ввода не найдено"
        if (target.isPassword) return "ввод в поле пароля запрещён"
        if (target.packageName?.toString() == packageName) return "запрещено"

        target.refresh()
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return "не удалось ввести текст"
        }
        if (j.optBoolean("submit", false)) {
            Thread.sleep(300)
            if (Build.VERSION.SDK_INT >= 30) {
                target.refresh()
                val ok = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                return if (ok) "текст введён и отправлен (Enter)"
                else "текст введён, Enter не сработал — нажми кнопку поиска через click"
            }
            return "текст введён, нажми кнопку поиска через click"
        }
        return "текст введён"
    }

    private fun scroll(direction: String): String {
        val root = rootInActiveWindow ?: return "нет экрана"
        val s = dfs(root) { it.isScrollable && it.isVisibleToUser } ?: return "нечего прокручивать"
        val act = if (direction == "up") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        return if (s.performAction(act)) "прокручено" else "не удалось прокрутить"
    }

    private fun findEditable(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        if (isBlocked(root.packageName?.toString() ?: "")) return null
        val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (f != null && f.isEditable) return f
        return dfs(root) { it.isEditable && it.isVisibleToUser }
    }

    private fun dfs(
        n: AccessibilityNodeInfo,
        depth: Int = 0,
        pred: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (depth > 30) return null
        if (pred(n)) return n
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            val r = dfs(c, depth + 1, pred)
            if (r != null) return r
        }
        return null
    }

    // ---------- приложения ----------

    private fun installedApps(): List<Pair<String, String>> {
        val pm = packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0)
            .map { Pair(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { !isBlocked(it.second) }
            .distinctBy { it.second }
    }

    private fun openApp(name: String): String {
        val q = name.trim().lowercase()
        if (q.isEmpty()) return "не указано имя приложения"
        val apps = installedApps()
        val m = apps.firstOrNull { it.first.lowercase() == q }
            ?: apps.firstOrNull {
                val l = it.first.lowercase()
                l.contains(q) || (l.length >= 3 && q.contains(l))
            }
            ?: return "приложение не найдено"
        val intent = packageManager.getLaunchIntentForPackage(m.second) ?: return "нельзя запустить"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            "запущено ${m.first}"
        } catch (e: Exception) {
            "ошибка запуска: ${e.message}"
        }
    }
}