package com.voicemorph.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.widget.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingsActivity : Activity() {
    private data class Clip(val uri: Uri, val name: String, val size: Long, val date: Long)
    private val clips = mutableListOf<Clip>()
    private val selected = linkedSetOf<Uri>()
    private var player: MediaPlayer? = null
    private var playing: Uri? = null
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
            setBackgroundColor(0xff090d19.toInt())
        }
        root.addView(label("ضبط‌های من", 24f))
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER }
        bar.addView(button("تازه‌سازی") { load() })
        bar.addView(button("ترکیب انتخاب‌ها") { combine() })
        bar.addView(button("حذف انتخاب‌ها") { deleteSelected() })
        root.addView(bar)
        root.addView(label("برای پخش، دکمه پخش را بزن. برای ویرایش یا تغییر نام، روی نام فایل لمس طولانی کن.", 12f))
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        load()
    }

    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value; textSize = size; setTextColor(-1); setPadding(5, 9, 5, 9)
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value; textSize = 11f; setOnClickListener { action() }
    }

    private fun load() {
        clips.clear()
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_ADDED)
        contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection,
            MediaStore.Audio.Media.RELATIVE_PATH + " = ?", arrayOf("Music/VoiceMorph/Recordings/"),
            MediaStore.Audio.Media.DATE_ADDED + " DESC")?.use { c ->
            val id = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val name = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val size = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val date = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            while (c.moveToNext()) {
                val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(id).toString())
                clips.add(Clip(uri, c.getString(name) ?: "ضبط", c.getLong(size), c.getLong(date)))
            }
        }
        render()
    }

    private fun render() {
        list.removeAllViews()
        if (clips.isEmpty()) {
            list.addView(label("فایلی پیدا نشد. ضبط‌های جدید در Music/VoiceMorph/Recordings ذخیره می‌شوند.", 14f))
            return
        }
        clips.forEach { clip ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            val check = CheckBox(this).apply {
                isChecked = selected.contains(clip.uri)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(clip.uri) else selected.remove(clip.uri)
                }
            }
            row.addView(check)
            val info = label(clip.name + "\n" +
                String.format(Locale.US, "%.1f KB · %s", clip.size / 1024.0,
                    SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(clip.date * 1000))), 12f)
            row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            info.setOnLongClickListener { actions(clip); true }
            row.addView(button(if (playing == clip.uri) "توقف" else "پخش") {
                if (playing == clip.uri) stopPlayer() else play(clip)
                render()
            })
            list.addView(row)
        }
    }

    private fun play(clip: Clip) {
        stopPlayer()
        try {
            player = MediaPlayer().apply {
                setDataSource(this@RecordingsActivity, clip.uri)
                setOnPreparedListener { it.start(); playing = clip.uri; render() }
                setOnCompletionListener { stopPlayer(); render() }
                prepareAsync()
            }
        } catch (e: Exception) { toast("پخش ناموفق: " + e.message) }
    }
    private fun stopPlayer() {
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null; playing = null
    }

    private fun actions(clip: Clip) {
        AlertDialog.Builder(this).setTitle(clip.name)
            .setItems(arrayOf("ویرایش کامل صدا", "تغییر نام", "اشتراک‌گذاری", "حذف")) { _, which ->
                when (which) {
                    0 -> editDialog(clip)
                    1 -> rename(clip)
                    2 -> share(clip)
                    3 -> confirmDelete(listOf(clip))
                }
            }.show()
    }

    private fun editDialog(clip: Clip) {
        AlertDialog.Builder(this).setTitle("نوع ویرایش")
            .setItems(arrayOf("برش ابتدا و انتها", "حذف قسمت میانی")) { _, which ->
                val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18, 5, 18, 5) }
                val start = EditText(this).apply { hint = "شروع (ثانیه)"; inputType = 8194 }
                val end = EditText(this).apply { hint = if (which == 0) "پایان فایل (ثانیه)" else "پایان بخش حذفی (ثانیه)"; inputType = 8194 }
                fields.addView(start); fields.addView(end)
                AlertDialog.Builder(this).setTitle(if (which == 0) "بازه نگه‌داری" else "بازه حذف")
                    .setView(fields).setPositiveButton("ذخیره نسخه جدید") { _, _ ->
                        val a = start.text.toString().toDoubleOrNull()
                        val b = end.text.toString().toDoubleOrNull()
                        if (a == null || b == null || a < 0 || b <= a) toast("زمان واردشده معتبر نیست")
                        else editWav(clip, a, b, which == 0)
                    }.setNegativeButton("انصراف", null).show()
            }.show()
    }

    private fun editWav(clip: Clip, startSec: Double, endSec: Double, keep: Boolean) {
        Thread {
            try {
                val wav = contentResolver.openInputStream(clip.uri)!!.use { it.readBytes() }
                if (wav.size < 44 || String(wav, 0, 4) != "RIFF" || String(wav, 8, 4) != "WAVE")
                    throw IllegalArgumentException("فایل WAV معتبر نیست")
                val rate = ByteBuffer.wrap(wav, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val channels = ByteBuffer.wrap(wav, 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                val bits = ByteBuffer.wrap(wav, 34, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                if (channels != 1 || bits != 16) throw IllegalArgumentException("فقط WAV تک‌کاناله ۱۶ بیت پشتیبانی می‌شود")
                val frame = channels * bits / 8
                val length = wav.size - 44
                val from = ((startSec * rate * frame).toInt().coerceIn(0, length) / frame) * frame
                val to = ((endSec * rate * frame).toInt().coerceIn(0, length) / frame) * frame
                if (to <= from) throw IllegalArgumentException("بازه خارج از طول فایل است")
                val data = ByteArrayOutputStream()
                if (keep) data.write(wav, 44 + from, to - from)
                else {
                    data.write(wav, 44, from)
                    data.write(wav, 44 + to, length - to)
                }
                val uri = saveWav(clip.name.substringBeforeLast(".") + "_edited.wav", makeWav(data.toByteArray(), rate))
                runOnUiThread { toast(if (uri != null) "نسخه ویرایش‌شده ذخیره شد" else "ذخیره ناموفق بود"); load() }
            } catch (e: Exception) { runOnUiThread { toast("ویرایش ناموفق: " + e.message) } }
        }.start()
    }

    private fun combine() {
        val chosen = clips.filter { selected.contains(it.uri) }
        if (chosen.size < 2) { toast("حداقل دو فایل را انتخاب کن"); return }
        AlertDialog.Builder(this).setMessage("فایل‌های انتخاب‌شده به ترتیب تاریخ با هم ترکیب شوند؟")
            .setPositiveButton("ترکیب") { _, _ ->
                Thread {
                    try {
                        val first = contentResolver.openInputStream(chosen[0].uri)!!.use { it.readBytes() }
                        val rate = ByteBuffer.wrap(first, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                        val data = ByteArrayOutputStream()
                        chosen.forEach { clip ->
                            val wav = contentResolver.openInputStream(clip.uri)!!.use { it.readBytes() }
                            val r = ByteBuffer.wrap(wav, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                            if (wav.size < 44 || String(wav, 0, 4) != "RIFF" || r != rate)
                                throw IllegalArgumentException("فرمت یا نرخ نمونه‌برداری فایل‌ها یکسان نیست")
                            data.write(wav, 44, wav.size - 44)
                        }
                        val uri = saveWav("VoiceMorph_Merged_" + System.currentTimeMillis() + ".wav", makeWav(data.toByteArray(), rate))
                        runOnUiThread { toast(if (uri != null) "فایل ترکیبی ذخیره شد" else "ترکیب ناموفق بود"); load() }
                    } catch (e: Exception) { runOnUiThread { toast("ترکیب ناموفق: " + e.message) } }
                }.start()
            }.setNegativeButton("انصراف", null).show()
    }

    private fun makeWav(data: ByteArray, rate: Int): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + data.size); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
        h.putInt(rate); h.putInt(rate * 2); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(data.size)
        return h.array() + data
    }

    private fun saveWav(name: String, bytes: ByteArray): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/VoiceMorph/Recordings")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            contentResolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
            val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            contentResolver.update(uri, done, null, null)
            uri
        } catch (e: Exception) { contentResolver.delete(uri, null, null); throw e }
    }

    private fun rename(clip: Clip) {
        val field = EditText(this).apply { setText(clip.name); selectAll() }
        AlertDialog.Builder(this).setTitle("تغییر نام").setView(field)
            .setPositiveButton("ذخیره") { _, _ ->
                val raw = field.text.toString().trim()
                val name = if (raw.endsWith(".wav", true)) raw else raw + ".wav"
                if (raw.isBlank()) toast("نام معتبر نیست") else {
                    val values = ContentValues().apply { put(MediaStore.Audio.Media.DISPLAY_NAME, name) }
                    try { contentResolver.update(clip.uri, values, null, null); load() }
                    catch (e: Exception) { toast("تغییر نام ناموفق: " + e.message) }
                }
            }.setNegativeButton("انصراف", null).show()
    }

    private fun share(clip: Clip) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"; putExtra(Intent.EXTRA_STREAM, clip.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "اشتراک‌گذاری ضبط"))
    }

    private fun deleteSelected() {
        val chosen = clips.filter { selected.contains(it.uri) }
        if (chosen.isEmpty()) toast("فایلی انتخاب نشده") else confirmDelete(chosen)
    }
    private fun confirmDelete(chosen: List<Clip>) {
        AlertDialog.Builder(this).setMessage("تعداد " + chosen.size + " فایل حذف شود؟")
            .setPositiveButton("حذف") { _, _ ->
                chosen.forEach { try { contentResolver.delete(it.uri, null, null) } catch (_: Exception) {} }
                selected.clear(); load()
            }.setNegativeButton("انصراف", null).show()
    }

    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()
    override fun onDestroy() { stopPlayer(); super.onDestroy() }
}