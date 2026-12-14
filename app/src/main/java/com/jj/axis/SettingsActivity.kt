package com.jj.axis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private val scope = kotlinx.coroutines.MainScope()
    private lateinit var checklist: TextView
    private val d by lazy { resources.displayMetrics.density }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Store.init(this)
        Vocab.init(prefs)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (40 * d).toInt(), (20 * d).toInt(), (40 * d).toInt())
            setBackgroundColor(0xFF05070D.toInt())
        }
        fun header(t: String) = TextView(this).apply {
            text = t; setTextColor(0xFF5AB0FF.toInt()); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (22 * d).toInt(), 0, (6 * d).toInt())
        }
        fun note(t: String) = TextView(this).apply { text = t; setTextColor(0xFF9FB4D9.toInt()); textSize = 13f }
        fun field(value: String, hintText: String, secret: Boolean = false) = EditText(this).apply {
            setText(value); hint = hintText; setTextColor(Color.WHITE); setHintTextColor(0xFF55627A.toInt())
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
        }
        fun button(t: String, onClick: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { onClick() } }
        fun switch(t: String, v: Boolean, on: (Boolean) -> Unit) = Switch(this).apply {
            text = t; isChecked = v; setTextColor(Color.WHITE); textSize = 15f
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            setOnCheckedChangeListener { _, c -> on(c) }
        }

        col.addView(TextView(this).apply { text = "Axis Settings"; setTextColor(Color.WHITE); textSize = 26f; typeface = Typeface.DEFAULT_BOLD })
        checklist = note("")
        col.addView(checklist)

        col.addView(header("1 · SETUP (isang beses lang)"))
        col.addView(button("Payagan ang mic") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 9)
        })
        col.addView(note("Kung naka-gray ang Axis Agent sa Accessibility: buksan muna ang App info → ⋮ (taas-kanan) → \"Allow restricted settings\"."))
        col.addView(button("App info (Allow restricted settings)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })
        col.addView(button("I-on ang Axis Agent (Accessibility)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(button("Battery: huwag i-optimize ang Axis") {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (e: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        })

        col.addView(header("2 · GEMINI"))
        col.addView(note("Kumuha ng libreng API key sa aistudio.google.com → Get API key."))
        val key = field(prefs.apiKey, "Gemini API key", secret = true)
        val model = field(prefs.model, "Model (default: gemini-3.5-flash-lite)")
        col.addView(key); col.addView(model)
        val testOut = note("")
        col.addView(button("I-test ang Gemini") {
            prefs.apiKey = key.text.toString()
            prefs.model = model.text.toString()
            testOut.text = "Sinusubukan…"
            scope.launch {
                testOut.text = try {
                    val r = Gemini(prefs.apiKey, prefs.model) { m -> prefs.model = m }
                        .askJson("Reply only JSON.", "Return {\"ok\":true,\"say\":\"Handa na si Axis\"}")
                    model.setText(prefs.model)
                    "✅ Gumagana (${prefs.model}) · ${Gemini.lastMs} ms: ${r.optString("say")}"
                } catch (e: Exception) {
                    "❌ ${e.message}"
                }
            }
        })
        col.addView(testOut)

        col.addView(header("3 · IKAW"))
        val name = field(prefs.userName, "Pangalan mo (hal. JJ)")
        col.addView(name)
        val lang = field(prefs.language, "Voice language para sa Google speech (en-PH, en-US)")
        col.addView(lang)

        col.addView(header("OFFLINE VOICE (English)"))
        col.addView(note("Para gumana ang voice kahit walang internet. Gamitin habang may Wi-Fi."))
        val offOut = note("")
        col.addView(button("I-download ang English offline voice") {
            if (android.os.Build.VERSION.SDK_INT >= 33 && android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
                try {
                    val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                    val rec = android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                    rec.triggerModelDownload(i)
                    offOut.text = "⬇ Sinimulan ang download. Tingnan ang notification ng Google. Pag tapos na, gagana na ang voice offline."
                    offOut.postDelayed({ rec.destroy() }, 4000)
                } catch (e: Exception) {
                    offOut.text = "Hindi ma-trigger dito (${e.message}). Gamitin ang manual na paraan sa ibaba."
                }
            } else {
                offOut.text = "Walang on-device voice sa phone na ito mula sa Axis. Gamitin ang manual na paraan sa ibaba."
            }
        })
        col.addView(offOut)
        col.addView(button("Manual: buksan ang Google voice settings") {
            val tries = listOf(
                Intent("com.google.android.googlequicksearchbox.action.PRIVACY_ADVISOR"),
                Intent().setClassName("com.google.android.googlequicksearchbox", "com.google.android.apps.gsa.settingsui.VoiceSearchPreferences"),
                Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
                Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
            )
            val ok = tries.drop(1).any { i -> try { startActivity(i); true } catch (e: Exception) { false } }
            if (!ok) Toast.makeText(this, "Buksan: Google app → Settings → Voice → Offline speech recognition → English (US)", Toast.LENGTH_LONG).show()
        })
        col.addView(note("Manual: Google app → profile → Settings → Voice → Offline speech recognition → English (US) → Download."))

        col.addView(header("BOSES"))
        col.addView(switch("Gemini ang makikinig (mas tumpak sa Taglish at English words)", prefs.geminiVoice) { prefs.geminiVoice = it })
        col.addView(note("Naka-on: nire-record ang boses mo mula sa pagpindot, kaya walang nawawalang salita. Naka-off o offline: Google speech."))
        col.addView(note("Mga salitang madalas mamali ang dinig — isa bawat linya, \"mali = tama\" (hal. \"massenger = Messenger\"):"))
        val fixes = field(prefs.corrections, "you tube = YouTube").apply { isSingleLine = false; minLines = 3 }
        col.addView(fixes)
        col.addView(button("I-save ang mga pagwawasto") { prefs.corrections = fixes.text.toString(); Toast.makeText(this, "Na-save", Toast.LENGTH_SHORT).show() })

        col.addView(header("BOSES NI AXIS (pagsasalita)"))
        col.addView(note("Para hindi robot: gamitin ang Google voices. Kung kulang ang boses, i-install/i-update ang \"Speech Recognition & Synthesis from Google\" sa Play Store at i-download ang Filipino at English voice data."))
        fun voicePicker(fil: Boolean) {
            val svc = AxisAccessibilityService.instance
            if (svc == null) { Toast.makeText(this, "I-on muna ang Axis Agent", Toast.LENGTH_SHORT).show(); return }
            val list = svc.availableVoices().filter { v ->
                val tag = v.locale.toLanguageTag().lowercase()
                if (fil) tag.startsWith("fil") || tag.startsWith("tl") else tag.startsWith("en")
            }
            if (list.isEmpty()) {
                Toast.makeText(this, if (fil) "Walang Filipino voice. I-download sa Google TTS settings." else "Walang English voice.", Toast.LENGTH_LONG).show()
                try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) } catch (_: Exception) {}
                return
            }
            val labels = list.map { v ->
                val q = when { v.quality >= 500 -> "★★★"; v.quality >= 400 -> "★★"; else -> "★" }
                "$q ${v.locale.displayName} · ${v.name.substringAfterLast('-').take(10)}${if (v.isNetworkConnectionRequired) " (online)" else ""}"
            }.toTypedArray()
            android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(if (fil) "Boses sa Tagalog/Taglish" else "Boses sa English")
                .setItems(labels) { _, i ->
                    if (fil) prefs.ttsVoiceFil = list[i].name else prefs.ttsVoiceEn = list[i].name
                    svc.speakNow(if (fil) "Magandang gabi, ${prefs.userName}! Ako si Axis. Ano ang gagawin natin?" else "Hi ${prefs.userName}, I'm Axis. What should we do?")
                }.show()
        }
        col.addView(button("Pumili ng boses sa Tagalog / Taglish") { voicePicker(true) })
        col.addView(button("Pumili ng boses sa English") { voicePicker(false) })
        col.addView(button("Bilis ng pagsasalita: normal / mabilis / mabagal") {
            prefs.ttsRate = when { prefs.ttsRate < 1.0f -> 1.05f; prefs.ttsRate < 1.2f -> 1.25f; else -> 0.9f }
            AxisAccessibilityService.instance?.speakNow("Ganito na ang bilis ng pagsasalita ko.")
        })

        col.addView(header("PAANO MAG-UTOS"))
        col.addView(note("I-hold ang ◉ bubble (o ang core sa home) habang nagsasalita, bitawan kapag tapos. I-tap ang core para mag-type."))
        col.addView(switch("\"Hey Axis\" — hands-free (habang naka-on ang screen)", prefs.wakeWord) {
            prefs.wakeWord = it
            AxisAccessibilityService.instance?.refreshWake()
        })
        col.addView(note("Sabihin: \"Hey Axis, open YouTube\" o \"Hey Axis\" → hintayin ang vibrate → sabihin ang utos. Gumagana offline (kailangan ang English offline voice), may internet, at may API. Gumagamit ito ng mic at kaunting battery; tumitigil kapag naka-lock ang screen."))

        col.addView(header("4 · AGENT"))
        col.addView(switch("Vision: ipakita kay Gemini ang screenshot (mas tumpak sa icons, medyo mas mabagal)", prefs.vision) { prefs.vision = it })
        col.addView(button("Burahin ang mga natutunang utos (${Store.learnedCount()})") { Store.clearLearned(); Toast.makeText(this, "Nabura", Toast.LENGTH_SHORT).show() })
        col.addView(switch("Confirm muna bago mag-send/post (sabihin \"go send it\")", prefs.confirmSend) { prefs.confirmSend = it })
        col.addView(switch("Magsalita kapag pinabasa o tinanong (hal. \"read the message\", \"what time is it\")", prefs.speakReplies) { prefs.speakReplies = it })
        col.addView(switch("Floating mic bubble sa ibang apps", prefs.showBubble) {
            prefs.showBubble = it
            AxisAccessibilityService.instance?.refreshBubble()
        })

        col.addView(View(this), LinearLayout.LayoutParams(1, (18 * d).toInt()))
        col.addView(button("I-save") {
            prefs.apiKey = key.text.toString()
            prefs.model = model.text.toString()
            prefs.userName = name.text.toString()
            prefs.language = lang.text.toString().trim().ifEmpty { "fil-PH" }
            Toast.makeText(this, "Na-save", Toast.LENGTH_SHORT).show()
            refresh()
        })

        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF05070D.toInt()); addView(col) })
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        fun mark(ok: Boolean) = if (ok) "✅" else "⬜"
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        checklist.text = """
            ${mark(mic)} Mic
            ${mark(AxisAccessibilityService.instance != null)} Axis Agent (Accessibility)
            ${mark(prefs.apiKey.isNotBlank())} Gemini API key
        """.trimIndent()
    }
}
