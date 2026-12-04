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
    private var selectedEffect = 0
    private lateinit var status: TextView
    private lateinit var modeCards: List<View>
    private lateinit var effectCards: List<TextView>

    private val modes = listOf(
        "گوشی ← هندزفری" to "میکروفون گوشی، صدای محیط را در Soundcore پخش می‌کند",
        "هندزفری ← گوشی" to "میکروفون Soundcore، صدای محیط را از اسپیکر گوشی پخش می‌کند"
    )
    private val effects = listOf("طبیعی", "زنانه", "مردانه", "جوان", "پیر", "ربات")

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
        statusCard.addView(label("برای استفاده، هندزفری را وصل کن و یکی از مسیرها را انتخاب کن.", 12f, 0xffaab7cd.toInt()))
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
                setOnClickListener { selectedMode = index + 1; refreshCards() }
            }
            card.addView(label(pair.first, 16f, Color.WHITE, true))
            card.addView(space(4))
            card.addView(label(pair.second, 12f, 0xffaab7cd.toInt()))
            modesLayout.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
            card
        }
        page.addView(modesLayout, matchWrap())
        page.addView(space(10))
        page.addView(label("افکت صدا", 19f, Color.WHITE, true))
        page.addView(label("افکت‌های ساده تغییر زیر و بمی؛ اختیاری", 12f, 0xff9ba9c3.toInt()))
        page.addView(space(8))
        val effectsGrid = GridLayout(this).apply { columnCount = 3 }
        effectCards = effects.mapIndexed { index, name ->
            val card = label(name, 13f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                setPadding(8, 15, 8, 15)
                isClickable = true
                isFocusable = true
                setOnClickListener { selectedEffect = index; refreshCards() }
            }
            effectsGrid.addView(card, GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(0, 0, 8, 8)
            })
            card
        }
        page.addView(effectsGrid, matchWrap())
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
        val record = label("●   شروع / پایان ضبط صدا", 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(16, 15, 16, 15)
            background = rounded(0xff9b3f58.toInt(), 14)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val command = Intent(this@MainActivity, AudioMonitorService::class.java).apply { action = AudioMonitorService.ACTION_RECORD_TOGGLE }
                try { startService(command); status.text = "درخواست ضبط ارسال شد" }
                catch (e: Exception) { status.text = "ابتدا شنیدن زنده را شروع کن" }
            }
        }
        page.addView(record, matchWrap())
        page.addView(space(12))
        val stop = label("■   توقف سرویس", 15f, 0xffffb3bd.toInt(), true).apply {
            gravity = Gravity.CENTER
            setPadding(14, 14, 14, 14)
            background = rounded(0xff301d2b.toInt(), 14)
            isClickable = true
            setOnClickListener { stopService(Intent(this@MainActivity, AudioMonitorService::class.java)); status.text = "درخواست توقف ارسال شد" }
        }
        page.addView(stop, matchWrap())
        page.addView(space(16))
        page.addView(label("نکته: اجرای صفحه‌خاموش با اعلان دائمی سیستم انجام می‌شود. حالت هندزفری به گوشی به پشتیبانی میکروفون بلوتوث و مسیریابی صوتی گوشی وابسته است. هنگام استفاده، صدای محیط فقط با اطلاع و رضایت افراد ضبط/پخش شود.", 12f, 0xffaab7cd.toInt()))
        setContentView(scroll)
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
        if (requestCode == 52 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) launchMonitor()
        else status.text = "برای شروع، اجازه میکروفون لازم است"
    }

    private fun launchMonitor() {
        val intent = Intent(this, AudioMonitorService::class.java).apply {
            action = AudioMonitorService.ACTION_START
            putExtra(AudioMonitorService.EXTRA_MODE, selectedMode)
            putExtra(AudioMonitorService.EXTRA_EFFECT, selectedEffect)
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
        effectCards.forEachIndexed { i, v -> v.background = rounded(if (selectedEffect == i) 0xff3d3a70.toInt() else 0xff141d30.toInt(), 12) }
    }
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun space(dp: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp) }
    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }
}
