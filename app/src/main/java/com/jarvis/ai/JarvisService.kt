package com.jarvis.ai

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.AudioManager
import android.hardware.camera2.CameraManager
import android.bluetooth.BluetoothAdapter
import android.provider.AlarmClock
import android.provider.Settings
import android.net.wifi.WifiManager
import android.net.Uri
import android.content.pm.PackageManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.DisplayMetrics
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.abs

class JarvisService : Service() {
    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var orb: OrbView? = null
    private var drawView: CircleDrawView? = null
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var vd: VirtualDisplay? = null
    @Volatile private var latest: Bitmap? = null
    private var lastTs = 0L
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var audioManager: AudioManager? = null
    private var continuousListening = true
    private val restartListening = Runnable { if (!busy && ttsReady) listen() }
    private var recognizer: SpeechRecognizer? = null
    private var busy = false
    private val gemini by lazy { Gemini(Cfg.key(this)) }

    override fun onBind(i: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || projection != null) return START_NOT_STICKY
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("jarvis", "JARVIS", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "jarvis").setContentTitle("JARVIS active")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)

        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val code = intent.getIntExtra("code", 0)
        val data = intent.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)
        setupCapture()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                val result = tts?.setLanguage(Locale("hi", "IN")) ?: TextToSpeech.ERROR
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale.US)
                }
                handler.postDelayed(restartListening, 400)
                tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { handler.postDelayed(restartListening, 500) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { handler.postDelayed(restartListening, 1200) }
                })
            }
        }
        addOrb()
        handler.postDelayed(restartListening, 800)
        return START_NOT_STICKY
    }

    // ---------- Screen capture ----------
    private fun screenSize(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else {
            val d = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(d)
            d.widthPixels to d.heightPixels
        }

    private fun setupCapture() {
        val (w, h) = screenSize()
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.uptimeMillis()
                if (now - lastTs > 150) {
                    lastTs = now
                    val p = img.planes[0]
                    val rowPad = p.rowStride - p.pixelStride * w
                    val bmp = Bitmap.createBitmap(w + rowPad / p.pixelStride, h, Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(p.buffer)
                    latest = Bitmap.createBitmap(bmp, 0, 0, w, h)
                    bmp.recycle()
                }
            } finally { img.close() }
        }, handler)
        reader = r
        vd = projection?.createVirtualDisplay("jarvis", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
    }

    private fun captureB64(): String? {
        val b = latest ?: return null
        val sm = Bitmap.createScaledBitmap(b, 720, (b.height * 720f / b.width).toInt(), true)
        val o = ByteArrayOutputStream()
        sm.compress(Bitmap.CompressFormat.JPEG, 75, o)
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }

    // ---------- Orb overlay ----------
    private fun addOrb() {
        val size = (72 * resources.displayMetrics.density).toInt()
        val lp = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = android.view.Gravity.TOP or android.view.Gravity.START; x = 40; y = 400 }
        val o = OrbView(this)
        o.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var t0 = 0L; var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; t0 = SystemClock.uptimeMillis(); moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - sx; val dy = e.rawY - sy
                        if (abs(dx) > 15 || abs(dy) > 15) moved = true
                        if (moved) { lp.x = ox + dx.toInt(); lp.y = oy + dy.toInt(); wm.updateViewLayout(v, lp) }
                    }
                    MotionEvent.ACTION_UP -> if (!moved) {
                        if (SystemClock.uptimeMillis() - t0 > 600) startCircle() else listen()
                    }
                }
                return true
            }
        })
        wm.addView(o, lp)
        orb = o
    }

    private fun setState(s: Int) { orb?.state = s; orb?.invalidate() }

    // ---------- Circle to ask ----------
    private fun startCircle() {
        if (drawView != null || busy) return
        val v = CircleDrawView(this) { onCircled(it) }
        wm.addView(v, WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT))
        drawView = v
    }

    private fun onCircled(r: RectF) {
        busy = true
        scope.launch {
            setState(2)
            try {
                delay(400)
                val shot = withContext(Dispatchers.Default) { captureB64() }
                drawView?.let { wm.removeView(it) }; drawView = null
                val (w, h) = screenSize()
                val box = "[ymin=${(r.top / h * 1000).toInt()}, xmin=${(r.left / w * 1000).toInt()}, " +
                    "ymax=${(r.bottom / h * 1000).toInt()}, xmax=${(r.right / w * 1000).toInt()}]"
                val parts = mutableListOf(textPart("The user circled a region on the phone screen (drawn as a cyan outline), " +
                    "bounding box $box in 0-1000 coordinates. Identify what is inside and explain it in 2-3 short sentences."))
                shot?.let { parts.add(imagePart(it)) }
                val res = withContext(Dispatchers.IO) { gemini.generate(parts, false) }
                speak(res.text ?: "Maaf kijiye Sir, main ise samajh nahi paya.")
            } catch (e: Exception) {
                speak("Maaf kijiye Sir, ek truti hui. ${e.message}")
            } finally { busy = false; setState(0) }
        }
    }

    // ---------- Voice ----------
    private fun listen() {
        if (busy || !continuousListening || !ttsReady) return
        tts?.stop()
        try {
            if (recognizer == null) recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { setState(1) }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {}
                override fun onEvent(t: Int, b: Bundle?) {}
                override fun onError(e: Int) {
                    setState(0)
                    handler.removeCallbacks(restartListening)
                    handler.postDelayed(restartListening, if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1800 else 900)
                }
                override fun onResults(b: Bundle?) {
                    val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (t.isNullOrBlank()) handler.postDelayed(restartListening, 600) else runCommand(t)
                }
            })
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            recognizer?.startListening(i)
            setState(1)
        } catch (_: Exception) {
            handler.postDelayed(restartListening, 1500)
        }
    }

    private fun speak(text: String) {
        if (!ttsReady || tts == null) {
            handler.postDelayed({ speak(text) }, 700)
            return
        }
        handler.removeCallbacks(restartListening)
        val am = audioManager
        try {
            @Suppress("DEPRECATION")
            am?.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        } catch (_: Exception) {}
        val hindi = text.any { it in '\\u0900'..'\\u097F' }
        val locale = if (hindi) Locale("hi", "IN") else Locale.US
        val languageResult = tts?.setLanguage(locale) ?: TextToSpeech.ERROR
        if (languageResult == TextToSpeech.LANG_MISSING_DATA || languageResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.setLanguage(Locale.US)
        }
        tts?.setPitch(0.9f)
        tts?.setSpeechRate(0.9f)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
    }

    // ---------- Agent loop ----------
    private fun runCommand(cmd: String) {
        busy = true
        scope.launch {
            setState(2)
            try {
                val log = StringBuilder()
                for (step in 1..6) {
                    val shot = withContext(Dispatchers.Default) { captureB64() }
                    val parts = mutableListOf(textPart("User request: $cmd\nActions so far:\n$log"))
                    shot?.let { parts.add(imagePart(it)) }
                    val r = withContext(Dispatchers.IO) { gemini.generate(parts, true) }
                    if (r.calls.isEmpty()) { speak(r.text ?: "Maaf kijiye Sir, samajh nahi aaya."); return@launch }
                    for ((name, args) in r.calls) {
                        if (name == "task_done") { speak(args.optString("summary", "Ho gaya, Sir.")); return@launch }
                        log.append("- $name $args -> ${execute(name, args)}\n")
                    }
                    delay(1200)
                }
                speak("Sir, main kaam poora hone ki pushti nahi kar saka.")
            } catch (e: Exception) {
                speak("Maaf kijiye Sir, ek truti hui. ${e.message}")
            } finally { busy = false; setState(0) }
        }
    }

    private suspend fun execute(name: String, a: JSONObject): String {
        if (name == "open_app") return if (openApp(a.optString("app_name"))) "opened" else "app not found"
        when (name) {
            "ask_ai" -> return askAi(a.optString("provider"), a.optString("question"))
            "search_web" -> {
                val q = a.optString("query")
                if (q.startsWith("youtube ", true)) {
                    val url = "https://www.youtube.com/results?search_query=" + Uri.encode(q.substringAfter(" "))
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", q).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return "search opened"
            }
            "call_phone" -> {
                val raw = a.optString("number")
                val number = if (raw.any { it.isLetter() }) lookupContact(raw) ?: raw else raw
                startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return "dialer opened"
            }
            "whatsapp_message" -> {
                val rawPhone = a.optString("phone")
                val resolvedPhone = if (rawPhone.any { it.isLetter() }) lookupContact(rawPhone) ?: rawPhone else rawPhone
                val phone = resolvedPhone.replace("+","").replace(" ","").replace("-","")
                val uri = Uri.parse("https://wa.me/$phone?text=" + Uri.encode(a.optString("message")))
                startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return "WhatsApp chat opened"
            }
            "set_alarm" -> { startActivity(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR,a.optInt("hour")).putExtra(AlarmClock.EXTRA_MINUTES,a.optInt("minute")).putExtra(AlarmClock.EXTRA_MESSAGE,a.optString("label","JARVIS alarm")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return "alarm screen opened" }
            "torch" -> { return setTorch(a.optBoolean("enabled")) }
            "wifi" -> { startActivity(Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return "Wi-Fi controls opened; Android controls the toggle" }
            "bluetooth" -> { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return "Bluetooth settings opened" }
        }
        val acc = JarvisAccessibilityService.instance ?: return "accessibility service is OFF"
        val (w, h) = screenSize()
        val ok: Boolean = when (name) {
            "tap_screen" -> acc.tap((a.optDouble("x") / 1000 * w).toFloat(), (a.optDouble("y") / 1000 * h).toFloat())
            "tap_text" -> acc.clickText(a.optString("text"))
            "scroll_screen" -> acc.scroll(a.optString("direction"))
            "type_text" -> acc.typeText(a.optString("text"))
            "press_back" -> acc.back()
            "press_home" -> acc.home()
            "swipe" -> {
                val cx = w / 2f; val cy = h / 2f; val dx = w * 0.3f; val dy = h * 0.25f
                when (a.optString("direction").lowercase()) {
                    "up" -> acc.swipe(cx, cy + dy, cx, cy - dy)
                    "down" -> acc.swipe(cx, cy - dy, cx, cy + dy)
                    "left" -> acc.swipe(cx + dx, cy, cx - dx, cy)
                    else -> acc.swipe(cx - dx, cy, cx + dx, cy)
                }
            }
            else -> false
        }
        return if (ok) "ok" else "failed"
    }

    private fun lookupContact(name: String): String? {
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            val cursor = contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$name%"),
                android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )
            cursor?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) { null }
    }

    private fun askAi(provider: String, question: String): String {
        val p = provider.lowercase()
        val pkg = when {
            p.contains("chatgpt") -> "com.openai.chatgpt"
            p.contains("perplexity") -> "ai.perplexity.app.android"
            p.contains("gemini") -> "com.google.android.apps.bard"
            p.contains("assistant") || p.contains("google") -> "com.google.android.googlequicksearchbox"
            else -> ""
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, question)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pkg.isNotBlank()) send.setPackage(pkg)
        return try {
            if (send.resolveActivity(packageManager) != null) startActivity(send)
            else {
                val launch = if (pkg.isNotBlank()) packageManager.getLaunchIntentForPackage(pkg) else null
                if (launch != null) startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                else startActivity(Intent.createChooser(send, "Send to AI").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "AI app opened/shared"
        } catch (e: Exception) { "Could not open AI app: ${e.message}" }
    }

    private fun setTorch(enabled: Boolean): String {
        return try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "Flashlight unavailable"
            cm.setTorchMode(cameraId, enabled)
            "Torch ${if (enabled) "on" else "off"}"
        } catch (e: Exception) { "Torch error: ${e.message}" }
    }

    private fun openApp(name: String): Boolean {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
        }
        val q = name.lowercase().trim()
        val knownPackage = when {
            q.contains("play store") || q == "play" -> "com.android.vending"
            q.contains("youtube") -> "com.google.android.youtube"
            q.contains("whatsapp") -> "com.whatsapp"
            q.contains("settings") -> "com.android.settings"
            q.contains("chatgpt") -> "com.openai.chatgpt"
            q.contains("perplexity") -> "ai.perplexity.app.android"
            q == "gemini" -> "com.google.android.apps.bard"
            else -> null
        }
        val direct = knownPackage?.let { pm.getLaunchIntentForPackage(it) }
        val m = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == q }
            ?: apps.firstOrNull { val l = it.loadLabel(pm).toString().lowercase(); l.contains(q) || q.contains(l) }
        val i = direct ?: m?.let { pm.getLaunchIntentForPackage(it.activityInfo.packageName) } ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        orb?.let { wm.removeView(it) }
        drawView?.let { wm.removeView(it) }
        vd?.release(); reader?.close(); projection?.stop()
        handler.removeCallbacksAndMessages(null)
        tts?.shutdown(); recognizer?.destroy()
        try { audioManager?.abandonAudioFocus(null) } catch (_: Exception) {}
        super.onDestroy()
    }
}
