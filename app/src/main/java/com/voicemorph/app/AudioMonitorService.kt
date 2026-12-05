package com.voicemorph.app

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * VoiceMorph audio engine.
 *
 * Mode 1: built-in phone microphone -> Bluetooth media output (A2DP/LE).
 * Mode 2: Bluetooth HFP/LE microphone -> built-in phone speaker.
 * Mode 3: both directions concurrently, with independent capture/playback objects.
 *
 * Mode 3 depends on the handset audio policy allowing simultaneous built-in and
 * Bluetooth capture. The app verifies the selected routes and reports failure
 * instead of silently routing the headset microphone back to the headset.
 */
class AudioMonitorService : Service() {
    companion object {
        const val ACTION_START = "com.voicemorph.app.START_MONITOR"
        const val ACTION_STOP = "com.voicemorph.app.STOP_MONITOR"
        const val ACTION_RECORD_TOGGLE = "com.voicemorph.app.RECORD_TOGGLE"
        const val ACTION_PAUSE_TOGGLE = "com.voicemorph.app.PAUSE_TOGGLE"
        const val EXTRA_MODE = "audio_mode"
        private const val CHANNEL = "voicemorph_monitor"
        private const val NOTIFICATION_ID = 4102
        private const val PREFS = "voicemorph_state"
    }

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var recording = false
    @Volatile private var generation = 0
    @Volatile private var mode = 1

    private val lock = Any()
    private lateinit var audioManager: AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var mediaSession: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var phoneRecorder: AudioRecord? = null
    private var headsetRecorder: AudioRecord? = null
    private var phonePlayer: AudioTrack? = null
    private var headsetPlayer: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var communicationDevice: AudioDeviceInfo? = null
    @Volatile private var bluetoothOutputDeviceId: Int? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var modeChangedListener: AudioManager.OnModeChangedListener? = null
    private val callbackExecutor = java.util.concurrent.Executor { command -> main.post(command) }
    private var previousAudioMode = AudioManager.MODE_NORMAL
    private var recordingFile: RandomAccessFile? = null
    private var recordingSourceFile: File? = null
    private var recordingBytes = 0L
    private var recordingRate = 48000
    private var currentRate = 48000

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        previousAudioMode = audioManager.mode
        createNotificationChannel()
        createMediaSession()
        audioDeviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                val activeId = bluetoothOutputDeviceId ?: return
                if (removedDevices.any { it.id == activeId } && running && mode == 1) {
                    main.post {
                        if (running && mode == 1 && bluetoothOutputDeviceId == activeId) {
                            stopAudio()
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("was_running", false).apply()
                            saveStatus("اتصال هندزفری قطع شد؛ VoiceMorph فوراً متوقف شد")
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
            }
        }
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, main)

