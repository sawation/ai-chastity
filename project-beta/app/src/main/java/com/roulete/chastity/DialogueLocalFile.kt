package com.roulete.chastity

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.json.JSONObject

internal fun writeDialogueLocalFile(file: File, json: JSONObject, maxBytes: Long) =
    writeDialogueLocalFile(file, json.toString().toByteArray(Charsets.UTF_8), maxBytes)

internal fun writeDialogueLocalFile(file: File, payload: ByteArray, maxBytes: Long) {
    check(payload.size <= maxBytes)
    val directory = checkNotNull(file.parentFile)
    check(directory.isDirectory || directory.mkdirs())
    val temporary = Files.createTempFile(directory.toPath(), ".dialogue-", ".tmp")
    try {
        FileOutputStream(temporary.toFile()).use { stream ->
            stream.write(payload)
            stream.fd.sync()
        }
        Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
}

internal fun dialogueFingerprint(value: String): String = dialogueFingerprint(value.toByteArray(Charsets.UTF_8))

internal fun dialogueFingerprint(value: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(value)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
