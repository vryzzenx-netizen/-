package com.example.geminichat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast

// Слушает: «Привет Мега» (игровой режим), «Включи автопилот» (автопилот),
// «Мега, стоп» / «Выключи автопилот» (полная остановка).
class WakeService : Service() {

    companion object {
        @Volatile var running = false
        private val WAKE = Regex("""привет\s*(?:м[еэ]г[аоуиы]|mega)""")
        private val AUTO = Regex("""(?:включ|запуст|активир|вруби|давай)[а-я]*\s*(?:м[еэ]г[аоуиы]\s*)?авто\s*пилот|(?:м[еэ]г[аоуиы]|mega)\s*авто\s*пилот""")
        private val STOP = Regex("""(?:м[еэ]г[аоуиы]|mega)\s*(?:стоп|хватит|остановись)|(?:стоп|хватит)\s*(?:м[еэ]г[аоуиы]|mega)|(?:выключ|отключ|останов|прекрати)[а-я]*\s*авто\s*пилот|авто\s*пилот\s*(?:стоп|выкл[а-я]*|отмена)""")
    }

    private val handler = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null
    private var alive = false
    private var useOnDevice = true
    private var lastTrigger = 0L
    private val restart = Runnable { listen() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onCreate() {
        super.onCreate()
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel("wake", "Голосовая активация", NotificationManager.IMPORTANCE_LOW)
            )
            val n = Notification.Builder(this, "wake")
                .setContentTitle("Mega слушает «Привет Мега» и «Включи автопилот»")
                .setContentText("Микрофон включён. Выключается переключателем в приложении")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(3, n)
            }
        } catch (t: Throwable) {
            Toast.makeText(this, "Не удалось включить микрофон: ${t.message}", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        alive = true
        running = true
        listen()
    }

    private fun createRecognizer(): SpeechRecognizer? {
        return try {
            if (Build.VERSION.SDK_INT >= 33 && useOnDevice &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
            ) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } else if (SpeechRecognizer.isRecognitionAvailable(this)) {
                SpeechRecognizer.createSpeechRecognizer(this)
            } else {
                null
            }
        } catch (t: Throwable) {
            null
        }
    }

    private fun listen() {
        if (!alive) return
        if (rec == null) {
            rec = createRecognizer()
            rec?.setRecognitionListener(listener)
        }
        val r = rec
        if (r == null) {
            Toast.makeText(this, "На телефоне нет распознавания речи", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        try {
            r.startListening(i)
        } catch (t: Throwable) {
            restartLater(1500)
        }
    }

    private fun restartLater(ms: Long) {
        handler.removeCallbacks(restart)
        if (alive) handler.postDelayed(restart, ms)
    }

    private fun norm(s: String): String =
        s.lowercase().replace('ё', 'е').replace(Regex("[^а-яa-z0-9]"), " ").replace(Regex(" +"), " ").trim()

    private fun handle(b: Bundle?): Boolean {
        val list = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return false
        for (raw in list) {
            val t = norm(raw)
            if (STOP.containsMatchIn(t)) {
                onStopWord()
                return true
            }
            if (AUTO.containsMatchIn(t)) {
                return onAutopilot()
            }
            val m = WAKE.find(t)
            if (m != null) {
                val rest = if (m.range.last + 1 <= t.length) t.substring(m.range.last + 1).trim() else ""
                return onWake(rest)
            }
        }
        return false
    }

    private fun onStopWord() {
        rec?.cancel()
        AgentService.instance?.cancelTask("⏹ Остановлено голосом")
        restartLater(1200)
    }

    private fun onAutopilot(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastTrigger < 4000) return false
        lastTrigger = now
        rec?.cancel()
        val bot = GameBot.current()
        val err: String? = if (bot != null) {
            bot.setAutopilot(true)
            null
        } else {
            val svc = AgentService.instance
            if (svc == null) "Включи «Специальные возможности» для Mega" else svc.beginGame("autopilot")
        }
        Toast.makeText(this, err ?: "🚗 Автопилот включён", Toast.LENGTH_SHORT).show()
        restartLater(1500)
        return true
    }

    private fun onWake(extra: String): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastTrigger < 6000) return false
        lastTrigger = now
        rec?.cancel()
        val bot = GameBot.current()
        val err: String? = if (bot != null) {
            bot.setAutopilot(false)
            null
        } else {
            val svc = AgentService.instance
            if (svc == null) "Включи «Специальные возможности» для Mega" else svc.beginGame(extra)
        }
        Toast.makeText(this, err ?: "🎮 Игровой режим включён", Toast.LENGTH_SHORT).show()
        restartLater(1500)
        return true
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            handle(partialResults)
        }

        override fun onResults(results: Bundle?) {
            if (!handle(results)) restartLater(250)
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    Toast.makeText(this@WakeService, "Нет доступа к микрофону", Toast.LENGTH_LONG).show()
                    stopSelf()
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    rec?.destroy()
                    rec = null
                    restartLater(800)
                }
                12, 13 -> {
                    // русская модель на устройстве недоступна — переходим на обычное распознавание
                    useOnDevice = false
                    rec?.destroy()
                    rec = null
                    restartLater(500)
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restartLater(150)
                else -> restartLater(1500)
            }
        }
    }

    override fun onDestroy() {
        alive = false
        running = false
        handler.removeCallbacksAndMessages(null)
        try {
            rec?.destroy()
        } catch (_: Throwable) {
        }
        rec = null
        super.onDestroy()
    }
}