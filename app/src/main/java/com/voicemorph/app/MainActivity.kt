package com.voicemorph.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.*
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : Activity() {
    @Volatile private var running = false
    @Volatile private var effect = 0
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null
    private lateinit var status: TextView
    private lateinit var startButton: TextView
    private lateinit var effectButtons: List<TextView>
    private lateinit var audioManager: AudioManager
    private var routedDevice: AudioDeviceInfo? = null
    private val rate = 22050

    private data class VoiceEffect(val name: String, val detail: String, val pitch: Double, val tone: Int)

    private val effects = listOf(
        VoiceEffect("طبیعی", "صدای اصلی بدون تغییر", 1.0, 0),
        VoiceEffect("زنانه", "زیرتر و روشن‌تر", 1.28, 1),
        VoiceEffect("مردانه", "بم‌تر و گرم‌تر", 0.78, 2),
        VoiceEffect("جوان", "کمی زیرتر و شفاف‌تر", 1.12, 3),
        VoiceEffect("پیر", "بم‌تر با لرزش ملایم", 0.88, 4),
        VoiceEffect("ربات", "افکت فلزی و دیجیتال", 1.0, 5)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        window.statusBarColor = Color.rgb(9, 13, 25)
        window.navigationBarColor = Color.rgb(9, 13, 25)

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 28)
            setBackgroundColor(Color.rgb(9, 13, 25))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }

        page.addView(label("VOICEMORPH", 27f, Color.WHITE, true, Gravity.START))
        page.addView(label("استودیوی افکت زنده صدا", 14f, Color.rgb(155, 169, 195), false, Gravity.START))
        page.addView(space(18))

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 14, 16, 14)
            background = rounded(Color.rgb(20, 29, 48), 18)
        }
        status = label("آماده اجرا", 15f, Color.rgb(100, 220, 180), true, Gravity.START)
        statusCard.addView(status)
        statusCard.addView(label("خروجی صدا به هندزفری هدایت می‌شود؛ برای بهترین نتیجه، هندزفری بلوتوث را وصل کن.", 12f, Color.rgb(170, 183, 205), false, Gravity.START))
        page.addView(statusCard, matchWrap())
        page.addView(space(22))
        page.addView(label("انتخاب افکت", 19f, Color.WHITE, true, Gravity.START))
        page.addView(label("با انتخاب هر حالت، پردازش همان لحظه تغییر می‌کند.", 12f, Color.rgb(155, 169, 195), false, Gravity.START))
        page.addView(space(10))

        val grid = GridLayout(this).apply { columnCount = 2; useDefaultMargins = false }
        val cards = effects.mapIndexed { index, item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(15, 16, 15, 16)
                isClickable = true
                isFocusable = true
                setOnClickListener { effect = index; refreshEffects() }
            }
            card.addView(label(item.name, 17f, Color.WHITE, true, Gravity.START))
            card.addView(space(4))
            card.addView(label(item.detail, 11f, Color.rgb(170, 183, 205), false, Gravity.START))
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(0, 0, 10, 10)
            }
            grid.addView(card, lp)
            card
        }
        effectButtons = cards
        page.addView(grid, matchWrap())
        page.addView(space(8))

        startButton = label("▶   شروع شنیدن زنده", 16f, Color.WHITE, true, Gravity.CENTER).apply {
            setPadding(18, 17, 18, 17)
            background = rounded(Color.rgb(91, 77, 220), 16)
            isClickable = true
            isFocusable = true
            setOnClickListener { if (running) stopAudio() else requestAndStart() }
        }
        page.addView(startButton, matchWrap())
        page.addView(space(16))
        page.addView(label("نکته مهم", 14f, Color.rgb(255, 202, 120), true, Gravity.START))
        page.addView(label("این نسخه صدای زنده را داخل برنامه پردازش و در هندزفری پخش می‌کند. افکت‌های زنانه و مردانه تغییر زیر و بمی صدا هستند و هنوز تبدیل حرفه‌ای جنسیت یا سن نیستند. تغییر صدای تماس عادی سیم‌کارت در اندروید بدون دسترسی سیستمی امکان‌پذیر نیست.", 12f, Color.rgb(170, 183, 205), false, Gravity.START))
        setContentView(scroll)
        refreshEffects()
    }

    private fun label(textValue: String, size: Float, color: Int, bold: Boolean, gravityValue: Int): TextView =
        TextView(this).apply {
            text = textValue
            textSize = size
            setTextColor(color)
            gravity = gravityValue
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun space(dp: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp) }
    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun refreshEffects() {
        effectButtons.forEachIndexed { index, view ->
            view.background = rounded(
                if (effect == index) Color.rgb(61, 58, 112) else Color.rgb(20, 29, 48),
                16
            )
            view.alpha = if (effect == index) 1f else 0.82f
        }
        if (::status.isInitialized && !running) status.text = "افکت انتخاب‌شده: " + effects[effect].name
    }

    private fun requestAndStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 41)
        } else startAudio()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 41 && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startAudio()
        else Toast.makeText(this, "اجازه میکروفون لازم است", Toast.LENGTH_LONG).show()
    }

    private fun startAudio() {
        if (running) return
        val inSize = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val outSize = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (inSize <= 0 || outSize <= 0) { status.text = "میکروفون در دسترس نیست"; return }

        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                routedDevice = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                routedDevice?.let { audioManager.setCommunicationDevice(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.startBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = true
            }

            val input = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, inSize * 3
            )
            val output = AudioTrack(
                AudioManager.STREAM_VOICE_CALL, rate, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT, outSize * 3, AudioTrack.MODE_STREAM
            )
            if (input.state != AudioRecord.STATE_INITIALIZED || output.state != AudioTrack.STATE_INITIALIZED) {
                input.release(); output.release()
                restoreAudioRoute()
                status.text = "راه‌اندازی میکروفون یا خروجی ناموفق بود"
                return
            }
            recorder = input
            player = output
            input.startRecording()
            output.play()
            running = true
            startButton.text = "■   توقف شنیدن زنده"
            startButton.background = rounded(Color.rgb(190, 65, 85), 16)
            status.text = "در حال پردازش زنده · " + effects[effect].name

            thread(name = "VoiceMorphDSP") {
                val inputBuffer = ShortArray(512)
                val outputBuffer = ShortArray(512)
                val shifter = PitchShifter(rate)
                var low = 0.0
                var tremoloPhase = 0.0
                var robotPhase = 0.0
                while (running) {
                    val count = try { input.read(inputBuffer, 0, inputBuffer.size) } catch (_: Exception) { -1 }
                    if (count > 0) {
                        val selected = effect
                        val profile = effects[selected]
                        for (i in 0 until count) {
                            val raw = inputBuffer[i].toDouble() / 32768.0
                            var sample = if (profile.pitch == 1.0) raw else shifter.process(raw, profile.pitch)
                            low += 0.10 * (sample - low)
                            val high = sample - low
                            sample = when (profile.tone) {
                                1 -> high * 1.55 + low * 0.42
                                2 -> low * 1.55 + high * 0.32
                                3 -> high * 1.32 + low * 0.78
                                4 -> {
                                    tremoloPhase += 2.0 * PI * 4.8 / rate
                                    (low * 1.38 + high * 0.42) * (0.72 + 0.28 * sin(tremoloPhase))
                                }
                                5 -> {
                                    robotPhase += 2.0 * PI * 65.0 / rate
                                    sample * sin(robotPhase) * 1.7
                                }
                                else -> sample
                            }
                            val limited = (sample * 30000.0).toInt().coerceIn(-32768, 32767)
                            outputBuffer[i] = limited.toShort()
                        }
                        try { player?.write(outputBuffer, 0, count) } catch (_: Exception) { running = false }
                    }
                }
            }
        } catch (e: Exception) {
            stopAudio()
            status.text = "خطا در راه‌اندازی صدا: " + (e.message ?: "نامشخص")
        }
    }

    private fun restoreAudioRoute() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audioManager.clearCommunicationDevice()
            else {
                @Suppress("DEPRECATION")
                audioManager.stopBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = false
            }
            audioManager.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {}
    }

    private fun stopAudio() {
        running = false
        try { recorder?.stop() } catch (_: Exception) {}
        try { player?.pause(); player?.flush(); player?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        recorder = null
        player = null
        restoreAudioRoute()
        if (::startButton.isInitialized) {
            startButton.text = "▶   شروع شنیدن زنده"
            startButton.background = rounded(Color.rgb(91, 77, 220), 16)
        }
        if (::status.isInitialized) status.text = "متوقف شد"
    }

    override fun onDestroy() {
        stopAudio()
        super.onDestroy()
    }

    private class PitchShifter(sampleRate: Int) {
        private val buffer = DoubleArray(8192)
        private var writeIndex = 0
        private var phase = 0.0
        private val minDelay = (sampleRate * 0.020).toInt()
        private val range = (sampleRate * 0.050).toInt()

        fun process(input: Double, ratio: Double): Double {
            buffer[writeIndex] = input
            val p1 = phase
            val p2 = (phase + 0.5) % 1.0
            val d1 = if (ratio >= 1.0) minDelay + (1.0 - p1) * range else minDelay + p1 * range
            val d2 = if (ratio >= 1.0) minDelay + (1.0 - p2) * range else minDelay + p2 * range
            val a = readDelay(d1)
            val b = readDelay(d2)
            val wa = 0.5 - 0.5 * cos(2.0 * PI * p1)
            val result = a * wa + b * (1.0 - wa)

            phase += abs(1.0 - ratio) / range
            if (phase >= 1.0) phase -= 1.0
            writeIndex = (writeIndex + 1) % buffer.size
            return result
        }

        private fun readDelay(delay: Double): Double {
            var position = writeIndex - delay
            while (position < 0) position += buffer.size
            val index = position.toInt() % buffer.size
            val next = (index + 1) % buffer.size
            val fraction = position - position.toInt()
            return buffer[index] * (1.0 - fraction) + buffer[next] * fraction
        }
    }
}
