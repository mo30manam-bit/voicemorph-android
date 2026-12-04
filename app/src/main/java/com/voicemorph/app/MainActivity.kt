package com.voicemorph.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.*
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import android.graphics.Color
import android.graphics.Typeface
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

class MainActivity : Activity() {
    @Volatile private var running = false
    @Volatile private var effect = 0
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null
    private lateinit var status: TextView
    private val rate = 22050

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(12,16,30)
        window.navigationBarColor = Color.rgb(12,16,30)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(26,24,26,24)
            setBackgroundColor(Color.rgb(12,16,30))
        }
        root.addView(TextView(this).apply {
            text = "VoiceMorph"; textSize = 32f; setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }, params())
        root.addView(TextView(this).apply {
            text = "پروفایل‌های تغییر طنین صدا"; textSize = 14f
            setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
        }, params())
        status = TextView(this).apply {
            text = "آماده اجرا"; textSize = 16f; setTextColor(Color.rgb(100,220,180))
            gravity = Gravity.CENTER; setPadding(0,18,0,12)
        }
        root.addView(status, params())
        addEffect(root,"صدای طبیعی",0)
        addEffect(root,"زنانه",1)
        addEffect(root,"مردانه",2)
        addEffect(root,"جوان",3)
        addEffect(root,"پیر",4)
        addEffect(root,"ربات",5)
        root.addView(Button(this).apply {
            text = "شروع / توقف شنیدن زنده"
            setOnClickListener { if (running) stopAudio() else requestAndStart() }
        }, params())
        root.addView(TextView(this).apply {
            text = "پروفایل‌های زنانه، مردانه، جوان و پیر در این نسخه، تغییرات اولیهٔ طنین و فیلتر صوتی هستند و هنوز تبدیل واقع‌گرایانهٔ جنسیت یا سن صدا نیستند. این برنامه صدای تماس سیم‌کارت را تغییر نمی‌دهد."
            textSize = 12f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
            setPadding(8,18,8,0)
        }, params())
        setContentView(root)
    }

    private fun params() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin=6 }
    private fun addEffect(root: LinearLayout, label: String, value: Int) {
        root.addView(Button(this).apply { text=label; setOnClickListener {
            effect=value; status.text="پروفایل انتخاب‌شده: " + label
        } },params())
    }

    private fun requestAndStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),41)
        else startAudio()
    }
    override fun onRequestPermissionsResult(code:Int, permissions:Array<out String>, results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==41 && results.firstOrNull()==PackageManager.PERMISSION_GRANTED) startAudio()
        else Toast.makeText(this,"اجازه میکروفون لازم است",Toast.LENGTH_LONG).show()
    }

    private fun startAudio() {
        if(running) return
        val inSize=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
        val outSize=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT)
        if(inSize<=0 || outSize<=0) { status.text="میکروفون در دسترس نیست"; return }
        try {
            recorder=AudioRecord(MediaRecorder.AudioSource.MIC,rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,inSize*2)
            player=AudioTrack(AudioManager.STREAM_MUSIC,rate,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT,outSize*2,AudioTrack.MODE_STREAM)
            recorder?.startRecording(); player?.play(); running=true
            status.text="در حال پردازش زنده"
            thread(name="VoiceMorphAudio") {
                val input=ShortArray(1024); val output=ShortArray(1024)
                var low=0.0; var phase=0.0; var robotPhase=0.0
                while(running) {
                    val n=recorder?.read(input,0,input.size) ?: -1
                    if(n>0) {
                        val selected=effect
                        for(i in 0 until n) {
                            val x=input[i].toDouble()
                            low += 0.18 * (x-low)
                            val high=x-low
                            val y=when(selected) {
                                1 -> high*1.35 + low*0.30       // brighter, feminine-leaning EQ
                                2 -> low*1.25 + high*0.48       // warmer, masculine-leaning EQ
                                3 -> high*1.18 + low*0.72       // brighter, youthful tone
                                4 -> {
                                    phase += 2.0*PI*4.2/rate
                                    (low*0.95 + high*0.62) * (0.86 + 0.14*sin(phase))
                                }
                                5 -> {
                                    robotPhase += 2.0*PI*42.0/rate
                                    x * sin(robotPhase)
                                }
                                else -> x
                            }
                            output[i]=y.toInt().coerceIn(-32768,32767).toShort()
                        }
                        player?.write(output,0,n)
                    }
                }
            }
        } catch(e:Exception) { stopAudio(); status.text="خطا در راه‌اندازی صدا" }
    }
    private fun stopAudio() {
        running=false
        try { recorder?.stop() } catch(_:Exception) {}
        try { player?.pause(); player?.flush(); player?.stop() } catch(_:Exception) {}
        recorder?.release(); player?.release(); recorder=null; player=null
        status.text="متوقف شد"
    }
    override fun onDestroy() { stopAudio(); super.onDestroy() }
}
