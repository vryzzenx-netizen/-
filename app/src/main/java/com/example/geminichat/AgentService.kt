package com.example.geminichat

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList

class AgentService : AccessibilityService() {

    companion object {
        @Volatile var instance: AgentService? = null
        val logs = CopyOnWriteArrayList<String>()
        @Volatile var listener: (() -> Unit)? = null

        const val ACTION_STOP = "com.example.geminichat.STOP"
        const val MAX_STEPS = 15

        // Сюда ИИ не заходит. Можно дополнять.
        val BLOCKED = setOf(
            "com.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller"
        )

        val SYSTEM = """
You are an agent that controls an Android phone through the accessibility API on behalf of its owner.
Each turn you receive: TASK, ACTIONS ALREADY DONE, INSTALLED APPS, CURRENT SCREEN (numbered elements).
Reply with ONE JSON object and nothing else. Fields: "thought" (short reasoning in Russian) and "action".
Actions:
{"action":"open_app","app":"<name from INSTALLED APPS>"}
{"action":"click","id":<number from CURRENT SCREEN>}
{"action":"type","id":<number of input field, optional>,"text":"...","submit":true or false}
{"action":"scroll","direction":"down" or "up"}
{"action":"back"}  {"action":"home"}  {"action":"wait"}
{"action":"done","message":"<short result in Russian>"}
{"action":"fail","message":"<why, in Russian>"}
Rules:
- Exactly one action per turn. Use only ids that exist in the CURRENT SCREEN.
- To search, type the query with submit=true. If Enter did not work, click the search button.
- If an app did not open, use home and click its icon, or try again.
- Check the screen to make sure progress happened before saying done.
- Never enter or read passwords or card numbers. Never confirm payments, purchases, money transfers, deletions, or sending messages unless the TASK explicitly asks for exactly that. Otherwise answer fail and explain.
- If the same action fails twice, try a different way. If impossible, answer fail.
- Screens marked as blocked are not available to you: use back, home or open_app.
""".trimIndent()
    }

