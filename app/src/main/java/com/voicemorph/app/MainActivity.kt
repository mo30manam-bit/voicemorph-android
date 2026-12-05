package com.voicemorph.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var recordingSpinner: Spinner
    private lateinit var transcript: EditText
    private lateinit var modelButton: TextView
    private lateinit var liveButton: TextView
    private lateinit var recordButton: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var recordings: List<File> = emptyList()
    private var selectedRecording: File? = null
    private var model: Model? = null
    private var busy = false
    private val prefs by lazy { getSharedPreferences("voicemorph_state", MODE_PRIVATE) }
    private val modelDir get() = File(filesDir, "vosk-model-small-fa-0.5")
    private val recordingDir get() = File(getExternalFilesDir(null), "VoiceMorph/Recordings")

    private val statusRefresh = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                val serviceStatus = prefs.getString("status", null)
                if (!serviceStatus.isNullOrBlank()) status.text = serviceStatus
                val active = prefs.getBoolean("running", false)
                liveButton.text = if (active) "■  توقف انتقال زنده" else "▶  شروع انتقال زنده به هدفون"
                recordButton.text = if (active) "●  شروع / پایان ضبط (یا دو ضربه هندزفری)" else "●  ضبط پس از شروع انتقال فعال می‌شود"
                recordButton.isEnabled = active
                handler.postDelayed(this, 900)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(9, 13, 25)
        window.navigationBarColor = Color.rgb(9, 13, 25)
        buildScreen()
        refreshRecordings()
        updateModelStatus()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(statusRefresh)
        handler.post(statusRefresh)
        refreshRecordings()
    }

    override fun onPause() {
        handler.removeCallbacks(statusRefresh)
        super.onPause()
    }

    private fun buildScreen() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 26)
            setBackgroundColor(0xff090d19.toInt())
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }
        page.addView(label("VOICEMORPH", 26f, Color.WHITE, true))
        page.addView(label("انتقال صدای زنده · ضبط اختیاری · تبدیل آفلاین به متن", 13f, 0xff9ba9c3.toInt()))
        page.addView(space(14))
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(15, 14, 15, 14)
            background = rounded(0xff141d30.toInt(), 16)
        }
        status = label("آماده‌به‌کار", 15f, 0xff64dcb4.toInt(), true)
        statusCard.addView(status)
        statusCard.addView(label("انتقال صدا از میکروفون داخلی گوشی به خروجی بلوتوث؛ میکروفون هندزفری استفاده نمی‌شود.", 12f, 0xffaab7cd.toInt()))
        page.addView(statusCard, matchWrap())
        page.addView(space(18))
        page.addView(label("۱. شنیدن زنده از طریق هندزفری", 17f, Color.WHITE, true))
        page.addView(space(7))
        liveButton = button("▶  شروع انتقال زنده به هدفون", 0xff5b4ddc.toInt()) { requestPermissionsThenStart() }
        page.addView(liveButton, matchWrap())
        page.addView(space(7))
        recordButton = button("●  شروع / پایان ضبط", 0xff176b61.toInt()) { toggleRecording() }
        page.addView(recordButton, matchWrap())
        page.addView(space(5))
        page.addView(label("ضبط فقط با فرمان تو آغاز می‌شود. میان‌بر پروتکل قدیمی هندزفری (فرمان رسانه‌ای دوضربه) نیز حفظ شده است؛ دکمه داخل برنامه همیشه در دسترس است.", 12f, 0xffaab7cd.toInt()))
        page.addView(space(18))
        page.addView(label("۲. آرشیو فایل‌های صوتی", 17f, Color.WHITE, true))
        page.addView(space(6))
        recordingSpinner = Spinner(this)
        page.addView(recordingSpinner, matchWrap())
        page.addView(space(7))
        page.addView(button("↻  تازه‌سازی آرشیو صوتی", 0xff34425d.toInt()) { refreshRecordings() }, matchWrap())
        page.addView(space(18))
        page.addView(label("۳. تبدیل فایل صوتی به متن — کاملاً آفلاین", 17f, Color.WHITE, true))
        page.addView(space(6))
        modelButton = button("دریافت یک‌باره مدل فارسی آفلاین (حدود ۶۰ مگابایت)", 0xff34425d.toInt()) { downloadModel() }
        page.addView(modelButton, matchWrap())
        page.addView(space(7))
        page.addView(button("تبدیل فایل انتخاب‌شده به متن", 0xff176b61.toInt()) { transcribeSelected() }, matchWrap())
        page.addView(space(5))
        page.addView(label("برای بار اول، مدل فارسی دانلود می‌شود؛ بعد از نصب مدل، تبدیل فایل‌های ضبط‌شده بدون اینترنت انجام می‌شود.", 12f, 0xffaab7cd.toInt()))
        page.addView(space(14))
        page.addView(label("متن خروجی", 17f, Color.WHITE, true))
        page.addView(space(6))
        transcript = EditText(this).apply {
            setTextColor(Color.WHITE); setHintTextColor(0xff8795ad.toInt())
            hint = "متن تبدیل‌شده اینجا نمایش داده می‌شود…"
            textSize = 15f; gravity = Gravity.TOP or Gravity.RIGHT; minLines = 8
            setPadding(13, 13, 13, 13); setBackgroundColor(0xff141d30.toInt())
        }
        page.addView(transcript, LinearLayout.LayoutParams(-1, -2).apply { height = 260 })
        page.addView(space(8))
        page.addView(button("ذخیره متن به‌صورت فایل TXT", 0xff176b61.toInt()) { saveTranscript() }, matchWrap())
        page.addView(space(8))
        page.addView(button("آرشیو متن‌های ذخیره‌شده", 0xff34425d.toInt()) {
            startActivity(Intent(this, TranscriptsActivity::class.java))
        }, matchWrap())
        page.addView(space(14))
        page.addView(label("فایل‌های صوتی در پوشه اختصاصی برنامه نگهداری می‌شوند و با حذف برنامه ممکن است پاک شوند؛ برای نگهداری بلندمدت آن‌ها را از پوشه Android/data/com.voicemorph.app/files/VoiceMorph/Recordings کپی کن.", 11f, 0xffaab7cd.toInt()))
        setContentView(scroll)
    }

    private fun requestPermissionsThenStart() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 72) else startMonitor()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 72) {
            val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val btGranted = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            if (micGranted && btGranted) startMonitor()
            else status.text = "برای انتقال صدا، اجازه میکروفون و اتصال بلوتوث لازم است"
        }
    }

    private fun startMonitor() {
        try {
            val intent = Intent(this, AudioMonitorService::class.java).setAction(AudioMonitorService.ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            status.text = "در حال آماده‌سازی انتقال صدا…"
        } catch (e: Exception) { status.text = "شروع انتقال ناموفق: ${e.message ?: "خطا"}" }
    }

    private fun stopMonitor() {
        startService(Intent(this, AudioMonitorService::class.java).setAction(AudioMonitorService.ACTION_STOP))
    }

    private fun toggleRecording() {
        if (!prefs.getBoolean("running", false)) {
            status.text = "ابتدا انتقال زنده را شروع کن"
            return
        }
        startService(Intent(this, AudioMonitorService::class.java).setAction(AudioMonitorService.ACTION_RECORD_TOGGLE))
        status.text = "فرمان ضبط ارسال شد…"
        handler.postDelayed({ refreshRecordings() }, 1200)
    }

    private fun refreshRecordings() {
        recordings = try {
            if (!recordingDir.exists()) emptyList() else recordingDir.listFiles()
                ?.filter { it.isFile && it.extension.equals("wav", true) && it.length() > 44L }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        } catch (_: Exception) { emptyList() }
        val names = if (recordings.isEmpty()) listOf("هنوز فایل صوتی ضبط نشده است") else recordings.map {
            val time = SimpleDateFormat("yyyy/MM/dd  HH:mm", Locale.getDefault()).format(Date(it.lastModified()))
            "${it.name}  ·  $time"
        }
        recordingSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        selectedRecording = recordings.firstOrNull()
    }

    private fun updateModelStatus() {
        modelButton.text = if (File(modelDir, "am/final.mdl").exists() || File(modelDir, "final.mdl").exists())
            "مدل فارسی آفلاین آماده است" else "دریافت یک‌باره مدل فارسی آفلاین (حدود ۶۰ مگابایت)"
    }

    private fun downloadModel() {
        if (busy) return
        if (modelDir.exists() && (File(modelDir, "am/final.mdl").exists() || File(modelDir, "final.mdl").exists())) {
            status.text = "مدل فارسی از قبل نصب است؛ تبدیل آفلاین آماده است"
            return
        }
        busy = true
        modelButton.isEnabled = false
        status.text = "در حال دریافت مدل فارسی؛ برای بار اول اینترنت لازم است…"
        thread(name = "VoiceMorphModelDownload") {
            val zipFile = File(cacheDir, "vosk-fa-model.zip")
            val tempDir = File(filesDir, "vosk-fa-extract")
            try {
                val connection = (URL("https://alphacephei.com/vosk/models/vosk-model-small-fa-0.5.zip").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000; readTimeout = 60000; requestMethod = "GET"
                }
                connection.connect()
                if (connection.responseCode !in 200..299) error("دریافت مدل با کد ${connection.responseCode} ناموفق بود")
                connection.inputStream.use { input -> FileOutputStream(zipFile).use { output ->
                    val buffer = ByteArray(64 * 1024); var total = 0L; var n: Int
                    while (input.read(buffer).also { n = it } >= 0) {
                        if (n == 0) continue
                        output.write(buffer, 0, n); total += n
                        runOnUiThread { status.text = "دریافت مدل فارسی: ${total / (1024 * 1024)} مگابایت…" }
                    }
                } }
                if (tempDir.exists()) tempDir.deleteRecursively()
                tempDir.mkdirs()
                ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zip ->
                    var entry = zip.nextEntry
                    val root = tempDir.canonicalFile
                    while (entry != null) {
                        val target = File(tempDir, entry.name).canonicalFile
                        if (!target.path.startsWith(root.path + File.separator) && target != root) error("مسیر نامعتبر داخل فایل مدل")
                        if (entry.isDirectory) target.mkdirs() else {
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { out ->
                                val buffer = ByteArray(32 * 1024); var n: Int
                                while (zip.read(buffer).also { n = it } > 0) out.write(buffer, 0, n)
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                val modelRoot = findModelRoot(tempDir) ?: error("ساختار مدل فارسی معتبر نیست")
                if (modelDir.exists()) modelDir.deleteRecursively()
                if (!modelRoot.renameTo(modelDir)) {
                    modelRoot.copyRecursively(modelDir, overwrite = true)
                }
                if (!File(modelDir, "am/final.mdl").exists() && !File(modelDir, "final.mdl").exists()) error("فایل اصلی مدل پیدا نشد")
                runOnUiThread {
                    status.text = "مدل فارسی نصب شد؛ از این پس تبدیل فایل‌ها بدون اینترنت انجام می‌شود"
                    updateModelStatus()
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "دریافت/نصب مدل ناموفق بود: ${e.message ?: "خطا"}" }
            } finally {
                zipFile.delete()
                tempDir.deleteRecursively()
                busy = false
                runOnUiThread { modelButton.isEnabled = true }
            }
        }
    }

    private fun findModelRoot(dir: File): File? {
        if (File(dir, "am/final.mdl").exists() || File(dir, "final.mdl").exists()) return dir
        return dir.listFiles()?.filter { it.isDirectory }?.firstNotNullOfOrNull { findModelRoot(it) }
    }

    private fun transcribeSelected() {
        if (busy) return
        val file = recordings.getOrNull(recordingSpinner.selectedItemPosition)
        if (file == null) { status.text = "ابتدا یک فایل صوتی ضبط‌شده انتخاب کن"; return }
        if (!File(modelDir, "am/final.mdl").exists() && !File(modelDir, "final.mdl").exists()) {
            status.text = "ابتدا مدل فارسی آفلاین را دریافت و نصب کن"
            return
        }
        busy = true
        status.text = "در حال تبدیل آفلاین فایل صوتی…"
        thread(name = "VoiceMorphOfflineTranscription") {
            try {
                val engine = model ?: Model(modelDir.absolutePath).also { model = it }
                val resultText = FileInputStream(file).use { input ->
                    val header = ByteArray(44)
                    if (input.read(header) != 44) error("فایل WAV ناقص است")
                    val sampleRate = ByteBuffer.wrap(header, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    val channels = ByteBuffer.wrap(header, 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                    val bits = ByteBuffer.wrap(header, 34, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                    if (channels != 1 || bits != 16 || sampleRate !in 8000..96000) error("فرمت فایل باید WAV تک‌کاناله ۱۶ بیتی باشد")
                    Recognizer(engine, sampleRate.toFloat()).use { recognizer ->
                        val buffer = ByteArray(8192)
                        val pieces = StringBuilder()
                        var n: Int
                        while (input.read(buffer).also { n = it } > 0) {
                            if (n % 2 != 0) n--
                            if (n > 0 && recognizer.acceptWaveForm(buffer, n)) {
                                val part = JSONObject(recognizer.result).optString("text")
                                if (part.isNotBlank()) pieces.append(part).append(' ')
                            }
                        }
                        val final = JSONObject(recognizer.finalResult).optString("text")
                        if (final.isNotBlank()) pieces.append(final)
                        pieces.toString().trim()
                    }
                }
                runOnUiThread {
                    transcript.setText(resultText)
                    transcript.setSelection(transcript.text.length)
                    status.text = if (resultText.isBlank()) "گفتار قابل تشخیصی در فایل پیدا نشد" else "تبدیل آفلاین تمام شد"
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "تبدیل ناموفق بود: ${e.message ?: "خطای موتور آفلاین"}" }
            } finally { busy = false }
        }
    }

    private fun saveTranscript() {
        val body = transcript.text.toString().trim()
        if (body.isBlank()) { status.text = "متنی برای ذخیره وجود ندارد"; return }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        try {
            TranscriptStore.save(this, "VoiceMorph_${stamp}.txt", body)
            status.text = "متن در Documents/VoiceMorph/Transcripts ذخیره شد"
        } catch (e: Exception) { status.text = "ذخیره متن ناموفق: ${e.message}" }
    }

    override fun onDestroy() {
        handler.removeCallbacks(statusRefresh)
        try { model?.close() } catch (_: Exception) {}
        model = null
        super.onDestroy()
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(2, 4, 2, 4)
    }
    private fun space(dp: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp) }
    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun rounded(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat()
    }
    private fun button(textValue: String, color: Int, action: () -> Unit) = TextView(this).apply {
        text = textValue; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(15, 15, 15, 15)
        background = rounded(color, 15); isClickable = true; isFocusable = true
        setSoundEffectsEnabled(false); setOnClickListener { action() }
    }
}