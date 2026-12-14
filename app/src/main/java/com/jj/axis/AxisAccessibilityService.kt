package com.jj.axis

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class AxisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: AxisAccessibilityService? = null
            private set
        /** Lets the launcher show what the agent is doing. */
        var statusListener: ((String) -> Unit)? = null
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    lateinit var overlay: AgentOverlay
        private set
    lateinit var prefs: Prefs
        private set
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var agentJob: Job? = null
    var listening = false
        private set

    val isRunning: Boolean get() = agentJob?.isActive == true

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = Prefs(this)
        Store.init(this)
        Vocab.init(prefs)
        overlay = AgentOverlay(this, { onBubbleTap() }, { startPtt() }, { endPtt() })
        if (AppRepo.apps.isEmpty()) AppRepo.load(this)
        if (prefs.showBubble) overlay.showBubble()
        initTts()
        registerScreen()
        toast("Axis agent: handa na")
        overlay.layer.postDelayed({ resumeWake() }, 1500)
    }

    @Volatile private var lastEventAt = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) { recordNotification(event); return }
        if (recording != null) recordEvent(event)
        // ignore our own overlay windows
        if (event.packageName?.toString() == packageName) return
        lastEventAt = android.os.SystemClock.uptimeMillis()
    }

    /** Wait until the screen has been quiet for [quietMs] (min [minMs], max [maxMs]). Much faster than fixed delays. */
    suspend fun waitForIdle(minMs: Long, quietMs: Long, maxMs: Long) {
        val start = android.os.SystemClock.uptimeMillis()
        delay(minMs)
        while (true) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastEventAt >= quietMs || now - start >= maxMs) return
            delay(50)
        }
    }
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        agentJob?.cancel()
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        recognizer?.destroy()
        tts?.shutdown()
        if (::overlay.isInitialized) overlay.destroy()
        scope.cancel()
        super.onDestroy()
    }

    fun refreshBubble() {
        if (prefs.showBubble) overlay.showBubble() else overlay.hideBubble()
    }

    private fun onBubbleTap() {
        when {
            isRunning -> stopAgent("Itinigil mo ang utos.")
            listening && purpose == Purpose.COMMAND -> recognizer?.stopListening()
            else -> {
                overlay.showLayer()
                overlay.layer.caption = "I-hold ang ◉ habang nagsasalita, bitawan pag tapos na."
                overlay.layer.status = "Axis"
                overlay.hideLayerSoon()
            }
        }
    }

    // ---------------- "Turuan mo ako" (teach by demonstration) ----------------
    private var recording: MutableList<String>? = null
    private var recordName = ""
    private var recordPkg = ""

    fun startRecording(name: String) {
        recordName = name; recording = ArrayList(); recordPkg = ""
        overlay.showLayer()
        overlay.layer.status = "🔴 Nagre-record: $name"
        overlay.layer.caption = "Gawin mo na. I-hold ang ◉ at sabihin \"tapos na\" kapag tapos."
    }

    fun stopRecording(): String {
        val steps = recording ?: return "Walang nire-record."
        recording = null
        if (steps.isEmpty()) return "Wala akong nakitang ginawa mo."
        Store.putRoutine(Routine(recordName, steps.toList()))
        return "Natutunan ko na ang \"$recordName\" (${steps.size} hakbang). Sabihin lang ang \"$recordName\" para ulitin."
    }

    private fun recordEvent(e: AccessibilityEvent) {
        val rec = recording ?: return
        val pkg = e.packageName?.toString() ?: return
        if (pkg == packageName || pkg.contains("systemui") || Agent.isBlockedPkg(pkg)) return
        // only record inside a real app (skip launcher/home taps)
        val isApp = AppRepo.apps.any { it.pkg == pkg }
        if (recordPkg.isEmpty() && isApp && e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) { recordPkg = pkg; rec.add("@open:$pkg") }
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != recordPkg) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg != recordPkg && AppRepo.apps.any { it.pkg == pkg }) {
                    recordPkg = pkg
                    if (rec.lastOrNull()?.startsWith("@open:") == true) rec.removeAt(rec.size - 1)
                    rec.add("@open:$pkg")
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val label = (e.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                    ?: e.text.joinToString(" ").trim()).take(60)
                if (label.isNotBlank()) rec.add("@click:$label")
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val t = e.text.joinToString(" ")
                if (rec.lastOrNull()?.startsWith("@type:") == true) rec[rec.size - 1] = "@type:$t" else rec.add("@type:$t")
            }
        }
        overlay.layer.caption = "${rec.size} hakbang: ${rec.last().removePrefix("@").take(40)}"
    }

    /** Replays one recorded step ("@open:pkg", "@click:label", "@type:text"). */
    suspend fun replayStep(step: String): Boolean {
        val kind = step.substringBefore(':'); val arg = step.substringAfter(':')
        return when (kind) {
            "@open" -> AppRepo.launch(this, arg)
            "@type" -> typeInto(null, arg)
            "@enter" -> pressEnter()
            "@back" -> back()
            "@scroll" -> swipe(when (arg) { "down" -> "up"; "up" -> "down"; "left" -> "right"; else -> "left" })
            "@yt" -> openUrl("https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(arg, "UTF-8"), "com.google.android.youtube")
            "@click" -> {
                var target: UiElement? = null
                for (tries in 0 until 6) {
                    target = readScreen().firstOrNull { it.text.equals(arg, true) }
                        ?: readScreen().firstOrNull { it.text.contains(arg, true) || (arg.length > 3 && arg.contains(it.text, true) && it.text.length > 3) }
                    if (target != null) break
                    delay(350)
                }
                val t = target ?: return false
                if (prefs.confirmSend && Agent.sendWords.containsMatchIn(t.text) && !confirm("I-${t.text}?")) return false
                val c = overlay.layer.clicker
                c.visible = true; c.tx = t.bounds.exactCenterX(); c.ty = t.bounds.exactCenterY()
                overlay.layer.focusRect = t.bounds
                delay(220); c.x = c.tx; c.y = c.ty; c.ripple = 0.01f
                val ok = clickElement(t)
                overlay.layer.focusRect = null
                ok
            }
            else -> false
        }
    }

    /**
     * Screenshot of what you see (our own cursors hidden), with each tappable element
     * marked with its [id] so Gemini can point at exactly the right thing.
     */
    suspend fun screenshotMarked(els: List<UiElement>): ByteArray? {
        if (Build.VERSION.SDK_INT < 30) return null
        val layer = overlay.layer
        val wasVisible = layer.visibility
        layer.visibility = android.view.View.INVISIBLE
        delay(60)
        val shot: android.graphics.Bitmap? = suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val hw = android.graphics.Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val sw = hw?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                        result.hardwareBuffer.close()
                        if (cont.isActive) cont.resume(sw)
                    }
                    override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
                })
            } catch (e: Exception) { if (cont.isActive) cont.resume(null) }
        }
        layer.visibility = wasVisible
        val full = shot ?: return null
        return withContext(Dispatchers.Default) {
            val scale = 720f / full.width
            val small = android.graphics.Bitmap.createScaledBitmap(full, 720, (full.height * scale).toInt(), true)
                .copy(android.graphics.Bitmap.Config.ARGB_8888, true)
            val c = android.graphics.Canvas(small)
            val box = android.graphics.Paint().apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 2f; color = 0xFFFF2D55.toInt() }
            val tagBg = android.graphics.Paint().apply { color = 0xE6FF2D55.toInt() }
            val tag = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
            for (e in els) {
                if (!(e.clickable || e.editable || e.scrollable)) continue
                val r = android.graphics.RectF(e.bounds.left * scale, e.bounds.top * scale, e.bounds.right * scale, e.bounds.bottom * scale)
                c.drawRect(r, box)
                val label = e.id.toString()
                val w = tag.measureText(label) + 6
                c.drawRect(r.left, r.top, r.left + w, r.top + 18, tagBg)
                c.drawText(label, r.left + 3, r.top + 15, tag)
            }
            java.io.ByteArrayOutputStream().use { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 60, it); it.toByteArray() }
        }
    }

    /** Sets an exact alarm in the phone's Clock app without tapping through its screens. */
    fun setAlarm(hour: Int, minute: Int, label: String?): Boolean {
        val i = Intent(android.provider.AlarmClock.ACTION_SET_ALARM)
            .putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
            .putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!label.isNullOrBlank()) i.putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
        return try { startActivity(i); true } catch (e: Exception) { false }
    }

    fun setTimer(seconds: Int, label: String?): Boolean {
        val i = Intent(android.provider.AlarmClock.ACTION_SET_TIMER)
            .putExtra(android.provider.AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!label.isNullOrBlank()) i.putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
        return try { startActivity(i); true } catch (e: Exception) { false }
    }

    fun openSee() {
        startActivity(Intent(this, SeeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    fun openCanvas(prompt: String?) {
        val i = Intent(this, CanvasActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (prompt != null) i.putExtra("prompt", prompt)
        startActivity(i)
    }

    // ---------------- Push-to-talk ----------------
    private var ptt = false
    private var lastPartial = ""
    private var pttReleased = false

    /** Hold = mic on. Nothing around you is heard unless you're holding. */
    private var recorder: PttRecorder? = null

    // ---- pause videos/music while you talk (audio focus), resume after ----
    private var focusReq: android.media.AudioFocusRequest? = null
    private fun pauseMedia() {
        val am = getSystemService(android.media.AudioManager::class.java) ?: return
        val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }
            .build()
        try { am.requestAudioFocus(req); focusReq = req } catch (_: Exception) {}
    }
    private fun resumeMedia() {
        val am = getSystemService(android.media.AudioManager::class.java) ?: return
        focusReq?.let { try { am.abandonAudioFocusRequest(it) } catch (_: Exception) {} }
        focusReq = null
    }
    @Volatile var lastTranscribeMs = 0L
    /** When Gemini voice was too slow (weak signal), use Google speech until this time. */
    private var slowNetUntil = 0L

    fun startPtt() {
        if (isRunning) stopAgent("Itinigil ang naunang utos.")
        tts?.stop()
        overlay.dismissAnswer()
        if (purpose == Purpose.WAKE) stopRecognizer()
        ptt = true
        pttReleased = false
        pauseMedia()
        Gemini.warmUp(prefs.apiKey)
        // Best path: record from the very first moment, Gemini understands it (Taglish-friendly)
        if (prefs.geminiVoice && prefs.apiKey.isNotBlank() && isOnline() && System.currentTimeMillis() > slowNetUntil && !Gemini.quotaOut() &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            val r = PttRecorder(this) { lvl -> overlay.layer.level = lvl }
            if (r.start()) {
                recorder = r
                overlay.showLayer()
                overlay.layer.active = true
                overlay.layer.caption = ""
                overlay.layer.status = "🎙 Magsalita na… (bitawan kapag tapos)"
                overlay.setBubbleListening(true, false)
                statusListener?.invoke("Nakikinig…")
                vibrate()
                // if Android gives us silence (mic blocked in background), switch to Google speech
                overlay.layer.postDelayed({
                    val cur = recorder
                    if (cur === r && cur.peak == 0 && ptt) {
                        cur.cancel(); recorder = null
                        startListening()
                    }
                }, 700)
                return
            }
        }
        startListening()
        overlay.layer.status = "🎙 Sandali… (hintayin ang vibrate)"
    }

    /** Release = mic off; whatever you said becomes the command. */
    fun endPtt() {
        if (!ptt) return
        pttReleased = true
        // give videos/music back their sound a moment after you let go
        overlay.layer.postDelayed({ if (!listening) resumeMedia() }, 600)
        val r = recorder
        if (r != null) {
            recorder = null; ptt = false
            val wav = r.stop()
            overlay.setBubbleListening(false, false)
            overlay.layer.level = 0f
            if (wav == null || r.peak < 300) { finishIdle("Wala akong narinig. I-hold habang nagsasalita."); resumeWake(); return }
            overlay.layer.status = "🧠 Iniintindi ang sinabi mo… (tap ◉ para itigil)"
            overlay.setBubbleListening(false, true)
            agentJob?.cancel()
            agentJob = scope.launch {
                val t0 = System.currentTimeMillis()
                var err = ""
                val text = try {
                    kotlinx.coroutines.withTimeout(20000) { transcribe(wav) }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    err = "Mabagal ang internet (20s). Google speech muna ang gagamitin ko sa susunod na 10 minuto."
                    slowNetUntil = System.currentTimeMillis() + 10 * 60_000; ""
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    err = e.message ?: e.javaClass.simpleName
                    if (err.contains("internet", true) || err.contains("quota", true)) slowNetUntil = System.currentTimeMillis() + 10 * 60_000
                    ""
                }
                lastTranscribeMs = System.currentTimeMillis() - t0
                if (text.isBlank()) {
                    val msg = if (err.isNotBlank()) "Hindi ko naintindihan: $err" else "Hindi ko naintindihan. Subukan ulit, mas malapit sa mic."
                    Store.addLog("(boses)", msg, listOf("pag-intindi ng boses: ${lastTranscribeMs / 100 / 10.0}s", "[${Gemini.lastInfo}]"))
                    finishIdle(msg)
                    resumeWake()
                } else {
                    val cmd = try { Vocab.fix(text) } catch (e: Throwable) { text }
                    agentJob = null
                    runCommand(cmd)
                }
            }
            return
        }
        if (listening && purpose == Purpose.COMMAND) {
            overlay.layer.status = "Pinoproseso…"
            try { recognizer?.stopListening() } catch (_: Exception) {}
        }
    }

    /** Gemini listens to the recording and writes exactly what you said. */
    private suspend fun transcribe(wav: ByteArray): String = kotlinx.coroutines.withContext(Dispatchers.IO) { transcribeBlocking(wav) }

    private suspend fun transcribeBlocking(wav: ByteArray): String {
        val names = (AppRepo.apps.map { it.label } + Store.routines().map { it.name } + Vocab.corrections().values).distinct().take(120)
        val r = Gemini(prefs.apiKey, prefs.model) { m -> prefs.model = m }.askJson(
            "You transcribe a short voice command spoken to a phone assistant named Axis by ${prefs.userName}, a Filipino. " +
                "The speech may be Tagalog/Filipino, English, or Taglish (mixed), with Filipino accent and colloquial words " +
                "(e.g. paki-, pa-, nga, naman, lang, yung, i-chat mo si, pa-play). Write exactly what was said, in the same words and language — do NOT translate. " +
                "Use standard Tagalog spelling (e.g. 'yung', 'buksan', 'i-message', 'pakisend'). " +
                "IGNORE background audio (videos, music, TV, other people far away): transcribe ONLY the main speaker talking close to the phone. " +
                "Spell app names and English words correctly (known apps and names: ${names.joinToString(", ")}). " +
                "If nothing intelligible was said, return an empty string. Reply JSON: {\"text\":\"...\"}",
            "Transcribe this.", maxTokens = 160, audioWav = wav, audioMime = "audio/aac"
        )
        return r.optString("text").trim()
    }

    // ---------------- Notifications (for "read the notification / message") ----------------

    data class Notif(val app: String, val pkg: String, val title: String, val text: String, val at: Long)
    val notifs = ArrayDeque<Notif>()
    private val msgPkgs = listOf("orca", "messenger", "telegram", "viber", "whatsapp", "messaging", "mms", "sms", "instagram", "discord", "line")

    private fun recordNotification(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        if (pkg == packageName || Agent.isBlockedPkg(pkg)) return
        val n = e.parcelableData as? android.app.Notification
        val title = n?.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() ?: ""
        val body = n?.extras?.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
            ?: e.text.joinToString(" ")
        if (title.isBlank() && body.isBlank()) return
        val label = AppRepo.apps.firstOrNull { it.pkg == pkg }?.label ?: pkg.substringAfterLast('.')
        notifs.addFirst(Notif(label, pkg, title, body, System.currentTimeMillis()))
        while (notifs.size > 30) notifs.removeLast()
    }

    fun readNotifications(messagesOnly: Boolean): String {
        val list = notifs.filter { !messagesOnly || msgPkgs.any { m -> it.pkg.contains(m) } }.take(5)
        if (list.isEmpty()) return if (messagesOnly) "Walang bagong message." else "Walang bagong notification."
        return list.joinToString(". ") { n ->
            listOf(n.app, n.title, n.text).filter { it.isNotBlank() }.distinct().joinToString(": ")
        }
    }

    // ---------------- Voice ----------------

    enum class Purpose { COMMAND, CONFIRM, WAKE }
    private var purpose = Purpose.COMMAND
    private var voiceAttempt = 0
    private var confirmCallback: ((Boolean) -> Unit)? = null
    private var confirmTries = 0
    private var screenOn = true
    private val wakeRx = Regex("\\b(hey|hi|ok|okay|hoy)?\\s*(axis|access|axes|aksis|accesses|aksess)\\b[,.!]?\\s*", RegexOption.IGNORE_CASE)
    private val yesRx = Regex("\\b(go|send|sige|oo|yes|yeah|yup|ituloy|i-?send|ipadala|ok|okay|post|game|tara)\\b", RegexOption.IGNORE_CASE)
    private val noRx = Regex("\\b(cancel|huwag|wag|hindi|no|nope|stop|teka|wait|ayoko)\\b", RegexOption.IGNORE_CASE)

    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: Intent?) {
            screenOn = i?.action != Intent.ACTION_SCREEN_OFF
            if (screenOn) resumeWake() else if (purpose == Purpose.WAKE) stopRecognizer()
        }
    }

    fun registerScreen() {
        val f = android.content.IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, f, RECEIVER_NOT_EXPORTED) else registerReceiver(screenReceiver, f)
    }

    /** Prefer Google's speech service (Honor may default to a different, weaker one). */
    private fun pickRecognizer(): android.content.ComponentName? {
        val svcs = packageManager.queryIntentServices(Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0)
        val g = svcs.firstOrNull { it.serviceInfo.packageName == "com.google.android.googlequicksearchbox" }
            ?: svcs.firstOrNull { it.serviceInfo.packageName.contains("google") }
            ?: svcs.firstOrNull()
        return g?.let { android.content.ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
    }

    fun isOnline(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun onDeviceVoiceAvailable(): Boolean =
        Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)

    private fun stopRecognizer() {
        listening = false
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    /** Hands-free "Hey Axis": keeps listening quietly while the screen is on. */
    fun resumeWake() {
        if (!::prefs.isInitialized || !prefs.wakeWord || !screenOn || isRunning || confirmCallback != null) return
        if (listening && purpose != Purpose.WAKE) return
        if (tts?.isSpeaking == true) { overlay.layer.postDelayed({ resumeWake() }, 700); return }
        purpose = Purpose.WAKE
        voiceAttempt = 0
        listenOnce()
    }

    fun refreshWake() {
        if (prefs.wakeWord) resumeWake() else if (purpose == Purpose.WAKE) { stopRecognizer(); overlay.setBubbleListening(false, false) }
    }

    fun startListening() {
        lastPartial = ""
        tts?.stop()
        stopRecognizer()
        purpose = Purpose.COMMAND
        voiceAttempt = 0
        listenOnce()
    }

    private fun listenOnce() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Kailangan ng mic permission. Buksan ang Axis at payagan ang mic.")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Walang speech recognition sa phone na ito. I-install/i-update ang Google app.")
            return
        }
        try { recognizer?.destroy() } catch (_: Exception) {}
        val p = purpose
        val offline = !isOnline()
        // wake loop prefers the on-device recognizer (no data, no server round-trip)
        val useOnDevice = (offline || p == Purpose.WAKE) && onDeviceVoiceAvailable()
        val comp = if (voiceAttempt < 2) pickRecognizer() else null
        val lang = if (offline || voiceAttempt > 0 || p == Purpose.WAKE) "en-US" else prefs.language
        val r = when {
            useOnDevice && Build.VERSION.SDK_INT >= 31 -> SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            comp != null -> SpeechRecognizer.createSpeechRecognizer(this, comp)
            else -> SpeechRecognizer.createSpeechRecognizer(this)
        }
        recognizer = r
        listening = true
        if (p == Purpose.COMMAND) {
            overlay.showLayer()
            overlay.layer.active = true
            overlay.layer.status = if (offline) "Nakikinig (offline, English)…" else "Nakikinig… (magsalita ka)"
            overlay.layer.caption = ""
            overlay.setBubbleListening(true, false)
            statusListener?.invoke("Nakikinig…")
        } else if (p == Purpose.CONFIRM) {
            overlay.layer.status = "Sabihin: \"go send it\" o \"cancel\""
        } else {
            overlay.setBubbleListening(false, false)
            overlay.setBubbleWake(true)
        }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (p == Purpose.COMMAND) { overlay.layer.status = "🎙 Magsalita na…"; vibrate() }
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { if (p == Purpose.COMMAND) overlay.layer.status = "Pinoproseso…" }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank() && p != Purpose.WAKE) { overlay.layer.caption = t; lastPartial = t }
            }
            override fun onResults(results: Bundle?) {
                listening = false
                if (p == Purpose.COMMAND) resumeMedia()
                val guesses = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                val text = Vocab.fix(Vocab.best(guesses.filterNotNull())).trim()
                when (p) {
                    Purpose.COMMAND -> {
                        ptt = false
                        overlay.setBubbleListening(false, false)
                        if (text.isBlank()) { finishIdle("Wala akong narinig."); resumeWake() }
                        else runCommand(wakeRx.replaceFirst(text, "").trim().ifBlank { text })
                    }
                    Purpose.CONFIRM -> handleConfirmSpeech(text)
                    Purpose.WAKE -> handleWake(text)
                }
            }
            override fun onError(error: Int) {
                listening = false
                if (p == Purpose.COMMAND && !(ptt && !pttReleased)) resumeMedia()
                if (p == Purpose.WAKE) {
                    // silence/no-match is normal in the wake loop: just listen again
                    overlay.layer.postDelayed({ if (purpose == Purpose.WAKE) resumeWake() }, if (error in listOf(6, 7)) 150 else 1500)
                    return
                }
                if (p == Purpose.CONFIRM) { handleConfirmSpeech(""); return }
                // push-to-talk released mid-way: use what was heard so far
                if (ptt && lastPartial.isNotBlank() && error in listOf(6, 7, 5, 11)) {
                    ptt = false; val t = lastPartial; lastPartial = ""
                    overlay.setBubbleListening(false, false); runCommand(t); return
                }
                if (ptt && pttReleased && error in listOf(6, 7)) {
                    ptt = false; overlay.setBubbleListening(false, false)
                    finishIdle("Wala akong narinig. I-hold habang nagsasalita."); return
                }
                // still holding but the service stopped on its own: keep listening
                if (ptt && !pttReleased && error in listOf(6, 7)) { overlay.layer.postDelayed({ listenOnce() }, 80); return }
                if (error in listOf(5, 11, 12, 13) && voiceAttempt < 2) {
                    voiceAttempt++
                    overlay.layer.status = "Nakikinig… (subok ${voiceAttempt + 1})"
                    try { r.destroy() } catch (_: Exception) {}
                    overlay.layer.postDelayed({ listenOnce() }, 250)
                    return
                }
                overlay.setBubbleListening(false, false)
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Hindi kita narinig. Subukan ulit."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Walang internet. I-download ang English offline voice sa ⚙ Settings."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Kailangan ng mic permission."
                    11, 5 -> "Naputol ang voice service. I-update ang Google app, o i-tap si AXIS para mag-type."
                    12, 13 -> "Hindi suportado ang wika. Gawing en-US sa Settings."
                    else -> "Voice error ($error). I-tap si AXIS para mag-type na lang."
                }
                finishIdle(msg)
                resumeWake()
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            if (offline || p == Purpose.WAKE) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            if (Build.VERSION.SDK_INT >= 33) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, Vocab.biasStrings())
            if (Build.VERSION.SDK_INT >= 34 && !offline) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, arrayListOf("en-PH", "fil-PH", "en-US"))
            }
            if (p == Purpose.COMMAND && ptt) {
                // push-to-talk: keep listening until you let go
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            } else if (p == Purpose.COMMAND) {
                // give you time to finish your sentence before Axis jumps in
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 2000L)
            }
        }
        try { r.startListening(intent) } catch (e: Exception) { listening = false }
    }

    private fun handleWake(text: String) {
        val m = wakeRx.find(text)
        if (m == null) { resumeWake(); return }
        overlay.setBubbleWake(false)
        val rest = text.substring(m.range.last + 1).trim()
        if (rest.split(" ").size >= 2) {
            runCommand(Vocab.fix(rest))    // "Hey Axis, open YouTube"
        } else {
            vibrate()
            startListening()               // "Hey Axis" … then say the command
        }
    }

    private fun handleConfirmSpeech(text: String) {
        val cb = confirmCallback ?: return
        when {
            text.isNotBlank() && noRx.containsMatchIn(text) -> { overlay.dismissConfirm(); confirmCallback = null; cb(false) }
            text.isNotBlank() && yesRx.containsMatchIn(text) -> { overlay.dismissConfirm(); confirmCallback = null; cb(true) }
            confirmTries < 4 -> {
                confirmTries++
                overlay.layer.postDelayed({ if (confirmCallback != null) { purpose = Purpose.CONFIRM; voiceAttempt = 0; listenOnce() } }, 200)
            }
            else -> overlay.layer.status = "I-tap ang Go o Cancel"
        }
    }

    private fun vibrate() {
        try {
            val v = getSystemService(android.os.Vibrator::class.java)
            v?.vibrate(android.os.VibrationEffect.createOneShot(40, 180))
        } catch (_: Exception) {}
    }

    // ---------------- Natural voice ----------------
    private val googleTts = "com.google.android.tts"

    fun initTts() {
        tts?.shutdown()
        val hasGoogle = try { packageManager.getPackageInfo(googleTts, 0); true } catch (e: Exception) { false }
        val listener = TextToSpeech.OnInitListener { st ->
            ttsReady = st == TextToSpeech.SUCCESS
            if (ttsReady) { tts?.setSpeechRate(prefs.ttsRate); tts?.setPitch(1.0f) }
        }
        // the phone's default engine often sounds robotic; Google's voices are much more natural
        tts = if (hasGoogle) TextToSpeech(this, listener, googleTts) else TextToSpeech(this, listener)
    }

    /** All good voices for Filipino and English, best quality first. */
    fun availableVoices(): List<android.speech.tts.Voice> = try {
        (tts?.voices ?: emptySet()).filter { v ->
            val tag = v.locale.toLanguageTag().lowercase()
            (tag.startsWith("fil") || tag.startsWith("tl") || tag.startsWith("en")) && !v.features.contains("notInstalled")
        }.sortedWith(compareByDescending<android.speech.tts.Voice> { it.quality }.thenBy { it.isNetworkConnectionRequired }.thenBy { it.name })
    } catch (e: Exception) { emptyList() }

    private val tagalogRx = Regex("(?i)\\b(ang|ng|mga|sa|ko|mo|na|ay|po|hindi|wala|meron|ito|iyan|yung|kasi|naman|lang|nga|tapos|sige|oo|ikaw|ako|siya|kami|tayo|natin|namin)\\b")

    private fun pickVoice(text: String): android.speech.tts.Voice? {
        val all = availableVoices()
        if (all.isEmpty()) return null
        val taglish = tagalogRx.findAll(text).count() >= 2
        val chosen = if (taglish) prefs.ttsVoiceFil else prefs.ttsVoiceEn
        all.firstOrNull { it.name == chosen }?.let { return it }
        val lang = if (taglish) listOf("fil", "tl") else listOf("en-ph", "en-us", "en-gb", "en")
        for (l in lang) all.firstOrNull { it.locale.toLanguageTag().lowercase().startsWith(l) && !it.isNetworkConnectionRequired }?.let { return it }
        for (l in lang) all.firstOrNull { it.locale.toLanguageTag().lowercase().startsWith(l) }?.let { return it }
        return null
    }

    /** Speaks only when you asked it to read or answer something. */
    fun speak(text: String) {
        if (!prefs.speakReplies || !ttsReady || text.isBlank()) return
        if (purpose == Purpose.WAKE && listening) stopRecognizer()
        speakNow(text)
    }

    fun speakNow(text: String) {
        val t = tts ?: return
        pickVoice(text)?.let { try { t.voice = it } catch (_: Exception) {} }
        t.setSpeechRate(prefs.ttsRate)
        // read emojis/symbols less awkwardly
        val clean = text.replace(Regex("[\\p{So}\\p{Cn}]"), " ").replace("•", ",").replace("→", ",")
        t.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "axis")
    }

    // ---------------- Agent control ----------------

    fun runCommand(text: String) {
        agentJob?.cancel()
        tts?.stop()
        if (purpose == Purpose.WAKE) stopRecognizer()
        overlay.setBubbleWake(false)
        overlay.showLayer()
        overlay.layer.active = true
        overlay.layer.caption = text
        overlay.layer.status = "Axis: sinisimulan…"
        overlay.setBubbleListening(false, true)
        statusListener?.invoke("Ginagawa: $text")
        val wantsVoice = Agent.wantsSpokenAnswer(text)
        val tStart = System.currentTimeMillis()
        val heard = lastTranscribeMs; lastTranscribeMs = 0
        val heardInfo = Gemini.lastInfo
        agentJob = scope.launch {
            val agent = Agent(this@AxisAccessibilityService)
            val result = try {
                agent.run(text)
            } catch (e: kotlinx.coroutines.CancellationException) {
                Store.addLog(text, "itinigil", agent.history)
                throw e
            } catch (e: Exception) {
                "May error: ${e.message}"
            }
            val total = (System.currentTimeMillis() - tStart) / 100 / 10.0
            val speed = buildList {
                if (heard > 0) add("pag-intindi ng boses: ${heard / 100 / 10.0}s [$heardInfo]")
                addAll(agent.timings)
                add("kabuuan: ${total}s")
            }
            Store.addLog(text, "$result  ⏱${total}s", agent.history + listOf("— bilis —") + speed)
            finishIdle(result, speakIt = wantsVoice)
            overlay.layer.postDelayed({ resumeWake() }, if (wantsVoice) 400 else 300)
        }
    }

    fun stopAgent(msg: String) {
        agentJob?.cancel()
        confirmCallback = null
        overlay.dismissConfirm()
        finishIdle(msg)
        resumeWake()
    }

    private fun finishIdle(msg: String, speakIt: Boolean = false) {
        overlay.layer.active = false
        overlay.layer.status = "Axis"
        overlay.layer.caption = msg
        overlay.layer.planner.bubble = null
        overlay.layer.reader.bubble = null
        overlay.layer.clicker.bubble = null
        overlay.setBubbleListening(false, false)
        overlay.hideLayerSoon()
        statusListener?.invoke(msg)
        if (speakIt) speak(msg)
    }

    /** Confirm by voice ("go send it" / "cancel") or by tapping Go / Cancel. */
    suspend fun confirm(message: String): Boolean = suspendCancellableCoroutine { cont ->
        val done: (Boolean) -> Unit = { ok ->
            confirmCallback = null
            if (purpose == Purpose.CONFIRM) stopRecognizer()
            if (cont.isActive) cont.resume(ok)
        }
        confirmCallback = done
        confirmTries = 0
        overlay.askConfirm("$message\n🎙 Sabihin: \"go send it\" o \"cancel\"") { ok -> done(ok) }
        vibrate()
        stopRecognizer()
        purpose = Purpose.CONFIRM
        voiceAttempt = 0
        overlay.layer.postDelayed({ if (confirmCallback != null) listenOnce() }, 250)
        cont.invokeOnCancellation { confirmCallback = null; overlay.dismissConfirm(); stopRecognizer() }
    }

    // ---------------- Primitive actions ----------------

    fun screenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    fun currentPackage(): String = rootInActiveWindow?.packageName?.toString() ?: ""

    fun readScreen(): List<UiElement> {
        val (w, h) = screenSize()
        var root = rootInActiveWindow
        if (root == null) {
            root = windows.firstOrNull { it.isActive }?.root
        }
        return ScreenReader.read(root, w, h)
    }

    suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    suspend fun tap(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        return gesture(p, 60)
    }

    suspend fun swipe(direction: String): Boolean {
        val (w, h) = screenSize()
        val p = Path()
        when (direction.lowercase()) {
            "up" -> { p.moveTo(w * 0.5f, h * 0.72f); p.lineTo(w * 0.5f, h * 0.28f) }       // content moves up = scroll down
            "down" -> { p.moveTo(w * 0.5f, h * 0.28f); p.lineTo(w * 0.5f, h * 0.72f) }
            "left" -> { p.moveTo(w * 0.85f, h * 0.5f); p.lineTo(w * 0.15f, h * 0.5f) }
            else -> { p.moveTo(w * 0.15f, h * 0.5f); p.lineTo(w * 0.85f, h * 0.5f) }
        }
        return gesture(p, 320)
    }

    suspend fun clickElement(e: UiElement): Boolean {
        val target = ScreenReader.clickableTarget(e.node)
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return tap(e.bounds.exactCenterX(), e.bounds.exactCenterY())
    }

    /** Types text visibly, a few letters at a time, so you can watch it. */
    suspend fun typeInto(e: UiElement?, text: String): Boolean {
        var node = e?.node
        if (node == null || !node.isEditable) {
            node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }
        if (node == null) return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        var ok = false
        val step = maxOf(2, (text.length + 7) / 8)   // ~8 visible updates, whatever the length
        var i = step
        while (true) {
            val part = text.take(i.coerceAtMost(text.length))
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, part)
            }
            ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!ok || part.length >= text.length) break
            overlay.layer.clicker.bubble = "⌨ $part"
            delay(28)
            i += step
        }
        return ok
    }

    fun pressEnter(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            val n = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            return n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return false
    }

    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun home() = performGlobalAction(GLOBAL_ACTION_HOME)

    /** "Close" an app: open Recents and swipe its card away, then go home. */
    suspend fun closeCurrentApp(): Boolean {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        delay(900)
        val (w, h) = screenSize()
        val p = Path().apply { moveTo(w * 0.5f, h * 0.55f); lineTo(w * 0.5f, h * 0.05f) }
        val ok = gesture(p, 250)
        delay(500)
        home()
        return ok
    }

    fun openApp(name: String): AppEntry? {
        val app = AppRepo.find(name) ?: return null
        return if (AppRepo.launch(this, app.pkg)) app else null
    }

    fun openUrl(url: String, pkg: String? = null): Boolean {
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pkg != null) i.setPackage(pkg)
        return try { startActivity(i); true } catch (e: Exception) {
            if (pkg != null) openUrl(url, null) else false
        }
    }

    private var torchOn = false

    /** Flashlight on/off (no camera permission needed for the torch). */
    fun setTorch(on: Boolean?): Boolean {
        return try {
            val cm = getSystemService(android.hardware.camera2.CameraManager::class.java) ?: return false
            val id = cm.cameraIdList.firstOrNull { cid ->
                cm.getCameraCharacteristics(cid).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            torchOn = on ?: !torchOn
            cm.setTorchMode(id, torchOn)
            true
        } catch (e: Exception) { false }
    }

    fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
