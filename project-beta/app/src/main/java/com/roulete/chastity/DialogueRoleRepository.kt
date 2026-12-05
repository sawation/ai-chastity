package com.roulete.chastity

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

// V2 owns this file. It contains no transcript, provider credentials or V1 state.
internal class DialogueRoleRepository(private val file: File) {
    fun read(): DialogueLocalRole = synchronized(fileLock) { readLocked() }

    fun update(transform: (DialogueLocalRole) -> DialogueLocalRole): DialogueLocalRole = synchronized(fileLock) {
        val before = readLocked()
        val after = transform(before)
        if (after != before) writeLocked(after)
        after
    }

    private fun readLocked(): DialogueLocalRole {
        if (!file.exists()) return DialogueLocalRole()
        check(file.length() in 1..MaxFileBytes)
        val root = JSONObject(file.readText(Charsets.UTF_8))
        check(root.getInt("format") == 1)
        val mood = root.getJSONObject("mood")
        val values = mood.getJSONArray("values")
        check(values.length() == DialogueMoodDimension.entries.size)
        val growth = root.getJSONObject("growth")
        val versions = growth.getJSONArray("versions")
        check(versions.length() in 1..GrowthVersionLimit)
        val reminder = root.getJSONObject("reminder")
        return DialogueLocalRole(
            moodEnabled = root.getBoolean("moodEnabled"),
            mood = DialogueMood(mood.getLong("updatedAt"), List(values.length(), values::getDouble)),
            growth = DialogueGrowth(growth.getBoolean("frozen"), List(versions.length()) { index ->
                val entry = versions.getJSONObject(index)
                val hints = entry.getJSONArray("hints")
                check(hints.length() <= GrowthHintLimit)
                DialogueGrowthVersion(
                    id = entry.getLong("id"),
                    hints = List(hints.length()) { index -> DialogueStyleHint.valueOf(hints.getString(index)) },
                    confirmedAt = entry.getLong("confirmedAt"),
                    restoredFrom = if (entry.isNull("restoredFrom")) null else entry.getLong("restoredFrom"),
                )
            }),
            reminder = DialogueReminderSettings(
                enabled = reminder.getBoolean("enabled"),
                topic = DialogueReminderTopic.valueOf(reminder.getString("topic")),
                scheduledMinute = reminder.getInt("scheduledMinute"),
                quietStart = reminder.getInt("quietStart"),
                quietEnd = reminder.getInt("quietEnd"),
            ),
            lastReminder = root.optJSONObject("lastReminder")?.let {
                DialogueReminderDelivery(it.getLong("timestamp"), LocalDate.parse(it.getString("localDay")))
            },
        )
    }

    private fun writeLocked(state: DialogueLocalRole) {
        val versions = state.growth.versions.map { version ->
            JSONObject().put("id", version.id)
                .put("hints", JSONArray(version.hints.map { it.name }))
                .put("confirmedAt", version.confirmedAt)
                .put("restoredFrom", version.restoredFrom ?: JSONObject.NULL)
        }
        val reminder = state.reminder
        val payload = JSONObject()
            .put("format", 1)
            .put("moodEnabled", state.moodEnabled)
            .put("mood", JSONObject().put("updatedAt", state.mood.updatedAt).put("values", JSONArray(state.mood.values)))
            .put("growth", JSONObject().put("frozen", state.growth.frozen).put("versions", JSONArray(versions)))
            .put("reminder", JSONObject()
                .put("enabled", reminder.enabled)
                .put("topic", reminder.topic.name)
                .put("scheduledMinute", reminder.scheduledMinute)
                .put("quietStart", reminder.quietStart)
                .put("quietEnd", reminder.quietEnd))
            .put("lastReminder", state.lastReminder?.let {
                JSONObject().put("timestamp", it.timestamp).put("localDay", it.localDay.toString())
            } ?: JSONObject.NULL)
            .toString()
            .toByteArray(Charsets.UTF_8)
        check(payload.size <= MaxFileBytes)
        val directory = checkNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        val temporary = Files.createTempFile(directory.toPath(), ".dialogue-role-", ".tmp")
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

    private companion object {
        const val MaxFileBytes = 64 * 1024L
        val fileLock = Any()
    }
}
