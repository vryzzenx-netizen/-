package com.example.geminichat

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import android.view.Display
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.sqrt

class GameBot(
    private val svc: AccessibilityService,
    private val cancelled: () -> Boolean,
    private val log: (String) -> Unit,
    private val foreground: () -> String?
) {
    companion object {
        const val MAX_SESSION_MS = 15 * 60 * 1000L
        const val SLICE_MS = 220L
        const val MIN_CYCLE_MS = 900L
        const val MIN_CYCLE_DRIVE_MS = 300L
        const val MAX_HOLD_MS = 6000L
        const val IMG_MAX_SIDE = 720
        const val IMG_DRIVE_SIDE = 640
        const val FALLBACK_MODEL = "gemini-2.5-flash-lite"

        // Навигаторы и карты: в них игровой режим и автопилот не работают
        val NAV = setOf(
            "com.google.android.apps.maps",
            "com.google.android.apps.maps.go",
            "com.waze",
            "ru.yandex.yandexnavi",
            "ru.yandex.yandexmaps",
            "ru.dublgis.dgismobile",
            "com.here.app.maps",
            "net.osmand",
            "net.osmand.plus",
            "app.organicmaps",
            "com.sygic.aura"
        )

        @Volatile private var active: GameBot? = null

        fun current(): GameBot? = active

        fun abortActive() {
            try {
                active?.conn?.disconnect()
            } catch (_: Exception) {
            }
        }

        val SYSTEM = """
You play a mobile game for its owner by controlling the touchscreen. Each turn you get ONE screenshot.
The screenshot has a faint grid; the yellow labels show normalized coordinates: x from 0 (left) to 1 (right), y from 0 (top) to 1 (bottom). All coordinates you output use this system.
Reply with ONE JSON object and nothing else:
{"thought":"<max 8 words, Russian>",
 "layout":{"stick":{"x":0.15,"y":0.75,"r":0.09} or null,"buttons":{"fire":{"x":0.85,"y":0.7},"jump":{"x":0.9,"y":0.5}}},
 "move":{"dx":0.0,"dy":-1.0} or null,
 "hold":["fire"],
 "tap":["jump"],
 "tap_xy":[[0.5,0.8]],
 "swipe":{"from":[0.5,0.7],"to":[0.5,0.3],"ms":200} or null,
 "ms":2500,
 "stop":null}
Rules:
- layout: describe the on-screen controls you can see: the virtual joystick (center x,y and radius r as a fraction of screen WIDTH) and named buttons (fire, jump, gas, brake, left, right, ...). Send the full layout every turn; keep it the same if nothing changed. If the game has no virtual controls, use null and {}.
- move tilts the joystick: dx right is +, dy down is +, up is -1. null releases the joystick. The tilt is kept until your next reply.
- hold keeps named buttons pressed until your next reply (gas, shooting). tap presses named buttons once. tap_xy taps raw coordinates once (menus, Play, Continue, Next, Claim). swipe is one drag (swipe-controlled games, steering by swiping).
- ms: how long to keep your command if no newer reply arrives. You react only about once per 1-2 seconds, so choose stable commands and ms between 2000 and 4000.
- Driving: hold gas, steer with move dx (or left/right buttons) to stay on the road; go straight (dx 0) when the road is straight, use small corrections.
- Shooters: move toward the objective, hold fire when enemies are in view.
- Make progress: collect, dodge, advance, press Play/Continue/Next, restart after game over.
- Loading screens and cutscenes: move null, hold [], ms 1500; tap_xy only if a Skip button is visible.
- NEVER tap: buy, shop, store, offers, remove ads, subscribe, install, download, open store, update, rate, share, invite, login, anything with real money, permission or system dialogs, chats or messages. Do not watch rewarded ads. If such a screen blocks progress, or the game asks for a login or payment, answer with "stop":"<reason in Russian>".
- Ignore the red STOP button overlay; never tap it.
""".trimIndent()

        val SYSTEM_DRIVE = """
You are the AUTOPILOT of the player's car in a mobile driving GAME. You control the touchscreen. Each turn you get a screenshot and sometimes a second image: a zoomed crop of the minimap/GPS region you reported earlier.
The screenshot has a faint grid; the yellow labels show normalized coordinates: x from 0 (left) to 1 (right), y from 0 (top) to 1 (bottom). All coordinates you output use this system.
Reply with ONE compact JSON object and nothing else:
{"thought":"<max 6 words, Russian>",
 "layout":{"stick":{"x":0.2,"y":0.8,"r":0.1} or null,"buttons":{"gas":{"x":0.9,"y":0.8},"brake":{"x":0.8,"y":0.8},"left":{"x":0.1,"y":0.8},"right":{"x":0.25,"y":0.8}}},
 "map":{"x":0.02,"y":0.6,"w":0.3,"h":0.35},
 "move":{"dx":0.0,"dy":0.0} or null,
 "hold":["gas"],
 "tap_xy":[],
 "ms":1500,
 "stop":null}
Rules:
- layout: send it in your first reply and whenever the controls change; otherwise OMIT it (it is remembered). Steering control may be: a virtual joystick or steering-wheel area (put its center and radius in layout.stick, steer with move.dx from -1 left to +1 right, dy 0 unless the stick also controls speed); or left/right arrow buttons (name them left and right, steer with hold ["left"] or ["right"]). Gas and brake pedals are buttons named gas and brake. If the car accelerates by itself, do not hold gas.
- map: if you see a minimap, GPS or route panel, report its bounding box (x,y = top-left, w,h = size, all normalized) once, and again only if it moves. Otherwise omit it.
- Road: look at the road in the main view. Keep the car in its lane, near the center of the road, away from edges, walls, barriers, oncoming traffic and pedestrians. Straight road: dx 0 (no steering button). Gentle curve: |dx| 0.2-0.4. Sharp turn: |dx| 0.6-1.0 and release gas or brake first. Prefer a moderate, safe speed. Slow down near junctions and obstacles.
- Navigator: follow the colored route line or arrow on the minimap/GPS (often yellow, purple, blue or green). In most games the minimap is rotated so the car points UP: if the route turns right ahead, turn right at the next possible junction or turn; if it goes straight, go straight. If the map has north up, compare the car icon heading with the route. If a text or arrow instruction appears (for example turn left in 100 m), follow it. At the destination marker slow down and stop: move null, hold []. If no route is visible, stay on the main road and go straight at junctions.
- If a menu, dialog, pause screen or full-screen map is open, close it with its close or back button using tap_xy. Never open shops or offers.
- If the car is stuck, upside down or against a wall: reverse (often hold ["brake"]) while steering the opposite way; if there is a reset or respawn car button, tap it with tap_xy.
- Never press nitro, boost, handbrake or horn unless needed to avoid being stuck. Never hold gas and brake together.
- Your command stays active until your next reply. ms = how long to keep it if the next reply is late; use 1000-2000.
- NEVER tap: buy, shop, store, offers, remove ads, subscribe, install, download, update, rate, share, login, anything with real money, permission or system dialogs, chats or messages. If such a screen blocks progress, or the game wants a login or payment, answer "stop":"<reason in Russian>".
- This is for games only. If the screenshot is not a video game (a real camera, real navigation, the phone's own interface), answer "stop":"Это не игра".
- If steering is possible only by tilting the phone, answer "stop":"Руление только наклоном телефона — не поддерживается".
- Ignore the red STOP button overlay; never tap it.
""".trimIndent()
    }

    private class Cmd(
        val dx: Float?,
        val dy: Float?,
        val hold: List<String>,
        val taps: List<String>,
        val tapXY: List<Pair<Float, Float>>,
        val swipe: FloatArray?,
        val expiresAt: Long
    ) {
        @Volatile var consumed = false
    }

    private class Layout(
        val hasStick: Boolean,
        val sx: Float,
        val sy: Float,
        val sr: Float,
        val buttons: Map<String, Pair<Float, Float>>
    )

    private class Held(var stroke: GestureDescription.StrokeDescription, var x: Float, var y: Float)

    private class Shot(val b64: String, val map: String?)

    @Volatile private var cmd: Cmd? = null
    @Volatile private var layout: Layout? = null
    @Volatile private var mapBox: FloatArray? = null
    @Volatile private var autopilot = false
    @Volatile private var screenW = 0
    @Volatile private var screenH = 0
    @Volatile private var running = true
    @Volatile private var conn: HttpURLConnection? = null
    private val exec = Executors.newSingleThreadExecutor()
    private var noThinkingCfg = false

    fun setAutopilot(on: Boolean) {
        if (autopilot == on) return
        autopilot = on
        log(if (on) "🚗 Автопилот включён" else "🎮 Обычный игровой режим")
    }

    // ---------- главный цикл («мозг») ----------

    fun run(extra0: String) {
        var extra = extra0
        if (extra.startsWith("autopilot")) {
            autopilot = true
            extra = extra.removePrefix("autopilot").trim()
        }

        val ctx = svc.applicationContext
        val prefs = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val key = prefs.getString("key", "") ?: ""
        var model = (prefs.getString("game_model", "") ?: "").ifBlank {
            (prefs.getString("agent_model", "") ?: "").ifBlank { MainActivity.DEFAULT_AGENT_MODEL }
        }
        if (key.isBlank()) {
            log("⚠ Не указан API-ключ")
            return
        }
        if (Build.VERSION.SDK_INT < 30) {
            log("⚠ Игровой режим работает на Android 11 и новее")
            return
        }

        val locked = waitForGame(ctx) ?: return
        if (locked in NAV) {
            log("⚠ В навигаторах и картах игровой режим и автопилот не работают")
            return
        }
        val info = appInfo(ctx, locked)
        log(
            (if (autopilot) "🚗 Автопилот в «${info.first}»" else "🎮 Играю в «${info.first}»") +
                    ". Стоп: красная кнопка, «Мега, стоп» или громкость вниз"
        )
        if (!info.second) log("⚠ Система не считает это приложение игрой — будь внимателен")

        active = this
        val hands = Thread { hands() }
        hands.isDaemon = true
        hands.start()

        val started = System.currentTimeMillis()
        var fails = 0
        var lastLayout = "none"
        var lastCmd = "none"
        var rateNote = false
        try {
            while (!cancelled()) {
                val now0 = System.currentTimeMillis()
                if (now0 - started > MAX_SESSION_MS) {
                    log("⏱ Сеанс 15 минут закончился — остановлено")
                    break
                }
                val fg = foreground()
                if (fg == "com.android.systemui") {
                    cmd = null
                    Thread.sleep(400)
                    continue
                }
                if (fg != null && fg != locked) {
                    log("⏹ Открыто другое приложение — игровой режим остановлен")
                    break
                }

                val shot = screenshot()
                if (shot == null) {
                    fails++
                    if (fails >= 10) {
                        log("⚠ Не получается сделать скриншот (защищённый экран или сбой)")
                        break
                    }
                    Thread.sleep(400)
                    continue
                }

                val drive = autopilot
                val note = if (extra.isBlank()) "" else "OWNER NOTE: $extra\n"
                val prompt = if (drive) {
                    "MODE: AUTOPILOT (drive the player's car)\n$note" +
                            "GAME APP: ${info.first}\n" +
                            "PREVIOUS LAYOUT: $lastLayout\nLAST COMMAND: $lastCmd\n" +
                            (if (shot.map != null) "Image 2 = zoomed crop of the minimap/GPS region you reported.\n"
                            else "No minimap crop yet: if you see a minimap or GPS, report its box in \"map\".\n") +
                            "Image 1 = full screenshot (grid labels = normalized coordinates)."
                } else {
                    val goal = if (extra.isBlank()) "Play the game for the owner and make progress." else extra
                    "GOAL: $goal\nGAME APP: ${info.first}\n" +
                            "SESSION: ${(System.currentTimeMillis() - started) / 1000}s\n" +
                            "PREVIOUS LAYOUT: $lastLayout\nLAST COMMAND: $lastCmd\n" +
                            "Screenshot attached (grid labels = normalized coordinates)."
                }

                val reply: String
                try {
                    reply = ask(key, model, shot.b64, shot.map, prompt)
                } catch (e: Exception) {
                    if (cancelled()) break
                    val msg = e.message ?: ""
                    fails++
                    if (msg.contains("HTTP 404") && model != FALLBACK_MODEL) {
                        model = FALLBACK_MODEL
                        log("↪ Модель недоступна, перехожу на $FALLBACK_MODEL")
                        continue
                    }
                    if (msg.contains("HTTP 401") || msg.contains("HTTP 403") || msg.contains("API key")) {
                        log("⚠ Проблема с API-ключом: $msg")
                        break
                    }
                    if (fails >= 12) {
                        log("⚠ Слишком много ошибок: $msg")
                        break
                    }
                    if (msg.contains("429")) {
                        if (!rateNote) {
                            log("⏳ Лимит запросов Google — замедляюсь")
                            rateNote = true
                        }
                        Thread.sleep(4000)
                    } else {
                        Thread.sleep(1500)
                    }
                    continue
                }
                fails = 0
                if (cancelled()) break

                val j = parse(reply)
                if (j == null) {
                    Thread.sleep(200)
                    continue
                }
                val st = j.optString("stop", "")
                if (st.isNotBlank() && st != "null") {
                    cmd = null
                    log("⚠ $st")
                    break
                }

                val lay = readLayout(j)
                if (lay != null) {
                    layout = lay
                    lastLayout = j.optJSONObject("layout")?.toString() ?: lastLayout
                }
                val mo = j.optJSONObject("map")
                if (drive && mo != null) {
                    mapBox = floatArrayOf(
                        mo.optDouble("x", 0.0).toFloat(),
                        mo.optDouble("y", 0.0).toFloat(),
                        mo.optDouble("w", 0.3).toFloat(),
                        mo.optDouble("h", 0.3).toFloat()
                    )
                }
                val c = readCmd(j)
                cmd = c
                lastCmd = cmdText(c)
                log("• ${j.optString("thought")} → $lastCmd")

                val minCycle = if (autopilot) MIN_CYCLE_DRIVE_MS else MIN_CYCLE_MS
                val spent = System.currentTimeMillis() - now0
                if (spent < minCycle) Thread.sleep(minCycle - spent)
            }
        } finally {
            running = false
            cmd = null
            if (active === this) active = null
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
            try {
                hands.join(3000)
            } catch (_: Exception) {
            }
            exec.shutdownNow()
        }
    }

    private fun waitForGame(ctx: Context): String? {
        val home = try {
            ctx.packageManager
                .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                ?.activityInfo?.packageName
        } catch (e: Throwable) {
            null
        }
        val deadline = System.currentTimeMillis() + 20000
        var told = false
        while (!cancelled()) {
            val p = foreground()
            if (p != null && p != ctx.packageName && p != home &&
                p != "com.android.systemui" && p !in AgentService.BLOCKED
            ) return p
            if (!told) {
                log("📱 Открой игру — я начну сам (жду 20 секунд)")
                told = true
            }
            if (System.currentTimeMillis() > deadline) {
                log("⚠ Игра не открыта — игровой режим выключен")
                return null
            }
            Thread.sleep(300)
        }
        return null
    }

    private fun appInfo(ctx: Context, pkg: String): Pair<String, Boolean> {
        return try {
            val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
            Pair(
                ctx.packageManager.getApplicationLabel(ai).toString(),
                ai.category == ApplicationInfo.CATEGORY_GAME
            )
        } catch (e: Throwable) {
            Pair(pkg, false)
        }
    }

    // ---------- скриншот (+ увеличенная миникарта в автопилоте) ----------

    private fun screenshot(): Shot? {
        if (Build.VERSION.SDK_INT < 30) return null
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<AccessibilityService.ScreenshotResult>(1)
        try {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY, exec,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        holder[0] = result
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                })
        } catch (e: Throwable) {
            return null
        }
        if (!latch.await(3, TimeUnit.SECONDS)) return null
        val r = holder[0] ?: return null
        val buf = r.hardwareBuffer
        try {
            val hw = Bitmap.wrapHardwareBuffer(buf, r.colorSpace) ?: return null
            val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
            hw.recycle()
            if (soft == null) return null

            val w = soft.width
            val h = soft.height
            val drive = autopilot
            val maxSide = if (drive) IMG_DRIVE_SIDE else IMG_MAX_SIDE
            val sc = maxSide.toFloat() / max(w, h)
            val nw = if (sc < 1f) max(64, (w * sc).toInt()) else w
            val nh = if (sc < 1f) max(64, (h * sc).toInt()) else h

            val out = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            cv.drawBitmap(soft, null, Rect(0, 0, nw, nh), Paint(Paint.FILTER_BITMAP_FLAG))

            // увеличенная вырезка миникарты из исходного кадра (в хорошем разрешении)
            var mapB64: String? = null
            val mb = mapBox
            if (drive && mb != null) {
                try {
                    val x0 = (mb[0].coerceIn(0f, 0.95f) * w).toInt()
                    val y0 = (mb[1].coerceIn(0f, 0.95f) * h).toInt()
                    val cw = (mb[2].coerceIn(0.05f, 1f) * w).toInt().coerceAtMost(w - x0)
                    val ch = (mb[3].coerceIn(0.05f, 1f) * h).toInt().coerceAtMost(h - y0)
                    if (cw >= 24 && ch >= 24) {
                        val crop = Bitmap.createBitmap(soft, x0, y0, cw, ch)
                        val k = 384f / max(cw, ch)
                        val sized = if (k < 1f) {
                            Bitmap.createScaledBitmap(crop, max(32, (cw * k).toInt()), max(32, (ch * k).toInt()), true)
                        } else crop
                        val bm = ByteArrayOutputStream()
                        sized.compress(Bitmap.CompressFormat.JPEG, 72, bm)
                        mapB64 = Base64.encodeToString(bm.toByteArray(), Base64.NO_WRAP)
                        if (sized !== crop) sized.recycle()
                        if (crop !== soft) crop.recycle()
                    }
                } catch (e: Throwable) {
                    mapB64 = null
                }
            }
            soft.recycle()

            val gp = Paint()
            gp.color = Color.argb(70, 255, 255, 255)
            gp.strokeWidth = 1f
            val tp = Paint(Paint.ANTI_ALIAS_FLAG)
            tp.color = Color.argb(210, 255, 235, 0)
            tp.textSize = max(10f, nh * 0.03f)
            for (i in 1..9) {
                val fx = nw * i / 10f
                val fy = nh * i / 10f
                cv.drawLine(fx, 0f, fx, nh.toFloat(), gp)
                cv.drawLine(0f, fy, nw.toFloat(), fy, gp)
                cv.drawText("0.$i", fx + 2f, tp.textSize, tp)
                cv.drawText("0.$i", 2f, fy - 2f, tp)
            }

            val bos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, if (drive) 60 else 65, bos)
            out.recycle()
            screenW = w
            screenH = h
            return Shot(Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP), mapB64)
        } finally {
            buf.close()
        }
    }

    // ---------- запрос к Gemini ----------

    private fun ask(key: String, model: String, b64: String, map: String?, prompt: String): String {
        val drive = autopilot
        val gc = JSONObject()
            .put("responseMimeType", "application/json")
            .put("maxOutputTokens", if (drive) 320 else 600)
        if (!noThinkingCfg) {
            val tc = JSONObject()
            if (model.contains("gemini-3")) tc.put("thinkingLevel", "minimal")
            else tc.put("thinkingBudget", 0)
            gc.put("thinkingConfig", tc)
        }
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inline_data",
                JSONObject().put("mime_type", "image/jpeg").put("data", b64)))
        if (map != null) {
            parts.put(JSONObject().put("inline_data",
                JSONObject().put("mime_type", "image/jpeg").put("data", map)))
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", if (drive) SYSTEM_DRIVE else SYSTEM))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", gc)

        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .openConnection() as HttpURLConnection
        conn = c
        try {
            c.requestMethod = "POST"
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.connectTimeout = if (drive) 5000 else 6000
            c.readTimeout = if (drive) 10000 else 12000
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(resp).getJSONObject("error").getString("message")
                } catch (e: Exception) {
                    resp.take(160)
                }
                if (code == 400 && !noThinkingCfg) {
                    noThinkingCfg = true
                    return ask(key, model, b64, map, prompt)
                }
                throw Exception("HTTP $code: $msg")
            }
            return extract(resp)
        } finally {
            if (conn === c) conn = null
            try {
                c.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun extract(resp: String): String {
        val cands = JSONObject(resp).optJSONArray("candidates")
        if (cands == null || cands.length() == 0) return ""
        val parts = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text", ""))
        return sb.toString()
    }

    private fun parse(reply: String): JSONObject? = try {
        JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1))
    } catch (e: Exception) {
        null
    }

    private fun strList(a: JSONArray?): List<String> {
        val out = ArrayList<String>()
        if (a == null) return out
        for (i in 0 until a.length()) {
            val s = a.optString(i, "")
            if (s.isNotBlank() && s != "null") out.add(s)
        }
        return out
    }

    private fun readLayout(j: JSONObject): Layout? {
        val l = j.optJSONObject("layout") ?: return null
        val st = l.optJSONObject("stick")
        val btns = HashMap<String, Pair<Float, Float>>()
        val bo = l.optJSONObject("buttons")
        if (bo != null) {
            val ks = bo.keys()
            while (ks.hasNext()) {
                val k = ks.next()
                val o = bo.optJSONObject(k) ?: continue
                btns[k.lowercase()] = Pair(o.optDouble("x", -1.0).toFloat(), o.optDouble("y", -1.0).toFloat())
            }
        }
        return Layout(
            st != null,
            st?.optDouble("x", 0.0)?.toFloat() ?: 0f,
            st?.optDouble("y", 0.0)?.toFloat() ?: 0f,
            st?.optDouble("r", 0.08)?.toFloat() ?: 0.08f,
            btns
        )
    }

    private fun readCmd(j: JSONObject): Cmd {
        val mv = j.optJSONObject("move")
        val dx = if (mv != null) mv.optDouble("dx", 0.0).toFloat().coerceIn(-1f, 1f) else null
        val dy = if (mv != null) mv.optDouble("dy", 0.0).toFloat().coerceIn(-1f, 1f) else null
        val txy = ArrayList<Pair<Float, Float>>()
        val ta = j.optJSONArray("tap_xy")
        if (ta != null) {
            for (i in 0 until ta.length()) {
                val p = ta.optJSONArray(i) ?: continue
                if (p.length() >= 2) txy.add(Pair(p.optDouble(0, 0.5).toFloat(), p.optDouble(1, 0.5).toFloat()))
            }
        }
        var swipe: FloatArray? = null
        val so = j.optJSONObject("swipe")
        if (so != null) {
            val f = so.optJSONArray("from")
            val t = so.optJSONArray("to")
            if (f != null && t != null && f.length() >= 2 && t.length() >= 2) {
                swipe = floatArrayOf(
                    f.optDouble(0, 0.5).toFloat(), f.optDouble(1, 0.5).toFloat(),
                    t.optDouble(0, 0.5).toFloat(), t.optDouble(1, 0.5).toFloat(),
                    so.optDouble("ms", 200.0).toFloat().coerceIn(80f, 700f)
                )
            }
        }
        val drive = autopilot
        val cap = if (drive) 3000L else MAX_HOLD_MS
        val ms = j.optLong("ms", if (drive) 1500L else 2500L).coerceIn(500L, cap)
        return Cmd(
            dx, dy,
            strList(j.optJSONArray("hold")), strList(j.optJSONArray("tap")),
            txy, swipe, System.currentTimeMillis() + ms
        )
    }

    private fun cmdText(c: Cmd): String {
        val sb = StringBuilder()
        if (c.dx != null && c.dy != null) sb.append("move(").append(c.dx).append(",").append(c.dy).append(") ")
        if (c.hold.isNotEmpty()) sb.append("hold=").append(c.hold).append(' ')
        if (c.taps.isNotEmpty()) sb.append("tap=").append(c.taps).append(' ')
        if (c.tapXY.isNotEmpty()) sb.append("tap_xy=").append(c.tapXY.size).append(' ')
        if (c.swipe != null) sb.append("swipe ")
        if (sb.isEmpty()) sb.append("пауза")
        return sb.toString().trim()
    }

    // ---------- «руки»: непрерывное удержание пальцев ----------

    private fun pos(v: Float, size: Float): Float = (v.coerceIn(0f, 1f) * size).coerceIn(1f, size - 1f)

    private fun tapStroke(x: Float, y: Float): GestureDescription.StrokeDescription {
        val p = Path()
        p.moveTo(x, y)
        return GestureDescription.StrokeDescription(p, 0, 50, false)
    }

    private fun liftStroke(h: Held): GestureDescription.StrokeDescription {
        val p = Path()
        p.moveTo(h.x, h.y)
        return h.stroke.continueStroke(p, 0, 10, false)
    }

    private fun dispatchAndWait(strokes: List<GestureDescription.StrokeDescription>, slice: Long): Boolean {
        val b = GestureDescription.Builder()
        for (s in strokes) b.addStroke(s)
        val latch = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        val sent = svc.dispatchGesture(
            b.build(),
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok.set(true)
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            },
            null
        )
        if (!sent) return false
        latch.await(slice + 1500, TimeUnit.MILLISECONDS)
        return ok.get()
    }

    private fun hands() {
        var stick: Held? = null
        val holds = HashMap<String, Held>()
        try {
            while (running && !cancelled()) {
                try {
                    val c = cmd
                    val lay = layout
                    val w = screenW
                    val h = screenH
                    val fw = w.toFloat()
                    val fh = h.toFloat()
                    val cc = if (c != null && w > 0 && h > 0 && System.currentTimeMillis() < c.expiresAt) c else null

                    val sw = if (cc != null && !cc.consumed) cc.swipe else null
                    var slice = SLICE_MS
                    if (sw != null) slice = max(SLICE_MS, sw[4].toLong())

                    val strokes = ArrayList<GestureDescription.StrokeDescription>()

                    // --- джойстик / руль ---
                    var wantStick = false
                    var cx = 0f
                    var cy = 0f
                    var tx = 0f
                    var ty = 0f
                    if (cc != null && lay != null && lay.hasStick) {
                        val rx = cc.dx
                        val ry = cc.dy
                        if (rx != null && ry != null) {
                            var dx = rx
                            var dy = ry
                            val len = sqrt(dx * dx + dy * dy)
                            if (len > 1f) {
                                dx /= len
                                dy /= len
                            }
                            val rad = lay.sr.coerceIn(0.02f, 0.3f) * fw * 0.85f
                            cx = pos(lay.sx, fw)
                            cy = pos(lay.sy, fh)
                            tx = (cx + dx * rad).coerceIn(1f, fw - 1f)
                            ty = (cy + dy * rad).coerceIn(1f, fh - 1f)
                            wantStick = true
                        }
                    }
                    val sh = stick
                    if (wantStick) {
                        if (sh == null) {
                            val p = Path()
                            p.moveTo(cx, cy)
                            p.lineTo(tx, ty)
                            val s = GestureDescription.StrokeDescription(p, 0, slice, true)
                            stick = Held(s, tx, ty)
                            strokes.add(s)
                        } else {
                            val p = Path()
                            p.moveTo(sh.x, sh.y)
                            p.lineTo(tx, ty)
                            val s = sh.stroke.continueStroke(p, 0, slice, true)
                            sh.stroke = s
                            sh.x = tx
                            sh.y = ty
                            strokes.add(s)
                        }
                    } else if (sh != null) {
                        strokes.add(liftStroke(sh))
                        stick = null
                    }

                    // --- удерживаемые кнопки ---
                    val wanted = HashMap<String, Pair<Float, Float>>()
                    if (cc != null && lay != null) {
                        for (name in cc.hold) {
                            val b = lay.buttons[name.lowercase()] ?: continue
                            wanted[name.lowercase()] = Pair(pos(b.first, fw), pos(b.second, fh))
                        }
                    }
                    for ((name, pt) in wanted) {
                        val hh = holds[name]
                        if (hh == null) {
                            val p = Path()
                            p.moveTo(pt.first, pt.second)
                            val s = GestureDescription.StrokeDescription(p, 0, slice, true)
                            holds[name] = Held(s, pt.first, pt.second)
                            strokes.add(s)
                        } else {
                            val p = Path()
                            p.moveTo(hh.x, hh.y)
                            val s = hh.stroke.continueStroke(p, 0, slice, true)
                            hh.stroke = s
                            strokes.add(s)
                        }
                    }
                    val iter = holds.entries.iterator()
                    while (iter.hasNext()) {
                        val e = iter.next()
                        if (!wanted.containsKey(e.key)) {
                            strokes.add(liftStroke(e.value))
                            iter.remove()
                        }
                    }

                    // --- одиночные нажатия и свайп ---
                    if (cc != null && !cc.consumed) {
                        cc.consumed = true
                        for (name in cc.taps) {
                            val b = lay?.buttons?.get(name.lowercase()) ?: continue
                            strokes.add(tapStroke(pos(b.first, fw), pos(b.second, fh)))
                        }
                        for (xy in cc.tapXY) {
                            strokes.add(tapStroke(pos(xy.first, fw), pos(xy.second, fh)))
                        }
                        if (sw != null) {
                            val p = Path()
                            p.moveTo(pos(sw[0], fw), pos(sw[1], fh))
                            p.lineTo(pos(sw[2], fw), pos(sw[3], fh))
                            strokes.add(GestureDescription.StrokeDescription(p, 0, max(50L, sw[4].toLong()), false))
                        }
                    }

                    if (strokes.isEmpty()) {
                        Thread.sleep(60)
                        continue
                    }
                    val list = if (strokes.size > 10) strokes.subList(0, 10) else strokes
                    val ok = dispatchAndWait(list, slice)
                    if (!ok) {
                        // состояние пальцев неизвестно — начинаем заново
                        stick = null
                        holds.clear()
                        Thread.sleep(80)
                    }
                } catch (e: IllegalArgumentException) {
                    stick = null
                    holds.clear()
                    Thread.sleep(100)
                }
            }
        } catch (e: InterruptedException) {
        } catch (e: Throwable) {
        } finally {
            // обязательно отпускаем все пальцы
            try {
                val lifts = ArrayList<GestureDescription.StrokeDescription>()
                val s = stick
                if (s != null) lifts.add(liftStroke(s))
                for (hh in holds.values) lifts.add(liftStroke(hh))
                if (lifts.isNotEmpty()) dispatchAndWait(lifts.take(10), 10)
            } catch (_: Throwable) {
            }
        }
    }
}