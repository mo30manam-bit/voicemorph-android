package com.voicemorph.app

import android.app.*
import android.content.Intent
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.PowerManager
import kotlin.concurrent.thread
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AudioMonitorService : Service() {
    companion object {
        const val ACTION_START = "com.voicemorph.app.START_MONITOR"
        const val ACTION_STOP = "com.voicemorph.app.STOP_MONITOR"
        const val ACTION_RECORD_TOGGLE = "com.voicemorph.app.RECORD_TOGGLE"
        const val ACTION_PAUSE_TOGGLE = "com.voicemorph.app.PAUSE_TOGGLE"
        const val EXTRA_MODE = "audio_mode"
        private const val CHANNEL = "voicemorph_monitor"
        private const val NOTIFICATION_ID = 4102
    }

    @Volatile private var running = false
    @Volatile private var paused = false
    private var recorder: AudioRecord? = null
    private var headsetRecorder: AudioRecord? = null
    private var player: AudioTrack? = null
    private var headsetPlayer: AudioTrack? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var restartAttempts = 0
    private lateinit var manager: AudioManager
    private var mediaSession: MediaSession? = null
    private val main = Handler(Looper.getMainLooper())
    private var mode = 1
    private var recordingFile: RandomAccessFile? = null
    private var recordingBytes = 0L
    @Volatile private var recording = false
    @Volatile private var failureHandling = false
    private var echoCanceler: AcousticEchoCanceler? = null
    private var pendingTaps = 0
    private var holdTriggered = false
    private var tapResolver: Runnable? = null
    private var holdResolver: Runnable? = null
    private val rate = 48000

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "VoiceMorph audio monitor", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Visible status and stop control for live audio"
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        createMediaSession()
    }

    private fun createMediaSession() {
        mediaSession = MediaSession(this, "VoiceMorph").apply {
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { resumeAudio() }
                override fun onPause() { pauseAudio() }
                override fun onStop() { stopFromControl() }
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event = mediaButtonIntent.getParcelableExtra<android.view.KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                    val code = event.keyCode
                    val supported = code == android.view.KeyEvent.KEYCODE_HEADSETHOOK || code == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == android.view.KeyEvent.KEYCODE_MEDIA_PLAY || code == android.view.KeyEvent.KEYCODE_MEDIA_PAUSE || code == android.view.KeyEvent.KEYCODE_MEDIA_NEXT
                    if (!supported) return super.onMediaButtonEvent(mediaButtonIntent)
                    if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        if (pendingTaps == 2) {
                            tapResolver?.let { main.removeCallbacks(it) }
                            holdTriggered = false
                            holdResolver = Runnable { holdTriggered = true; switchMode(); pendingTaps = 0 }
                            main.postDelayed(holdResolver!!, 700)
                        }
                        return true
                    }
                    if (event.action == android.view.KeyEvent.ACTION_UP) {
                        holdResolver?.let { main.removeCallbacks(it) }
                        holdResolver = null
                        if (holdTriggered) { holdTriggered = false; return true }
                        pendingTaps++
                        tapResolver?.let { main.removeCallbacks(it) }
                        tapResolver = Runnable {
                            when (pendingTaps) {
                                1 -> if (running) { if (paused) resumeAudio() else pauseAudio() }
                                2 -> if (running) { if (recording) finishRecording() else beginRecording() }
                            }
                            pendingTaps = 0
                        }
                        main.postDelayed(tapResolver!!, 380)
                        return true
                    }
                    return true
                }
            })
            isActive = true
            updatePlaybackState()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAudio()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RECORD_TOGGLE -> { if (running) { if (recording) finishRecording() else beginRecording() } else notifyStatus("ابتدا شنیدن زنده را شروع کن") }
            ACTION_PAUSE_TOGGLE -> { if (running) { if (paused) resumeAudio() else pauseAudio() } }
            ACTION_START -> {
                val requestedMode = intent.getIntExtra(EXTRA_MODE, 1).coerceIn(1, 3)
                if (running && requestedMode == mode) return START_STICKY
                if (running) stopAudio()
                mode = requestedMode
                val title = when (mode) { 1 -> "Phone microphone → headset"; 2 -> "Headset microphone → phone speaker"; else -> "Two-way hands-free intercom" }
                startForegroundCompat(notification("Starting: $title"))
                startAudio()
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIFICATION_ID, n)
    }

    private fun notification(message: String): Notification {
        val stop = Intent(this, AudioMonitorService::class.java).setAction(ACTION_STOP)
        val pause = Intent(this, AudioMonitorService::class.java).setAction(ACTION_PAUSE_TOGGLE)
        val stopPending = PendingIntent.getService(this, 7, stop, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val pausePending = PendingIntent.getService(this, 8, pause, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPending = PendingIntent.getActivity(this, 9, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("VoiceMorph · Live audio")
            .setContentText(message)
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (paused) "ادامه" else "مکث", pausePending).build())
            .addAction(Notification.Action.Builder(null, "توقف", stopPending).build())
            .build()
    }

    private fun notifyStatus(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(message))
    }

    private fun startAudio() {
        try {
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val btIn = inputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
            val btOut = if (Build.VERSION.SDK_INT >= 31) {
                manager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                }
            } else outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

            if (mode in 1..3 && btOut == null) throw IllegalStateException("هندزفری بلوتوث با مسیر مکالمه (HFP/SCO) پیدا نشد")
            if (mode in 2..3 && btIn == null) throw IllegalStateException("میکروفون هندزفری در پروفایل مکالمه در دسترس نیست")

            if (btOut != null && Build.VERSION.SDK_INT >= 31) {
                if (!manager.setCommunicationDevice(btOut)) throw IllegalStateException("فعال‌سازی مسیر ارتباطی بلوتوث ناموفق بود")
            } else if (btOut != null) {
                @Suppress("DEPRECATION")
                manager.startBluetoothSco()
                @Suppress("DEPRECATION")
                manager.isBluetoothScoOn = true
            }

            val minIn = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val minOut = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minIn <= 0 || minOut <= 0) throw IllegalStateException("Audio buffer unavailable")
            val bufferIn = maxOf(minIn * 4, 8192)
            val bufferOut = maxOf(minOut * 4, 8192)
            val formatIn = AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val formatOut = AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?: throw IllegalStateException("بلندگوی داخلی گوشی پیدا نشد")

            if (mode == 3) {
                val phoneMic = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    ?: throw IllegalStateException("میکروفون داخلی گوشی پیدا نشد")
                val phoneInput = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(formatIn).setBufferSizeInBytes(bufferIn).build()
                val headsetInput = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                    .setAudioFormat(formatIn).setBufferSizeInBytes(bufferIn).build()
                val phoneOutput = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(formatOut).setBufferSizeInBytes(bufferOut).setTransferMode(AudioTrack.MODE_STREAM).build()
                val headsetOutput = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(formatOut).setBufferSizeInBytes(bufferOut).setTransferMode(AudioTrack.MODE_STREAM).build()
                val ok = phoneInput.setPreferredDevice(phoneMic) &&
                    headsetInput.setPreferredDevice(btIn) &&
                    phoneOutput.setPreferredDevice(speaker) &&
                    headsetOutput.setPreferredDevice(btOut)
                if (!ok || phoneInput.state != AudioRecord.STATE_INITIALIZED ||
                    headsetInput.state != AudioRecord.STATE_INITIALIZED ||
                    phoneOutput.state != AudioTrack.STATE_INITIALIZED ||
                    headsetOutput.state != AudioTrack.STATE_INITIALIZED) {
                    phoneInput.release(); headsetInput.release(); phoneOutput.release(); headsetOutput.release()
                    throw IllegalStateException("اندروید این گوشی اجازه مسیریابی هم‌زمان میکروفون گوشی، میکروفون هندزفری و دو خروجی را نداد")
                }
                recorder = phoneInput
                headsetRecorder = headsetInput
                player = phoneOutput
                headsetPlayer = headsetOutput
                try {
                    if (AcousticEchoCanceler.isAvailable()) {
                        echoCanceler = AcousticEchoCanceler.create(phoneInput.audioSessionId)?.apply { enabled = true }
                    }
                } catch (_: Exception) {}
                phoneInput.startRecording()
                headsetInput.startRecording()
                phoneOutput.play()
                headsetOutput.play()
            } else {
                val input = AudioRecord.Builder()
                    .setAudioSource(if (mode == 2) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(formatIn).setBufferSizeInBytes(bufferIn).build()
                val preferredInput = if (mode == 2) btIn else inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                if (preferredInput == null || !input.setPreferredDevice(preferredInput)) {
                    input.release()
                    throw IllegalStateException(if (mode == 2) "انتخاب میکروفون هندزفری توسط اندروید رد شد" else "انتخاب میکروفون داخلی گوشی ناموفق بود")
                }
                val output = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(formatOut).setBufferSizeInBytes(bufferOut).setTransferMode(AudioTrack.MODE_STREAM).build()
                val target = if (mode == 1) btOut else speaker
                if (!output.setPreferredDevice(target)) {
                    input.release(); output.release()
                    throw IllegalStateException("انتخاب خروجی صوتی ناموفق بود")
                }
                if (input.state != AudioRecord.STATE_INITIALIZED || output.state != AudioTrack.STATE_INITIALIZED) {
                    input.release(); output.release()
                    throw IllegalStateException("راه‌اندازی دستگاه صوتی ناموفق بود")
                }
                recorder = input
                player = output
                input.startRecording()
                output.play()
            }

            running = true
            paused = false
            failureHandling = false
            restartAttempts = 0
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (wakeLock == null) wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceMorph::AudioMonitor")
            if (wakeLock?.isHeld != true) wakeLock?.acquire()
            updatePlaybackState()
            notifyStatus(when (mode) {
                1 -> "فعال: میکروفون گوشی → هندزفری"
                2 -> "فعال: میکروفون هندزفری → بلندگوی گوشی"
                else -> "اینترکام دوطرفه فعال؛ هر دو مسیر هم‌زمان"
            })
            if (mode == 3) {
                val phoneIn = recorder!!
                val headsetIn = headsetRecorder!!
                val phoneOut = player!!
                val headsetOut = headsetPlayer!!
                thread(name = "VoiceMorphPhoneToHeadset", isDaemon = true) { intercomLoop(phoneIn, headsetOut, true) }
                thread(name = "VoiceMorphHeadsetToPhone", isDaemon = true) { intercomLoop(headsetIn, phoneOut, false) }
            } else {
                thread(name = "VoiceMorphAudio", isDaemon = true) { audioLoop(recorder!!, player!!) }
            }
        } catch (e: Exception) {
            notifyStatus("شروع ناموفق: ${e.message ?: "مسیر صوتی در دسترس نیست"}")
            stopAudio()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun audioLoop(input: AudioRecord, output: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val src = ShortArray(1024)
        while (running && recorder === input) {
            if (paused) { try { Thread.sleep(35) } catch (_: InterruptedException) {}; continue }
            val n = input.read(src, 0, src.size, AudioRecord.READ_BLOCKING)
            if (n > 0) {
                if (recording) writeRecording(src, n)
                val written = output.write(src, 0, n, AudioTrack.WRITE_BLOCKING)
                if (written < 0) { handleAudioFailure(); return }
            } else if (n < 0) { handleAudioFailure(); return }
        }
    }

    private fun intercomLoop(input: AudioRecord, output: AudioTrack, recordAmbient: Boolean) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val samples = ShortArray(1024)
        while (running && (recorder === input || headsetRecorder === input)) {
            if (paused) { try { Thread.sleep(35) } catch (_: InterruptedException) {}; continue }
            val count = input.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
            if (count > 0) {
                if (recordAmbient && recording) writeRecording(samples, count)
                val written = output.write(samples, 0, count, AudioTrack.WRITE_BLOCKING)
                if (written < 0) { handleAudioFailure(); return }
            } else if (count < 0) { handleAudioFailure(); return }
        }
    }

    @Synchronized
    private fun handleAudioFailure() {
        if (!running || failureHandling) return
        failureHandling = true
        main.post {
            if (running) {
                if (restartAttempts < 2) {
                    restartAttempts++
                    notifyStatus("مسیر صوتی قطع شد؛ تلاش مجدد ${restartAttempts}/2")
                    stopAudio()
                    startAudio()
                } else {
                    stopAudio()
                    notifyStatus("مسیر صوتی قطع ماند؛ برنامه را باز و دوباره شروع کن")
                }
            }
            failureHandling = false
        }
    }

    private fun beginRecording() {
        if (!running || recording) return
        try {
            val dir = File(getExternalFilesDir(null), "VoiceMorph/Recordings")
            if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("ساخت پوشه ضبط ناموفق بود")
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "VoiceMorph_" + stamp + ".wav")
            recordingFile = RandomAccessFile(file, "rw")
            recordingFile?.setLength(0)
            recordingFile?.write(ByteArray(44))
            recordingBytes = 0L
            recording = true
            notifyStatus("در حال ضبط: " + file.name)
        } catch (e: Exception) {
            recording = false
            try { recordingFile?.close() } catch (_: Exception) {}
            recordingFile = null
            notifyStatus("شروع ضبط ناموفق: " + (e.message ?: "خطا"))
        }
    }

    @Synchronized
    private fun writeRecording(samples: ShortArray, count: Int) {
        val file = recordingFile ?: return
        try {
            val bytes = ByteArray(count * 2)
            for (i in 0 until count) {
                val value = samples[i].toInt()
                bytes[i * 2] = (value and 255).toByte()
                bytes[i * 2 + 1] = ((value shr 8) and 255).toByte()
            }
            file.write(bytes, 0, bytes.size)
            recordingBytes += bytes.size
        } catch (_: Exception) { finishRecording() }
    }

    @Synchronized
    private fun finishRecording() {
        val file = recordingFile ?: run { recording = false; return }
        recording = false
        try {
            file.seek(0)
            val dataSize = recordingBytes.toInt()
            val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(36 + dataSize)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16); header.putShort(1.toShort()); header.putShort(1.toShort())
            header.putInt(rate); header.putInt(rate * 2); header.putShort(2.toShort()); header.putShort(16.toShort())
            header.put("data".toByteArray(Charsets.US_ASCII)); header.putInt(dataSize)
            file.write(header.array())
            file.close()
            notifyStatus("ضبط ذخیره شد؛ پوشه VoiceMorph/Recordings در فایل‌های برنامه")
        } catch (e: Exception) {
            try { file.close() } catch (_: Exception) {}
            notifyStatus("ذخیره ضبط ناموفق: " + (e.message ?: "خطا"))
        } finally { recordingFile = null; recordingBytes = 0L }
    }

    private fun switchMode() {
        if (!running) return
        if (recording) finishRecording()
        stopAudio()
        mode = when (mode) { 1 -> 2; 2 -> 3; else -> 1 }
        startAudio()
    }

    private fun pauseAudio() {
        if (!running || paused) return
        paused = true
        try { player?.pause() } catch (_: Exception) {}
        try { headsetPlayer?.pause() } catch (_: Exception) {}
        updatePlaybackState()
        notifyStatus("مکث شده · با دکمه پخش هندزفری ادامه بده")
    }

    private fun resumeAudio() {
        if (!running || !paused) return
        paused = false
        try { player?.play() } catch (_: Exception) {}
        try { headsetPlayer?.play() } catch (_: Exception) {}
        updatePlaybackState()
        notifyStatus("پخش زنده فعال است")
    }

    private fun updatePlaybackState() {
        val state = if (!running) PlaybackState.STATE_STOPPED else if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        mediaSession?.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
            .setState(state, 0L, 1f).build())
    }

    private fun stopFromControl() {
        stopAudio()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @Synchronized
    private fun stopAudio() {
        running = false
        paused = false
        if (recording) finishRecording()
        try { recorder?.stop() } catch (_: Exception) {}
        try { headsetRecorder?.stop() } catch (_: Exception) {}
        try { player?.pause(); player?.flush(); player?.stop() } catch (_: Exception) {}
        try { headsetPlayer?.pause(); headsetPlayer?.flush(); headsetPlayer?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { headsetRecorder?.release() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        try { headsetPlayer?.release() } catch (_: Exception) {}
        recorder = null
        headsetRecorder = null
        try { echoCanceler?.release() } catch (_: Exception) {}
        echoCanceler = null
        player = null
        headsetPlayer = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try {
            if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
            @Suppress("DEPRECATION") manager.stopBluetoothSco()
            @Suppress("DEPRECATION") manager.isBluetoothScoOn = false
            @Suppress("DEPRECATION") manager.isSpeakerphoneOn = false
            manager.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {}
        updatePlaybackState()
    }

    override fun onDestroy() {
        stopAudio()
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}