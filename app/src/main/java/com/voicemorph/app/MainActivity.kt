package com.voicemorph.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import android.view.ViewGroup

class MainActivity : Activity() {
    private var selectedMode = 1
    private lateinit var status: TextView
    private lateinit var recordButton: Button
    private lateinit var modeCards: List<View>

    private val modes = listOf(
        "میکروفون گوشی → هندزفری" to "صدای میکروفون داخلی گوشی در Soundcore پخش می‌شود",
        "میکروفون هندزفری → بلندگوی گوشی" to "صدای میکروفون Soundcore از بلندگوی خود گوشی پخش می‌شود",
        "اینترکام دوطرفه هم‌زمان" to "گوشی → هندزفری و هندزفری → بلندگوی گوشی؛ هر دو مسیر هم‌زمان و بدون دکمه مکالمه"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(9, 13, 25)
        window.navigationBarColor = Color.rgb(9, 13, 25)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 28)
            setBackgroundColor(Color.rgb(9, 13, 25))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }
        page.addView(label("VOICEMORPH", 27f, Color.WHITE, true))
        page.addView(label("مانیتور زنده صدای محیط", 14f, 0xff9ba9c3.toInt()))
        page.addView(space(18))
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 14, 16, 14)
            background = rounded(0xff141d30.toInt(), 18)
        }
        status = label("آماده اجرا", 15f, 0xff64dcb4.toInt(), true)
        statusCard.addView(status)
        statusCard.addView(label("برای استفاده، Soundcore را وصل کن و یکی از سه حالت مستقل را انتخاب کن.", 12f, 0xffaab7cd.toInt()))
        page.addView(statusCard, matchWrap())
        page.addView(space(20))
        page.addView(label("مسیر صدا", 19f, Color.WHITE, true))
        page.addView(space(8))
        val modesLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        modeCards = modes.mapIndexed { index, pair ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 15, 16, 15)
                isClickable = true
                isFocusable = true
                setOnClickListener { selectedMode = index + 1; getSharedPreferences("voicemorph_state", MODE_PRIVATE).edit().putInt("mode", selectedMode).apply(); refreshCards() }
            }
            card.addView(label(pair.first, 16f, Color.WHITE, true))
            card.addView(space(4))
            card.addView(label(pair.second, 12f, 0xffaab7cd.toInt()))
            modesLayout.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
            card
        }
        page.addView(modesLayout, matchWrap())
        page.addView(space(12))
        val start = label("▶   شروع شنیدن زنده", 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(18, 17, 18, 17)
            background = rounded(0xff5b4ddc.toInt(), 16)
            isClickable = true
            isFocusable = true
            setOnClickListener { requestAndStart() }
        }
        page.addView(start, matchWrap())
        page.addView(space(10))
        recordButton = Button(this).apply {
            text = "●   شروع ضبط صدا"
            textSize = 15f
            isAllCaps = false
            isEnabled = true
            isClickable = true
            isFocusable = true
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minHeight = 58
            background = rounded(0xff9b3f58.toInt(), 14)
            setOnClickListener {
                val prefs = getSharedPreferences("voicemorph_state", MODE_PRIVATE)
                if (!prefs.getBoolean("running", false)) {
                    status.text = "ابتدا دکمه شروع شنیدن زنده را بزن"
                    Toast.makeText(this@MainActivity, "ابتدا شنیدن زنده را شروع کن", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val command = Intent(this@MainActivity, AudioMonitorService::class.java).apply {
                    action = AudioMonitorService.ACTION_RECORD_TOGGLE
                }
                try {
                    startService(command)
                    status.text = "فرمان ضبط به سرویس ارسال شد؛ وضعیت را در اعلان بررسی کن"
                } catch (e: Exception) {
                    status.text = "ارسال فرمان ضبط ناموفق: " + (e.message ?: "خطای سیستم")
                }
            }
        }
        page.addView(recordButton, matchWrap())
        page.addView(space(12))
        val stop = label("■   توقف سرویس", 15f, 0xffffb3bd.toInt(), true).apply {
            gravity = Gravity.CENTER
            setPadding(14, 14, 14, 14)
            background = rounded(0xff301d2b.toInt(), 14)
            isClickable = true
            setOnClickListener {
                val command = Intent(this@MainActivity, AudioMonitorService::class.java).apply { action = AudioMonitorService.ACTION_STOP }
                try { startService(command); status.text = "درخواست توقف سرویس ارسال شد" }
                catch (e: Exception) { stopService(Intent(this@MainActivity, AudioMonitorService::class.java)); status.text = "درخواست توقف ارسال شد" }
            }
        }
        page.addView(stop, matchWrap())
        page.addView(space(16))
        page.addView(label("نکته: اجرای پس‌زمینه با اعلان دائمی و نشانگر میکروفون اندروید انجام می‌شود. اینترکام دوطرفه به پشتیبانی هم‌زمان HFP/SCO و مسیریابی صوتی گوشی وابسته است و ممکن است روی بعضی گوشی‌ها محدود باشد. هنگام استفاده، صدای محیط فقط با اطلاع و رضایت افراد پخش یا ضبط شود.", 12f, 0xffaab7cd.toInt()))
        setContentView(scroll)
        refreshCards()
        refreshServiceState()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) refreshServiceState()
    }

    private fun refreshServiceState() {
        val prefs = getSharedPreferences("voicemorph_state", MODE_PRIVATE)
        status.text = prefs.getString("status", "آماده اجرا") ?: "آماده اجرا"
        selectedMode = prefs.getInt("mode", selectedMode).coerceIn(1, 3)
        if (::recordButton.isInitialized) {
            val isRecording = prefs.getBoolean("recording", false)
            recordButton.text = if (isRecording) "■   پایان ضبط صدا" else "●   شروع ضبط صدا"
            recordButton.background = rounded(if (isRecording) 0xffb05b36.toInt() else 0xff9b3f58.toInt(), 14)
        }
        refreshCards()
    }

    private fun requestAndStart() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 52) else launchMonitor()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 52) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                status.text = "برای شروع، اجازه میکروفون لازم است"
                return
            }
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                status.text = "برای انتخاب مسیر صدای Soundcore، اجازه اتصال بلوتوث را فعال کن"
                return
            }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                status.text = "برای کنترل سرویس در پس‌زمینه، اجازه اعلان VoiceMorph را فعال کن"
                return
            }
            launchMonitor()
        }
    }

    private fun launchMonitor() {
        val intent = Intent(this, AudioMonitorService::class.java).apply {
            action = AudioMonitorService.ACTION_START
            putExtra(AudioMonitorService.EXTRA_MODE, selectedMode)
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            status.text = "درخواست شروع ارسال شد؛ وضعیت در اعلان نمایش داده می‌شود"
        } catch (e: Exception) {
            status.text = "شروع ناموفق: " + (e.message ?: "محدودیت سیستم")
        }
    }

    private fun refreshCards() {
        if (!::modeCards.isInitialized) return
        modeCards.forEachIndexed { i, v -> v.background = rounded(if (selectedMode == i + 1) 0xff3d3a70.toInt() else 0xff141d30.toInt(), 16) }
    }
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun space(dp: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp) }
    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }
}