        // Stop monitoring whenever another app starts audible media playback.
        // Ignore VoiceMorph's own AudioTrack so the monitor does not stop itself.
        if (Build.VERSION.SDK_INT >= 26) {
            playbackCallback = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
                    if (!running) return
                    val externalPlayback = configs.any {
                        it.clientUid != Process.myUid() &&
                            it.playerState == AudioPlaybackConfiguration.PLAYER_STATE_STARTED
                    }
                    if (externalPlayback) stopForExternalAudio("رسانه‌ای در برنامه‌ای دیگر در حال پخش است")
                }
            }
            audioManager.registerAudioPlaybackCallback(playbackCallback, main)
        }

        // Android 12+ reports phone/VoIP communication audio modes.
        if (Build.VERSION.SDK_INT >= 31) {
            modeChangedListener = AudioManager.OnModeChangedListener { newMode ->
                if (running && newMode != AudioManager.MODE_NORMAL) {
                    stopForExternalAudio("تماس یا ارتباط صوتی دیگری آغاز شد")
                }
            }
            audioManager.addOnModeChangedListener(callbackExecutor, modeChangedListener!!)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "VoiceMorph live audio", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Visible controls for VoiceMorph microphone monitoring"
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun createMediaSession() {
        mediaSession = MediaSession(this, "VoiceMorph").apply {
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resumeAudio()
                override fun onPause() = pauseAudio()
                override fun onStop() = stopFromControl()

                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event = mediaButtonIntent.getParcelableExtra<android.view.KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                    val key = event.keyCode

                    // Soundcore R50i NC reports its double-tap media commands as
                    // MEDIA_PLAY_PAUSE (right earbud) or MEDIA_NEXT (left earbud).
                    // The earbuds already detect the two physical taps, so Android
                    // receives one media-key press for the completed double tap.
                    val recordingKey = key == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                        key == android.view.KeyEvent.KEYCODE_MEDIA_NEXT ||
                        key == android.view.KeyEvent.KEYCODE_HEADSETHOOK ||
                        key == android.view.KeyEvent.KEYCODE_MEDIA_PLAY ||
                        key == android.view.KeyEvent.KEYCODE_MEDIA_PAUSE

                    if (!recordingKey) return super.onMediaButtonEvent(mediaButtonIntent)

                    if (event.action == android.view.KeyEvent.ACTION_UP && event.repeatCount == 0) {
                        if (running) {
                            toggleRecording()
                        } else {
                            saveStatus("برای ضبط، ابتدا شنیدن زنده را شروع کن")
                        }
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
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("was_running", false).apply()
                saveStatus("سرویس متوقف شد")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RECORD_TOGGLE -> {
                if (running) toggleRecording() else {
                    saveStatus("برای ضبط، ابتدا شنیدن زنده را شروع کن")
                    stopSelf()
                }
            }
            ACTION_PAUSE_TOGGLE -> {
                if (running) { if (paused) resumeAudio() else pauseAudio() } else stopSelf()
            }
            ACTION_START -> {
                if (hasExternalAudioOrCall()) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("was_running", false).apply()
                    saveStatus("VoiceMorph شروع نشد؛ تماس یا پخش رسانه فعال است")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                val requestedMode = 1
                if (running && requestedMode == mode) return START_STICKY
                mode = requestedMode
                stopAudio()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean("was_running", true).putInt("mode", mode).apply()
                startForegroundCompat(buildNotification("در حال آماده‌سازی حالت " + mode))
                startAudioAsync()
            }
            null -> {
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                if (prefs.getBoolean("was_running", false)) {
                    mode = 1
                    startForegroundCompat(buildNotification("بازیابی سرویس صوتی"))
                    startAudioAsync()
                    return START_STICKY
                }
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun hasExternalAudioOrCall(): Boolean {
        if (Build.VERSION.SDK_INT >= 31 && audioManager.mode != AudioManager.MODE_NORMAL) return true
        if (Build.VERSION.SDK_INT >= 26) {
            return audioManager.activePlaybackConfigurations.any {
                it.clientUid != Process.myUid() &&
                    it.playerState == AudioPlaybackConfiguration.PLAYER_STATE_STARTED
            }
        }
        return false
    }

    private fun stopForExternalAudio(reason: String) {
        main.post {
            if (!running) return@post
            stopAudio()
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("was_running", false).apply()
            saveStatus("VoiceMorph متوقف شد: " + reason + "؛ برای شروع دوباره، دستی اجرا کن")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = Intent(this, AudioMonitorService::class.java).setAction(ACTION_STOP)
        val pauseIntent = Intent(this, AudioMonitorService::class.java).setAction(ACTION_PAUSE_TOGGLE)
        val stopPending = PendingIntent.getService(this, 71, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val pausePending = PendingIntent.getService(this, 72, pauseIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val openIntent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPending = PendingIntent.getActivity(this, 74, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("VoiceMorph · حالت ۱")
            .setContentText(message)
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (paused) "ادامه" else "مکث", pausePending).build())
            .addAction(Notification.Action.Builder(null, "توقف", stopPending).build())
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    private fun saveStatus(message: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("status", message)
            .putBoolean("running", running)
            .putBoolean("paused", paused)
            .putInt("mode", mode)
            .apply()
        if (running || message.startsWith("شروع ناموفق")) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
        }
    }

    private fun startAudioAsync() {
        val token = synchronized(lock) {
            generation += 1
            generation
        }
        thread(name = "VoiceMorphAudioSetup", isDaemon = true) { startAudio(token) }
    }

    private fun startAudio(token: Int) {
        synchronized(lock) {
            if (token != generation) return
            var phoneIn: AudioRecord? = null
            var headsetIn: AudioRecord? = null
            var phoneOut: AudioTrack? = null
            var headsetOut: AudioTrack? = null
            try {
                val inputsBefore = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
                val outputsBefore = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
                val builtInMic = inputsBefore.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    ?: throw IllegalStateException("میکروفون داخلی گوشی شناسایی نشد")
                val speaker = outputsBefore.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?: throw IllegalStateException("بلندگوی داخلی گوشی شناسایی نشد")

                var sampleRate = if (mode == 1) 48000 else 16000
                var inMin = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                var outMin = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if ((inMin <= 0 || outMin <= 0) && mode != 1) {
                    sampleRate = 8000
                    inMin = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    outMin = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                }
                if (inMin <= 0 || outMin <= 0) {
                    throw IllegalStateException("گوشی نرخ نمونه‌برداری صوتی " + sampleRate + " هرتز را پشتیبانی نکرد")
                }
                currentRate = sampleRate
                val inBuffer = maxOf(inMin * 3, 4096)
                val outBuffer = maxOf(outMin * 3, 4096)
                val inFormat = AudioFormat.Builder().setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                val outFormat = AudioFormat.Builder().setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()

                if (mode == 1) {
                    // Crucial: do NOT enable Bluetooth SCO or communication mode here.
                    // Those global routes can silently select the Soundcore microphone.
                    audioManager.mode = AudioManager.MODE_NORMAL
                    val bluetoothOutput = outputsBefore.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                        ?: outputsBefore.firstOrNull { Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                        ?: throw IllegalStateException("خروجی بلوتوث A2DP/LE پیدا نشد؛ هندزفری را وصل کن")
                    bluetoothOutputDeviceId = bluetoothOutput.id
                    phoneIn = createRecorder(MediaRecorder.AudioSource.MIC, inFormat, inBuffer, builtInMic)
                    phoneOut = createPlayer(AudioAttributes.USAGE_MEDIA, outFormat, outBuffer, bluetoothOutput)
                    phoneIn.startRecording()
                    phoneOut.play()
                    Thread.sleep(180)
                    verifyRoute("ورودی میکروفون گوشی", { phoneIn.routedDevice }, builtInMic)
                    verifyRoute("خروجی هندزفری", { phoneOut.routedDevice }, bluetoothOutput)
                } else {
                    val commDevice = findCommunicationBluetoothDevice()
                        ?: throw IllegalStateException("مسیر مکالمه بلوتوث HFP/LE برای هندزفری در دسترس نیست")
                    connectCommunicationDevice(commDevice)
                    communicationDevice = commDevice

                    val inputsAfter = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
                    val bluetoothInput = inputsAfter.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                    } ?: throw IllegalStateException("میکروفون بلوتوث پس از فعال‌سازی HFP در دسترس نشد")

                    if (mode == 2) {
                        headsetIn = createRecorder(MediaRecorder.AudioSource.VOICE_COMMUNICATION, inFormat, inBuffer, bluetoothInput)
                        phoneOut = createPlayer(AudioAttributes.USAGE_MEDIA, outFormat, outBuffer, speaker)
                        headsetIn.startRecording()
                        phoneOut.play()
                        Thread.sleep(180)
                        verifyRoute("ورودی میکروفون هندزفری", { headsetIn.routedDevice }, bluetoothInput)
                        verifyRoute("خروجی بلندگوی گوشی", { phoneOut.routedDevice }, speaker)
                    } else {
                        phoneIn = createRecorder(MediaRecorder.AudioSource.VOICE_COMMUNICATION, inFormat, inBuffer, builtInMic)
                        headsetIn = createRecorder(MediaRecorder.AudioSource.VOICE_COMMUNICATION, inFormat, inBuffer, bluetoothInput)
                        phoneOut = createPlayer(AudioAttributes.USAGE_MEDIA, outFormat, outBuffer, speaker)
                        headsetOut = createPlayer(AudioAttributes.USAGE_VOICE_COMMUNICATION, outFormat, outBuffer, commDevice)
                        phoneIn.startRecording()
                        headsetIn.startRecording()
                        phoneOut.play()
                        headsetOut.play()
                        try {
                            if (AcousticEchoCanceler.isAvailable()) {
                                echoCanceler = AcousticEchoCanceler.create(phoneIn.audioSessionId)?.apply { enabled = true }
                            }
                        } catch (_: Exception) {}
                        Thread.sleep(220)
                        verifyRoute("ورودی میکروفون گوشی", { phoneIn.routedDevice }, builtInMic)
                        verifyRoute("ورودی میکروفون هندزفری", { headsetIn.routedDevice }, bluetoothInput)
                        verifyRoute("خروجی بلندگوی گوشی", { phoneOut.routedDevice }, speaker)
                        verifyRoute("خروجی هندزفری", { headsetOut.routedDevice }, commDevice)
                    }
                }

                phoneRecorder = phoneIn
                headsetRecorder = headsetIn
                phonePlayer = phoneOut
                headsetPlayer = headsetOut
                running = true
                paused = false
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                if (wakeLock == null) wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceMorph::LiveAudio")
                if (wakeLock?.isHeld != true) wakeLock?.acquire()
                updatePlaybackState()
                val status = when (mode) {
                    1 -> "حالت ۱ فعال: میکروفون گوشی ← هندزفری"
                    2 -> "حالت ۲ فعال: میکروفون هندزفری ← بلندگوی گوشی"
                    else -> "حالت ۳ فعال: اینترکام دوطرفه هم‌زمان"
                }
                val routeDetails = when (mode) {
                    1 -> " | ورودی: " + (phoneIn!!.routedDevice?.productName ?: "نامشخص") + " | خروجی: " + (phoneOut!!.routedDevice?.productName ?: "نامشخص")
                    2 -> " | ورودی: " + (headsetIn!!.routedDevice?.productName ?: "نامشخص") + " | خروجی: " + (phoneOut!!.routedDevice?.productName ?: "نامشخص")
                    else -> " | گوشی: " + (phoneIn!!.routedDevice?.productName ?: "نامشخص") + " | هندزفری: " + (headsetIn!!.routedDevice?.productName ?: "نامشخص")
                }
                saveStatus(status + routeDetails)

                if (mode == 3) {
                    val a = phoneRecorder!!
                    val b = headsetRecorder!!
                    val c = phonePlayer!!
                    val d = headsetPlayer!!
                    thread(name = "VoiceMorphPhoneToHeadset", isDaemon = true) { audioLoop(a, d, true, token) }
                    thread(name = "VoiceMorphHeadsetToPhone", isDaemon = true) { audioLoop(b, c, false, token) }
                } else {
                    val input = phoneRecorder ?: headsetRecorder!!
                    val output = phonePlayer ?: headsetPlayer!!
                    thread(name = "VoiceMorphSingleRoute", isDaemon = true) { audioLoop(input, output, true, token) }
                }
            } catch (e: Exception) {
                try { phoneIn?.stop() } catch (_: Exception) {}
                try { headsetIn?.stop() } catch (_: Exception) {}
                try { phoneOut?.stop() } catch (_: Exception) {}
                try { headsetOut?.stop() } catch (_: Exception) {}
                try { phoneIn?.release() } catch (_: Exception) {}
                try { headsetIn?.release() } catch (_: Exception) {}
                try { phoneOut?.release() } catch (_: Exception) {}
                try { headsetOut?.release() } catch (_: Exception) {}
                try { echoCanceler?.release() } catch (_: Exception) {}
                echoCanceler = null
                phoneRecorder = null
                headsetRecorder = null
                phonePlayer = null
                headsetPlayer = null
                try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
                cleanupRouting()
                bluetoothOutputDeviceId = null
                running = false
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("was_running", false).apply()
                saveStatus("شروع ناموفق: " + (e.message ?: "خطای مسیر صوتی"))
                main.post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun createRecorder(source: Int, format: AudioFormat, buffer: Int, device: AudioDeviceInfo): AudioRecord {
        val recorder = AudioRecord.Builder().setAudioSource(source)
            .setAudioFormat(format).setBufferSizeInBytes(buffer).build()
        if (recorder.state != AudioRecord.STATE_INITIALIZED || !recorder.setPreferredDevice(device)) {
            recorder.release()
            throw IllegalStateException("انتخاب ورودی " + device.productName + " ناموفق بود")
        }
        return recorder
    }

    private fun createPlayer(usage: Int, format: AudioFormat, buffer: Int, device: AudioDeviceInfo): AudioTrack {
        val attributes = AudioAttributes.Builder().setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val player = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(format).setBufferSizeInBytes(buffer)
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        if (player.state != AudioTrack.STATE_INITIALIZED || !player.setPreferredDevice(device)) {
            player.release()
            throw IllegalStateException("انتخاب خروجی " + device.productName + " ناموفق بود")
        }
        return player
    }

    private fun findCommunicationBluetoothDevice(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= 31) {
            return audioManager.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        }
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
    }

    private fun connectCommunicationDevice(device: AudioDeviceInfo) {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= 31) {
            if (!audioManager.setCommunicationDevice(device)) {
                throw IllegalStateException("اندروید اتصال مسیر مکالمه هندزفری را نپذیرفت")
            }
            var connected = false
            for (attempt in 0 until 30) {
                if (audioManager.communicationDevice?.id == device.id) {
                    connected = true
                    break
                }
                Thread.sleep(100)
            }
            if (!connected) throw IllegalStateException("اتصال HFP/LE هندزفری در زمان مجاز برقرار نشد")
        } else {
            val latch = CountDownLatch(1)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val state = intent?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)
                    if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) latch.countDown()
                }
            }
            val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(receiver, filter)
            try {
                @Suppress("DEPRECATION")
                audioManager.startBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = true
                if (!latch.await(5, TimeUnit.SECONDS)) {
                    throw IllegalStateException("اتصال Bluetooth SCO برقرار نشد")
                }
            } finally {
                try { unregisterReceiver(receiver) } catch (_: Exception) {}
            }
        }
    }

    private fun verifyRoute(name: String, routeProvider: () -> AudioDeviceInfo?, expected: AudioDeviceInfo) {
        var actual: AudioDeviceInfo? = null
        for (attempt in 0 until 15) {
            actual = routeProvider()
            if (actual?.id == expected.id) return
            Thread.sleep(100)
        }
        if (actual == null) {
            throw IllegalStateException("اندروید مسیر " + name + " را تأیید نکرد؛ اجرای ایمن متوقف شد")
        }
        if (actual.id != expected.id) {
            throw IllegalStateException(name + " به " + actual.productName + " متصل شد، نه " + expected.productName)
        }
    }

    private fun audioLoop(input: AudioRecord, output: AudioTrack, recordThisInput: Boolean, token: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val samples = ShortArray(if (currentRate >= 48000) 1024 else 512)
        while (running && token == generation && (phoneRecorder === input || headsetRecorder === input)) {
            val count = input.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
            if (count > 0) {
                if (!paused) {
                    if (recordThisInput && recording) writeRecording(samples, count)
                    val written = output.write(samples, 0, count, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) {
                        onAudioFailure(token, "نوشتن روی خروجی صوتی ناموفق بود")
                        return
                    }
                }
            } else if (count < 0) {
                onAudioFailure(token, "خواندن میکروفون قطع شد؛ کد " + count)
                return
            }
        }
    }

    private fun onAudioFailure(token: Int, reason: String) {
        main.post {
            if (token == generation && running) {
                stopAudio()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("was_running", false).apply()
                saveStatus("صدا متوقف شد: " + reason)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun toggleRecording() {
        if (!running) return
        if (recording) {
            finishRecording()
            saveStatus("ضبط WAV پایان یافت و فایل ذخیره شد")
        } else {
            beginRecording()
            if (recording) saveStatus("ضبط WAV فعال است")
        }
    }

    private fun beginRecording() {
        if (!running || recording) return
        try {
            val directory = File(getExternalFilesDir(null), "VoiceMorph/Recordings")
            if (!directory.exists() && !directory.mkdirs()) throw IllegalStateException("پوشه ضبط ساخته نشد")
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(directory, "VoiceMorph_" + stamp + ".wav")
            recordingSourceFile = file
            recordingFile = RandomAccessFile(file, "rw")
            recordingFile?.setLength(0)
            recordingFile?.write(ByteArray(44))
            recordingBytes = 0L
            recordingRate = currentRate
            recording = true
        } catch (e: Exception) {
            recording = false
            try { recordingFile?.close() } catch (_: Exception) {}
            recordingFile = null
            saveStatus("شروع ضبط ناموفق: " + (e.message ?: "خطا"))
        }
    }

    @Synchronized
    private fun writeRecording(samples: ShortArray, count: Int) {
        val file = recordingFile ?: return
        if (!recording) return
        try {
            val bytes = ByteArray(count * 2)
            for (i in 0 until count) {
                val value = samples[i].toInt()
                bytes[i * 2] = (value and 0xff).toByte()
                bytes[i * 2 + 1] = ((value shr 8) and 0xff).toByte()
            }
            file.write(bytes)
            recordingBytes += bytes.size
        } catch (_: Exception) {
            finishRecording()
        }
    }

    @Synchronized
    private fun finishRecording() {
        val file = recordingFile ?: run { recording = false; return }
        recording = false
        try {
            val dataSize = recordingBytes.coerceAtMost(Int.MAX_VALUE.toLong() - 36).toInt()
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(36 + dataSize)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1.toShort())
            header.putShort(1.toShort())
            header.putInt(recordingRate)
            header.putInt(recordingRate * 2)
            header.putShort(2.toShort())
            header.putShort(16.toShort())
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataSize)
            file.seek(0)
            file.write(header.array())
            file.close()
            recordingSourceFile?.let { publishRecordingToMusic(it) }
        } catch (e: Exception) {
            try { file.close() } catch (_: Exception) {}
            saveStatus("ذخیره WAV ناموفق: " + (e.message ?: "خطا"))
        } finally {
            recordingFile = null
            recordingSourceFile = null
            recordingBytes = 0L
        }
    }


    private fun publishRecordingToMusic(source: File) {
        if (!source.exists() || source.length() <= 44L) return
        try {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, source.name)
                put(android.provider.MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH, "Music/VoiceMorph/Recordings")
                    put(android.provider.MediaStore.Audio.Media.IS_PENDING, 1)
                }
            }
            val uri = contentResolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("ساخت فایل عمومی ناموفق بود")
            try {
                contentResolver.openOutputStream(uri, "w")!!.use { output ->
                    source.inputStream().use { input -> input.copyTo(output) }
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    val ready = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Audio.Media.IS_PENDING, 0)
                    }
                    contentResolver.update(uri, ready, null, null)
                }
                saveStatus("ضبط ذخیره شد: Music/VoiceMorph/Recordings/" + source.name)
            } catch (e: Exception) {
                contentResolver.delete(uri, null, null)
                throw e
            }
        } catch (e: Exception) {
            saveStatus("انتقال به پوشه عمومی ناموفق؛ فایل موقت داخلی باقی ماند: " + (e.message ?: "خطا"))
        }
    }

    private fun pauseAudio() {
        if (!running || paused) return
        paused = true
        try { phonePlayer?.pause() } catch (_: Exception) {}
        try { headsetPlayer?.pause() } catch (_: Exception) {}
        updatePlaybackState()
        saveStatus("مکث شده")
    }

    private fun resumeAudio() {
        if (!running || !paused) return
        paused = false
        try { phonePlayer?.play() } catch (_: Exception) {}
        try { headsetPlayer?.play() } catch (_: Exception) {}
        updatePlaybackState()
        saveStatus("پخش زنده فعال است")
    }

    private fun updatePlaybackState() {
        val state = if (!running) PlaybackState.STATE_STOPPED else if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        mediaSession?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_STOP)
                .setState(state, 0L, 1f).build()
        )
    }

    private fun stopFromControl() {
        stopAudio()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("was_running", false).apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopAudio() {
        generation += 1
        synchronized(lock) {
            running = false
            paused = false
            if (recording) finishRecording()
            try { phoneRecorder?.stop() } catch (_: Exception) {}
            try { headsetRecorder?.stop() } catch (_: Exception) {}
            try { phonePlayer?.pause(); phonePlayer?.stop() } catch (_: Exception) {}
            try { headsetPlayer?.pause(); headsetPlayer?.stop() } catch (_: Exception) {}
            try { phoneRecorder?.release() } catch (_: Exception) {}
            try { headsetRecorder?.release() } catch (_: Exception) {}
            try { phonePlayer?.release() } catch (_: Exception) {}
            try { headsetPlayer?.release() } catch (_: Exception) {}
            phoneRecorder = null
            headsetRecorder = null
            phonePlayer = null
            headsetPlayer = null
            try { echoCanceler?.release() } catch (_: Exception) {}
            echoCanceler = null
            try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
            cleanupRouting()
            bluetoothOutputDeviceId = null
            updatePlaybackState()
        }
    }

    private fun cleanupRouting() {
        try {
            if (Build.VERSION.SDK_INT >= 31) audioManager.clearCommunicationDevice()
            @Suppress("DEPRECATION")
            audioManager.stopBluetoothSco()
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = false
            audioManager.mode = previousAudioMode
        } catch (_: Exception) {}
        communicationDevice = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Deliberately keep the user-started foreground audio service alive when
        // the launcher task is swiped away. The notification remains the control surface.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (running || phoneRecorder != null || headsetRecorder != null || phonePlayer != null || headsetPlayer != null || communicationDevice != null) {
            stopAudio()
        }
        try { audioDeviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) } } catch (_: Exception) {}
        audioDeviceCallback = null
        try { playbackCallback?.let { audioManager.unregisterAudioPlaybackCallback(it) } } catch (_: Exception) {}
        playbackCallback = null
        if (Build.VERSION.SDK_INT >= 31) {
            try { modeChangedListener?.let { audioManager.removeOnModeChangedListener(it) } } catch (_: Exception) {}
        }
        modeChangedListener = null
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
