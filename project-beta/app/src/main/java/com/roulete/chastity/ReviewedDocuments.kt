package com.roulete.chastity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ReviewedDocumentType(val extension: String) { Json("json"), Text("txt") }
internal data class ReviewedDocument(val type: ReviewedDocumentType, val name: String, val text: String)

internal fun copyReviewedDocument(context: Context, text: String): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    val clip = ClipData.newPlainText("脱敏请求记录", text)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    clipboard.setPrimaryClip(clip)
    return true
}

internal fun readSafeRoleDocument(context: Context, uri: Uri): SafeRolePack {
    val stream = checkNotNull(context.contentResolver.openInputStream(uri))
    val bytes = stream.use { input ->
        val field = ByteArray(SafeRolePackLimit + 1)
        var read = 0
        while (read < field.size) {
            val next = input.read(field, read, field.size - read)
            if (next <= 0) break
            read += next
        }
        require(read in 1..SafeRolePackLimit)
        field.copyOf(read)
    }
    return SafeRolePack.importPackage(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
}

/** Keeps only the approved sanitized document while Android's file chooser is open. */
@Composable
internal fun rememberReviewedDocumentExport(context: Context, completed: (Boolean) -> Unit): (ReviewedDocument) -> Unit {
    val scope = rememberCoroutineScope()
    val onCompleted by rememberUpdatedState(completed)
    var pending by remember { mutableStateOf<ReviewedDocument?>(null) }

    fun finish(uri: Uri?) {
        val document = pending
        pending = null
        if (uri == null || document == null) return
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8)
                        .use { it.write(document.text) }
                }.isSuccess
            }
            onCompleted(saved)
        }
    }

    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), ::finish)
    val text = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), ::finish)
    return { document ->
        if (pending == null) {
            pending = document
            try {
                when (document.type) {
                    ReviewedDocumentType.Json -> json.launch(document.name)
                    ReviewedDocumentType.Text -> text.launch(document.name)
                }
            } catch (_: Exception) {
                pending = null
                onCompleted(false)
            }
        }
    }
}
