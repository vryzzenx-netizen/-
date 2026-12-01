package com.example.geminichat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.math.abs

// Работает в отдельном процессе (:stop). ИИ до этой кнопки добраться не может.
class StopService : Service() {

    private var wm: WindowManager? = null
    private var button: TextView? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onCreate() {
        super.onCreate()
        Fonts.init(this)
        startAsForeground()
        showButton()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("stop", "Кнопка СТОП", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "stop")
            .setContentTitle("ИИ управляет телефоном")
            .setContentText("Красная кнопка СТОП на экране останавливает всё")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
    }

    private fun showButton() {
        if (!Settings.canDrawOverlays(this)) {
            failStop()
            return
        }
        val manager = getSystemService(WINDOW_SERVICE) as WindowManager
        wm = manager

        val tv = TextView(this).apply {
            text = "⏹ СТОП"
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = Fonts.bold
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#FF5C7A"), Color.parseColor("#D32F2F"))
            ).apply { cornerRadius = dp(28).toFloat() }
            // Скрыта от служб доступности — ИИ её "не видит"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = resources.displayMetrics.widthPixels - dp(150)
        lp.y = dp(140)

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val mx = (e.rawX - downX).toInt()
                    val my = (e.rawY - downY).toInt()
                    if (abs(mx) > dp(8) || abs(my) > dp(8)) moved = true
                    if (moved) {
                        lp.x = startX + mx
                        lp.y = startY + my
                        manager.updateViewLayout(tv, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) stopAll()
                    true
                }
                else -> false
            }
        }

        try {
            manager.addView(tv, lp)
            button = tv
            // Метка: кнопка на экране. Без неё ИИ не начнёт работу.
            File(filesDir, "stop.ready").writeText("1")
        } catch (e: Exception) {
            failStop()
        }
    }

    private fun failStop() {
        try {
            File(filesDir, "stop.flag").writeText("1")
        } catch (_: Exception) {
        }
        sendBroadcast(Intent(AgentService.ACTION_STOP).setPackage(packageName))
        stopSelf()
    }

    private fun stopAll() {
        try {
            File(filesDir, "stop.flag").writeText("1")
        } catch (_: Exception) {
        }
        sendBroadcast(Intent(AgentService.ACTION_STOP).setPackage(packageName))
        try {
            stopService(Intent(this, KeepAliveService::class.java))
        } catch (_: Exception) {
        }
        Toast.makeText(this, "⏹ ИИ остановлен", Toast.LENGTH_SHORT).show()
        stopSelf()
    }

    override fun onDestroy() {
        try {
            button?.let { wm?.removeView(it) }
        } catch (_: Exception) {
        }
        button = null
        try {
            File(filesDir, "stop.ready").delete()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}