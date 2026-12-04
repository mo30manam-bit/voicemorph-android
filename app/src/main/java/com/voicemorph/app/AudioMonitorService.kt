package com.voicemorph.app

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.os.Build
import android.os.IBinder
import kotlin.concurrent.thread

class AudioMonitorService : Service() {
    companion object {
        const val ACTION_START = "com.voicemorph.app.START_MONITOR"
        const val ACTION_STOP = "com.voicemorph.app.STOP_MONITOR"
        const val EXTRA_MODE = "audio_mode"
        const val EXTRA_EFFECT = "audio_effect"
        private const val CHANNEL = "voicemorph_monitor"
        private const val NOTIFICATION_ID = 4102
    }
    @Volatile private var running = false
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null
    private lateinit var manager: AudioManager
    private var mode = 1
    private var effect = 0
    private val rate = 22050

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "VoiceMorph audio monitor", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Visible status and stop control for live microphone monitoring"
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAudio()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START && !running) {
            mode = intent.getIntExtra(EXTRA_MODE, 1)
            effect = intent.getIntExtra(EXTRA_EFFECT, 0)
            val label = if (mode == 1) "Phone microphone → Bluetooth headset" else "Bluetooth headset microphone → phone speaker"
            val notification = notification("Starting: $label")
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIFICATION_ID, notification)
            startAudio()
        }
        return START_NOT_STICKY
    }

    private fun notification(message: String): Notification {
        val stop = Intent(this, AudioMonitorService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(this, 7, stop, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("VoiceMorph · Live audio")
            .setContentText(message)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", pending).build())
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
            val btIn = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }
            val btOut = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }
            if (mode == 2 && btIn == null) throw IllegalStateException("Bluetooth headset microphone not available")
            if (mode == 1 && btOut != null && Build.VERSION.SDK_INT >= 31) manager.setCommunicationDevice(btOut)
            if (mode == 1 && btOut == null) throw IllegalStateException("Bluetooth headset output not found")

            val minIn = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val minOut = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minIn <= 0 || minOut <= 0) throw IllegalStateException("Audio buffer unavailable")
            val input = AudioRecord.Builder()
                .setAudioSource(if (mode == 2) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(minIn * 3).build()
            if (mode == 2 && !input.setPreferredDevice(btIn)) throw IllegalStateException("Could not select headset microphone")

            val output = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(if (mode == 1) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(minOut * 3).setTransferMode(AudioTrack.MODE_STREAM).build()
            if (mode == 1) {
                if (btOut != null) output.setPreferredDevice(btOut)
            } else {
                val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) output.setPreferredDevice(speaker)
                @Suppress("DEPRECATION")
                manager.isSpeakerphoneOn = true
            }
            if (input.state != AudioRecord.STATE_INITIALIZED || output.state != AudioTrack.STATE_INITIALIZED) {
                input.release(); output.release()
                throw IllegalStateException("Audio device initialization failed")
            }
            recorder = input; player = output
            input.startRecording(); output.play()
            running = true
            notifyStatus(if (mode == 1) "Active: phone mic → headset" else "Active: headset mic → phone speaker")
            thread(name = "VoiceMorphMonitor") { audioLoop(input, output) }
        } catch (e: Exception) {
            notifyStatus("Could not start: ${e.message ?: "audio route unavailable"}")
            stopAudio()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun audioLoop(input: AudioRecord, output: AudioTrack) {
        val src = ShortArray(512)
        val dst = ShortArray(512)
        while (running) {
            val n = try { input.read(src, 0, src.size) } catch (_: Exception) { -1 }
            if (n > 0) {
                for (i in 0 until n) {
                    var x = src[i].toDouble()
                    val gain = when (effect) { 1 -> 1.12; 2 -> 0.94; 3 -> 1.04; 4 -> 0.9; 5 -> 1.0; else -> 1.0 }
                    if (effect == 5) x *= if (i % 2 == 0) 0.65 else 1.25
                    dst[i] = (x * gain).toInt().coerceIn(-32768, 32767).toShort()
                }
                try { output.write(dst, 0, n) } catch (_: Exception) { running = false }
            } else if (n < 0) running = false
        }
        stopAudio()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopAudio() {
        running = false
        try { recorder?.stop() } catch (_: Exception) {}
        try { player?.pause(); player?.flush(); player?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        recorder = null; player = null
        try {
            if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
            @Suppress("DEPRECATION")
            manager.stopBluetoothSco()
            @Suppress("DEPRECATION")
            manager.isBluetoothScoOn = false
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = false
            manager.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {}
    }
    override fun onDestroy() { stopAudio(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}