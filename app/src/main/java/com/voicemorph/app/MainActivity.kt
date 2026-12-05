package com.voicemorph.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var transcript: EditText
    private lateinit var status: TextView
    private lateinit var language: Spinner
    private lateinit var speechToggle: CheckBox
    private var speechToTextEnabled = true
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var restarting = false
    private var baseText = ""
    private var previousSystemVolume: Int? = null
    private val handler = Handler(Looper.getMainLooper())
    private val languages = arrayOf("فارسی", "English")
    private val languageTags = arrayOf("fa-IR", "en-US")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(9, 13, 25)
        window.navigationBarColor = Color.rgb(9, 13, 25)
        buildScreen()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "سرویس تشخیص گفتار روی این گوشی در دسترس نیست"
        }
    }

    private fun buildScreen() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 22, 20, 24)
            setBackgroundColor(Color.rgb(9, 13, 25))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }
        page.addView(label("VOICE TEXT", 27f, Color.WHITE, true))
        page.addView(label("تبدیل مکالمه حضوری به متن", 15f, 0xff9ba9c3.toInt()))
        page.addView(space(18))
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 14, 16, 14)
            background = rounded(0xff141d30.toInt(), 16)
        }
        status = label("آماده شنیدن", 15f, 0xff64dcb4.toInt(), true)
        statusCard.addView(status)
        statusCard.addView(label("فقط متن ذخیره می‌شود؛ هیچ فایل صوتی ضبط یا نگهداری نمی‌شود.", 12f, 0xffaab7cd.toInt()))
        page.addView(statusCard, matchWrap())
        page.addView(space(18))
        page.addView(label("زبان تشخیص گفتار", 14f, Color.WHITE, true))
        language = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, languages)
        }
        page.addView(language, matchWrap())
        page.addView(space(8))
        speechToggle = CheckBox(this).apply {
            text = "تبدیل گفتار به متن روشن باشد"
            setTextColor(Color.WHITE)
            textSize = 14f
            isChecked = true
            setSoundEffectsEnabled(false)
            setOnCheckedChangeListener { _, enabled -> setSpeechRecognitionEnabled(enabled) }
        }
        page.addView(speechToggle, matchWrap())
        page.addView(label("وقتی این گزینه خاموش باشد، پردازش گفتار متوقف می‌شود و متنی تولید نمی‌شود.", 12f, 0xffaab7cd.toInt()))
        page.addView(space(12))
        val start = button("●   شروع تبدیل گفتار به متن", 0xff5b4ddc.toInt()) { requestMicAndStart() }
        page.addView(start, matchWrap())
        page.addView(space(8))
        page.addView(button("■   توقف شنیدن", 0xff873b50.toInt()) { stopListening("شنیدن متوقف شد") }, matchWrap())
        page.addView(space(18))
        page.addView(label("متن مکالمه", 18f, Color.WHITE, true))
        page.addView(space(7))
        transcript = EditText(this).apply {
            setTextColor(Color.WHITE)
            setHintTextColor(0xff8795ad.toInt())
            hint = "متن تشخیص داده‌شده اینجا نمایش داده می‌شود. می‌توانی آن را ویرایش کنی…"
            textSize = 16f
            gravity = Gravity.TOP or Gravity.RIGHT
            minLines = 10
            setPadding(14, 14, 14, 14)
            setBackgroundColor(0xff141d30.toInt())
        }
        page.addView(transcript, LinearLayout.LayoutParams(-1, 0, 1f).apply { height = 340 })
        page.addView(space(10))
        page.addView(button("ذخیره به‌صورت فایل TXT", 0xff176b61.toInt()) { saveTranscript() }, matchWrap())
        page.addView(space(8))
        page.addView(button("آرشیو متن‌های ذخیره‌شده", 0xff34425d.toInt()) {
            startActivity(Intent(this, TranscriptsActivity::class.java))
        }, matchWrap())
        page.addView(space(14))
        page.addView(label("نکته: کیفیت و امکان تشخیص آفلاین به سرویس گفتار نصب‌شده روی گوشی و بسته‌های زبان آن بستگی دارد؛ ممکن است اینترنت لازم باشد. زبان فارسی و انگلیسی را جداگانه انتخاب کن.", 12f, 0xffaab7cd.toInt()))
        setContentView(scroll)
    }

    private fun requestMicAndStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 71)
        } else startListening()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 71) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startListening()
            else status.text = "برای تبدیل گفتار به متن، اجازه میکروفون لازم است"
        }
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "سرویس تشخیص گفتار در دسترس نیست"
            return
        }
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { speech ->
                    speech.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) { if (speechToTextEnabled) status.text = "در حال شنیدن مکالمه…" }
                        override fun onBeginningOfSpeech() { status.text = "صدای گفتار دریافت شد…" }
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() { status.text = "در حال پردازش گفتار…" }
                        override fun onError(error: Int) {
                            if (!listening || !speechToTextEnabled) return
                            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                                scheduleRestart(350)
                            } else if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                                scheduleRestart(700)
                            } else {
                                listening = false
                                restoreSystemSounds()
                                status.text = "تشخیص گفتار متوقف شد (کد خطا: $error)"
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                            if (words.isNotBlank()) {
                                baseText = joinText(baseText, words)
                                showTranscript(baseText)
                            }
                            if (listening && speechToTextEnabled) scheduleRestart(250)
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                            if (partial.isNotBlank()) showTranscript(joinText(baseText, partial))
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            }
            listening = true
            baseText = transcript.text.toString()
            if (speechToTextEnabled) {
                muteSystemSounds()
                beginRecognition()
            } else {
                status.text = "جلسه فعال است؛ تبدیل گفتار به متن خاموش است"
            }
        } catch (e: Exception) {
            listening = false
            restoreSystemSounds()
            status.text = "شروع تشخیص ناموفق بود: ${e.message ?: "خطای سرویس"}"
        }
    }

    private fun beginRecognition() {
        if (!listening || !speechToTextEnabled) return
        try {
            val tag = languageTags[language.selectedItemPosition.coerceIn(0, 1)]
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            listening = false
            restoreSystemSounds()
            status.text = "اجرای تشخیص گفتار ناموفق بود: ${e.message ?: "خطا"}"
        }
    }

    private fun setSpeechRecognitionEnabled(enabled: Boolean) {
        speechToTextEnabled = enabled
        if (!listening) {
            status.text = if (enabled) "آماده شنیدن" else "تبدیل گفتار به متن خاموش است"
            return
        }
        handler.removeCallbacksAndMessages(null)
        restarting = false
        if (enabled) {
            muteSystemSounds()
            status.text = "تبدیل گفتار به متن فعال شد"
            beginRecognition()
        } else {
            try { recognizer?.cancel() } catch (_: Exception) {}
            restoreSystemSounds()
            status.text = "جلسه فعال است؛ تبدیل گفتار به متن خاموش است"
        }
    }

    private fun scheduleRestart(delay: Long) {
        if (!listening || restarting) return
        restarting = true
        handler.postDelayed({
            restarting = false
            if (listening) beginRecognition()
        }, delay)
    }

    private fun joinText(old: String, next: String): String =
        if (old.isBlank()) next.trim() else old.trimEnd() + "\n" + next.trim()

    private fun showTranscript(value: String) {
        transcript.setText(value)
        transcript.setSelection(transcript.text.length)
    }

    private fun muteSystemSounds() {
        if (previousSystemVolume != null) return
        try {
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            previousSystemVolume = audio.getStreamVolume(AudioManager.STREAM_SYSTEM)
            audio.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
        } catch (_: Exception) {
            previousSystemVolume = null
        }
    }

    private fun restoreSystemSounds() {
        val oldVolume = previousSystemVolume ?: return
        previousSystemVolume = null
        try {
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_SYSTEM)
            audio.setStreamVolume(AudioManager.STREAM_SYSTEM, oldVolume.coerceIn(0, maxVolume), 0)
        } catch (_: Exception) {}
    }

    private fun stopListening(message: String) {
        listening = false
        restarting = false
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.stopListening() } catch (_: Exception) {}
        try { recognizer?.cancel() } catch (_: Exception) {}
        restoreSystemSounds()
        status.text = message
    }

    private fun saveTranscript() {
        val body = transcript.text.toString().trim()
        if (body.isBlank()) {
            Toast.makeText(this, "متنی برای ذخیره وجود ندارد", Toast.LENGTH_SHORT).show()
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "Conversation_$stamp.txt"
        try {
            val uri = TranscriptStore.save(this, name, body)
            Toast.makeText(this, "فایل متنی ذخیره شد", Toast.LENGTH_LONG).show()
            status.text = "ذخیره شد: Documents/VoiceMorph/Transcripts"
        } catch (e: Exception) {
            status.text = "ذخیره فایل ناموفق بود: ${e.message ?: "خطا"}"
        }
    }

    override fun onPause() {
        if (listening) stopListening("شنیدن با خروج از صفحه متوقف شد")
        super.onPause()
    }

    override fun onDestroy() {
        stopListening("آماده شنیدن")
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        super.onDestroy()
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun space(dp: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp) }
    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun rounded(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat()
    }
    private fun button(textValue: String, color: Int, action: () -> Unit) = TextView(this).apply {
        text = textValue; textSize = 15f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(16, 16, 16, 16)
        background = rounded(color, 15); isClickable = true; isFocusable = true
        setSoundEffectsEnabled(false)
        setOnClickListener { action() }
    }
}