    private class Snap(val text: String, val nodes: HashMap<Int, AccessibilityNodeInfo>)

    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    @Volatile private var worker: Thread? = null

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            cancelTask("⏹ Остановлено кнопкой СТОП")
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val f = IntentFilter(ACTION_STOP)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stopReceiver, f, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(stopReceiver, f)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        cancelled = true
        worker?.interrupt()
        instance = null
        try {
            unregisterReceiver(stopReceiver)
        } catch (_: Exception) {
        }
    }

    // ---------- управление задачей ----------

    fun runTask(task: String) {
        if (worker?.isAlive == true) {
            log("Уже выполняется другая задача")
            return
        }
        cancelled = false
        worker = Thread { agentLoop(task) }.apply { start() }
    }

    fun cancelTask(msg: String) {
        cancelled = true
        worker?.interrupt()
        log(msg)
    }

    private fun isCancelled() = cancelled || File(filesDir, "stop.flag").exists()

    private fun log(m: String) {
        logs.add(m)
        ui.post { listener?.invoke() }
    }

    // ---------- главный цикл ----------

    private fun agentLoop(task: String) {
        val done = ArrayList<String>()
        try {
            log("▶ Задача: $task")
            val apps = installedApps().map { it.first }.sorted().take(150).joinToString(", ")
            Thread.sleep(500)
            for (step in 1..MAX_STEPS) {
                if (isCancelled()) throw CancellationException()
                val snap = snapshot()
                val recent = done.takeLast(10)
                val prompt = "TASK: $task\n\n" +
                        "ACTIONS ALREADY DONE:\n" + (if (recent.isEmpty()) "(none)" else recent.joinToString("\n")) + "\n\n" +
                        "INSTALLED APPS: $apps\n\n" +
                        "CURRENT SCREEN:\n" + snap.text

                val contents = JSONArray().put(
                    JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
                val reply = Gemini.generate(this, contents, SYSTEM, true) { isCancelled() }
                if (isCancelled()) throw CancellationException()

                val j = try {
                    JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1))
                } catch (e: Exception) {
                    done.add("$step. (ответ модели не распознан)")
                    continue
                }
                val action = j.optString("action")
                log("Шаг $step: ${j.optString("thought")} → $action")

                if (action == "done") {
                    log("✅ " + j.optString("message"))
                    return
                }
                if (action == "fail") {
                    log("⚠ " + j.optString("message"))
                    return
                }

                if (isCancelled()) throw CancellationException()
                val result = perform(j, snap)
                done.add("$step. ${j.toString().take(150)} → $result")
                Thread.sleep(if (action == "open_app") 2200 else 1200)
            }
            log("⏱ Достигнут лимит в $MAX_STEPS шагов")
        } catch (e: CancellationException) {
            if (!cancelled) log("⏹ Остановлено")
        } catch (e: InterruptedException) {
            if (!cancelled) log("⏹ Остановлено")
        } catch (e: Exception) {
            log("❌ Ошибка: ${e.message}")
        } finally {
            stopService(Intent(this, StopService::class.java))
        }
    }

    // ---------- экран ----------

    private fun isBlocked(pkg: String) = pkg == packageName || pkg in BLOCKED

    private fun currentPkg() = rootInActiveWindow?.packageName?.toString() ?: ""

    private fun snapshot(): Snap {
        val nodes = HashMap<Int, AccessibilityNodeInfo>()
        val root = rootInActiveWindow ?: return Snap("Экран недоступен. Попробуй wait или home.", nodes)
        val pkg = root.packageName?.toString() ?: ""
        if (isBlocked(pkg)) {
            return Snap("Экран закрыт для ИИ (приложение $pkg). Используй back, home или open_app.", nodes)
        }
        val sb = StringBuilder("Приложение на экране: $pkg\n")
        var n = 0

        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (n >= 90 || depth > 40) return
            if (!node.isVisibleToUser) return
            val text = if (node.isPassword) "•••" else (node.text?.toString()?.take(60) ?: "")
            val desc = node.contentDescription?.toString()?.take(60) ?: ""
            val interesting = node.isClickable || node.isEditable || node.isScrollable ||
                    text.isNotBlank() || desc.isNotBlank()
            if (interesting) {
                n++
                nodes[n] = node
                val cls = node.className?.toString()?.substringAfterLast('.') ?: ""
                sb.append("[").append(n).append("] ").append(cls)
                if (text.isNotBlank()) sb.append(" \"").append(text).append("\"")
                if (desc.isNotBlank()) sb.append(" desc=\"").append(desc).append("\"")
                if (node.isClickable) sb.append(" click")
                if (node.isEditable) sb.append(" edit")
                if (node.isScrollable) sb.append(" scroll")
                sb.append("\n")
            }
            for (i in 0 until node.childCount) {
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
            if ((a == "click" || a == "type" || a == "scroll") && isBlocked(currentPkg())) {
                return "экран закрыт для ИИ"
            }
            when (a) {
                "open_app" -> openApp(j.optString("app"))
                "click" -> {
                    val node = snap.nodes[j.optInt("id", -1)] ?: return "элемент с таким id не найден"
                    clickNode(node)
                }
                "type" -> typeText(j, snap)
                "scroll" -> scroll(j.optString("direction"))
                "back" -> if (performGlobalAction(GLOBAL_ACTION_BACK)) "ok" else "не удалось"
                "home" -> if (performGlobalAction(GLOBAL_ACTION_HOME)) "ok" else "не удалось"
                "wait" -> {
                    Thread.sleep(2000)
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
            if (n.isClickable && n.isEnabled) {
                return if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "нажато" else "нажатие не сработало"
            }
            n = n.parent
            hops++
        }
        return "элемент не кликабельный"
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
            Thread.sleep(400)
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
        if (depth > 40) return null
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