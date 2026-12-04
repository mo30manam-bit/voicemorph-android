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

class MainActivity : Activity() {
    private lateinit var status: TextView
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
        statusCard.addView(label("وضعیت اجرای شنیدن زنده", 12f, 0xffaab7cd.toInt()))
        page.addView(statusCard, matchWrap())
        page.addView(space(20))
        page.addView(label("حالت فعال", 19f, Color.WHITE, true))
        page.addView(space(8))
        val modeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
            background = rounded(0xff3d3a70.toInt(), 16)
        }
        modeCard.addView(label("میکروفون گوشی ← هندزفری", 16f, Color.WHITE, true))
        modeCard.addView(space(5))
        modeCard.addView(label("صدای محیط از میکروفون داخلی گوشی دریافت و در هندزفری Soundcore پخش می‌شود.", 12f, 0xffaab7cd.toInt()))
        page.addView(modeCard, matchWrap())
        page.addView(space(16))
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
        val stop = label("■   توقف سرویس", 15f, 0xffffb3bd.toInt(), true).apply {
            gravity = Gravity.CENTER
            setPadding(14, 14, 14, 14)
            background = rounded(0xff301d2b.toInt(), 14)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val command = Intent(this@MainActivity, AudioMonitorService::class.java).apply { action = AudioMonitorService.ACTION_STOP }
                try { startService(command); status.text = "درخواست توقف سرویس ارسال شد" }
                catch (e: Exception) { stopService(Intent(this@MainActivity, AudioMonitorService::class.java)); status.text = "درخواست توقف ارسال شد" }
            }
        }
        page.addView(stop, matchWrap())
        val recordings = label("♫   ضبط‌های من", 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(18, 16, 18, 16)
            background = rounded(0xff176b61.toInt(), 16)
            isClickable = true
            setOnClickListener { startActivity(Intent(this@MainActivity, RecordingsActivity::class.java)) }
        }
        page.addView(recordings, matchWrap())
        page.addView(space(16))
        page.addView(label("ضبط صدا: هنگام فعال بودن شنیدن زنده، دو بار روی هندزفری لمس کن تا ضبط WAV شروع شود؛ دو بار لمس دوباره، ضبط را متوقف و فایل را ذخیره می‌کند. در تنظیمات پیش‌فرض Soundcore، لمس دوباره گوشی راست یا چپ برای این فرمان قابل استفاده است. این نسخه فقط حالت اول را اجرا می‌کند و نشانگر میکروفون هنگام استفاده فعال خواهد بود.", 12f, 0xffaab7cd.toInt()))
        setContentView(scroll)
        refreshServiceState()
    }
    override fun onResume() { super.onResume(); if (::status.isInitialized) refreshServiceState() }
    private fun refreshServiceState() {
        val prefs = getSharedPreferences("voicemorph_state", MODE_PRIVATE)
        status.text = prefs.getString("status", "آماده اجرا") ?: "آماده اجرا"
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
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { status.text = "برای شروع، اجازه میکروفون لازم است"; return }
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) { status.text = "برای انتخاب مسیر صدای Soundcore، اجازه اتصال بلوتوث را فعال کن"; return }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) { status.text = "برای کنترل سرویس در پس‌زمینه، اجازه اعلان VoiceMorph را فعال کن"; return }
            launchMonitor()
        }
    }
    private fun launchMonitor() {
        val intent = Intent(this, AudioMonitorService::class.java).apply { action = AudioMonitorService.ACTION_START; putExtra(AudioMonitorService.EXTRA_MODE, 1) }
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            status.text = "درخواست شروع حالت اول ارسال شد"
        } catch (e: Exception) { status.text = "شروع ناموفق: " + (e.message ?: "محدودیت سیستم") }
    }
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun space(dp: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp) }
    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }
}