package com.voicemorph.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TranscriptsActivity : Activity() {
    private lateinit var list: LinearLayout
    private var items: List<TranscriptStore.Transcript> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 18)
            setBackgroundColor(0xff090d19.toInt())
        }
        root.addView(label("آرشیو مکالمه‌ها", 23f))
        root.addView(label("فایل‌ها در Documents/VoiceMorph/Transcripts ذخیره می‌شوند.", 12f))
        root.addView(button("تازه‌سازی") { load() })
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        load()
    }

    override fun onResume() { super.onResume(); if (::list.isInitialized) load() }

    private fun load() {
        try { items = TranscriptStore.list(this); render() }
        catch (e: Exception) { toast("خواندن آرشیو ناموفق بود: ${e.message}") }
    }

    private fun render() {
        list.removeAllViews()
        if (items.isEmpty()) { list.addView(label("هنوز فایل متنی ذخیره نشده است.", 15f)); return }
        items.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(12, 10, 12, 10)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xff141d30.toInt()); cornerRadius = 18f
                }
            }
            card.addView(label(item.name, 15f))
            card.addView(label(String.format(Locale.US, "%.1f KB · %s", item.size / 1024.0,
                SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(item.modified * 1000))), 11f))
            val actions = LinearLayout(this).apply { gravity = Gravity.CENTER }
            actions.addView(button("باز کردن / ویرایش") { edit(item.uri) })
            actions.addView(button("اشتراک") { share(item.uri, item.name) })
            actions.addView(button("بیشتر") { more(item) })
            card.addView(actions)
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
        }
    }

    private fun edit(uri: Uri) {
        try {
            val input = EditText(this).apply {
                setText(TranscriptStore.read(this@TranscriptsActivity, uri))
                setTextColor(Color.WHITE); setHintTextColor(0xff9ba9c3.toInt())
                gravity = Gravity.TOP or Gravity.RIGHT; minLines = 9
                setPadding(12, 12, 12, 12); setBackgroundColor(0xff141d30.toInt())
            }
            AlertDialog.Builder(this).setTitle("ویرایش متن").setView(input)
                .setPositiveButton("ذخیره تغییرات") { _, _ ->
                    try {
                        val current = items.firstOrNull { it.uri == uri } ?: return@setPositiveButton
                        TranscriptStore.save(this, current.name, input.text.toString())
                        TranscriptStore.delete(this, uri)
                        toast("تغییرات ذخیره شد"); load()
                    } catch (e: Exception) { toast("ذخیره ناموفق: ${e.message}") }
                }.setNegativeButton("انصراف", null).show()
        } catch (e: Exception) { toast("باز کردن فایل ناموفق: ${e.message}") }
    }

    private fun share(uri: Uri, name: String) {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, name); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "اشتراک فایل متنی"))
        } catch (e: Exception) { toast("اشتراک‌گذاری ناموفق: ${e.message}") }
    }

    private fun more(item: TranscriptStore.Transcript) {
        AlertDialog.Builder(this).setTitle(item.name)
            .setItems(arrayOf("تغییر نام", "کپی متن", "حذف")) { _, which ->
                when (which) {
                    0 -> rename(item)
                    1 -> copy(item.uri)
                    2 -> AlertDialog.Builder(this).setMessage("این فایل متنی حذف شود؟")
                        .setPositiveButton("حذف") { _, _ ->
                            try { TranscriptStore.delete(this, item.uri); load(); toast("حذف شد") }
                            catch (e: Exception) { toast("حذف ناموفق: ${e.message}") }
                        }.setNegativeButton("انصراف", null).show()
                }
            }.show()
    }

    private fun rename(item: TranscriptStore.Transcript) {
        val field = EditText(this).apply { setText(item.name.removeSuffix(".txt")) }
        AlertDialog.Builder(this).setTitle("نام جدید فایل").setView(field)
            .setPositiveButton("ذخیره") { _, _ ->
                try { TranscriptStore.rename(this, item.uri, field.text.toString()); load() }
                catch (e: Exception) { toast("تغییر نام ناموفق: ${e.message}") }
            }.setNegativeButton("انصراف", null).show()
    }

    private fun copy(uri: Uri) {
        try {
            val clip = android.content.ClipData.newPlainText("متن مکالمه", TranscriptStore.read(this, uri))
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
            toast("متن کپی شد")
        } catch (e: Exception) { toast("کپی ناموفق: ${e.message}") }
    }

    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value; textSize = size; setTextColor(Color.WHITE); setPadding(5, 7, 5, 7)
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value; textSize = 10f; setOnClickListener { action() }
    }
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
}
