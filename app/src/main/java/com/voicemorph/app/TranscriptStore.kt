package com.voicemorph.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

object TranscriptStore {
    data class Transcript(val uri: Uri, val name: String, val size: Long, val modified: Long)
    private val collection: Uri get() = MediaStore.Files.getContentUri("external")
    private const val folder = "Documents/VoiceMorph/Transcripts/"

    fun save(context: Context, name: String, text: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName(name))
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(collection, values) ?: error("ساخت فایل TXT ناموفق بود")
        try {
            context.contentResolver.openOutputStream(uri, "w")!!.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
            if (Build.VERSION.SDK_INT >= 29) {
                val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, ready, null, null)
            }
            return uri
        } catch (e: Exception) {
            context.contentResolver.delete(uri, null, null)
            throw e
        }
    }

    fun list(context: Context): List<Transcript> {
        val result = mutableListOf<Transcript>()
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        val selection = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH + " = ?" else
            MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?"
        val args = if (Build.VERSION.SDK_INT >= 29) arrayOf(folder) else arrayOf("Conversation_%")
        context.contentResolver.query(collection, projection, selection, args,
            MediaStore.MediaColumns.DATE_MODIFIED + " DESC")?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            while (cursor.moveToNext()) {
                val uri = Uri.withAppendedPath(collection, cursor.getLong(idCol).toString())
                result.add(Transcript(uri, cursor.getString(nameCol) ?: "متن", cursor.getLong(sizeCol), cursor.getLong(dateCol)))
            }
        }
        return result
    }

    fun read(context: Context, uri: Uri): String =
        context.contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }

    fun rename(context: Context, uri: Uri, name: String) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, safeName(name)) }
        if (context.contentResolver.update(uri, values, null, null) <= 0) error("تغییر نام فایل انجام نشد")
    }

    fun delete(context: Context, uri: Uri) {
        if (context.contentResolver.delete(uri, null, null) <= 0) error("حذف فایل انجام نشد")
    }

    private fun safeName(value: String): String {
        val cleaned = value.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "Conversation" }
        return if (cleaned.endsWith(".txt", true)) cleaned else "$cleaned.txt"
    }
}
