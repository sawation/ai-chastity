package com.roulete.chastity

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

internal data class VaultItem(val id: String, val addedAt: Long)

internal object VaultStore {
    private const val Index = "vault_index"

    fun list(context: Context): List<VaultItem> {
        val raw = context.getSharedPreferences("roulete_store", Context.MODE_PRIVATE).getString(Index, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(VaultItem(item.optString("id"), item.optLong("addedAt")))
            }
        }.filter { file(context, it.id, "full").exists() }
    }

    fun import(context: Context, bitmap: Bitmap) {
        val id = UUID.randomUUID().toString()
        write(context, file(context, id, "full"), bitmap, 1280, 82)
        write(context, file(context, id, "thumb"), blur(bitmap), 240, 70)
        val items = list(context) + VaultItem(id, System.currentTimeMillis())
        val array = JSONArray()
        items.takeLast(80).forEach { item ->
            array.put(JSONObject().put("id", item.id).put("addedAt", item.addedAt))
        }
        context.getSharedPreferences("roulete_store", Context.MODE_PRIVATE).edit().putString(Index, array.toString()).apply()
    }

    fun thumbnail(context: Context, id: String): Bitmap? = read(context, file(context, id, "thumb"))

    fun original(context: Context, id: String): Bitmap? = read(context, file(context, id, "full"))

    private fun blur(source: Bitmap): Bitmap {
        val tiny = Bitmap.createScaledBitmap(source, 24, (24f * source.height / source.width).toInt().coerceAtLeast(24), true)
        return Bitmap.createScaledBitmap(tiny, 240, (240f * tiny.height / tiny.width).toInt().coerceAtLeast(240), true)
    }

    private fun write(context: Context, file: File, bitmap: Bitmap, longest: Int, quality: Int) {
        val scaled = if (maxOf(bitmap.width, bitmap.height) <= longest) bitmap else {
            val scale = longest.toFloat() / maxOf(bitmap.width, bitmap.height)
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        }
        val bytes = ByteArrayOutputStream().apply { scaled.compress(Bitmap.CompressFormat.JPEG, quality, this) }.toByteArray()
        if (file.exists()) file.delete()
        encrypted(context, file).openFileOutput().use { it.write(bytes) }
    }

    private fun read(context: Context, file: File): Bitmap? {
        if (!file.exists()) return null
        return runCatching {
            encrypted(context, file).openFileInput().use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    private fun encrypted(context: Context, file: File): EncryptedFile {
        val key = MasterKey.Builder(context.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedFile.Builder(
            context.applicationContext,
            file,
            key,
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
        ).build()
    }

    private fun file(context: Context, id: String, kind: String): File {
        val dir = File(context.filesDir, "vault").apply { mkdirs() }
        return File(dir, "$id.$kind")
    }
}
