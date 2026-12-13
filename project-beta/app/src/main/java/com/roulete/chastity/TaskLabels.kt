package com.roulete.chastity

import com.roulete.chastity.bridge.categoryForBridge
import com.roulete.chastity.bridge.ordinaryCategories
import com.roulete.chastity.bridge.ordinaryTaskSchedule
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

// Local organization only. Neither DailyTask nor a Bridge request contains these keys.
// Daily rows reuse the same ID after reset. The business day separates their instances.
internal data class TaskLabel(val id: String, val name: String)
// Native edits can change the source to Custom. The missions primary key survives.
internal val DailyTask.seriesKey get() = id
internal fun DailyTask.instanceKey(day: String) =
    (if (ordinaryTaskSchedule() == "once") "once" else day) + ":" + seriesKey

internal data class TaskLabels(
    val custom: List<TaskLabel> = emptyList(),
    val instances: Map<String,String> = emptyMap(),
    val templates: Map<String,String> = emptyMap(),
) {
    val choices get() = ordinaryCategories.map { TaskLabel(it.key,it.value) } + custom
    fun label(task: DailyTask, day: String): String {
        val key = instances[task.instanceKey(day)] ?: templates[task.seriesKey] ?: task.categoryForBridge()
        return choices.firstOrNull { it.id == key }?.name ?: "未分类"
    }

    // null removes an override; "" explicitly suppresses any inherited/automatic label.
    fun assign(tasks: List<DailyTask>, day: String, key: String?, template: Boolean): TaskLabels {
        require(tasks.isNotEmpty() && (key.isNullOrEmpty() || choices.any { it.id == key }))
        val next = (if (template) templates else instances).toMutableMap()
        tasks.forEach {
            require(!template || it.ordinaryTaskSchedule() == "daily")
            val ref = if (template) it.seriesKey else it.instanceKey(day)
            if (key == null) next.remove(ref) else next[ref] = key
        }
        return if (template) copy(templates = next) else copy(instances = next)
    }

    fun name(id: String?, input: String): TaskLabels {
        val value = input.trim()
        require(value.length in 1..24 && value.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
        require(value != "未分类" && choices.none { it.name == value && it.id != id })
        if (id == null) return copy(custom = custom + TaskLabel(UUID.randomUUID().toString(),value))
        require(custom.any { it.id == id })
        return copy(custom = custom.map { if (it.id == id) it.copy(name = value) else it })
    }

    fun move(index: Int, step: Int) = copy(custom = custom.toMutableList().apply {
        add(index + step, removeAt(index))
    })

    // Empty ID always denotes an explicit override, including when no other choice exists.
    fun deletionTargets(id: String): List<TaskLabel> =
        listOf(TaskLabel("", "设为未分类")) + choices.filterNot { it.id == id }

    fun delete(id: String, destination: String): TaskLabels {
        require(custom.any { it.id == id })
        require(destination != id && deletionTargets(id).any { it.id == destination })
        // Walk stored references, not just today's visible tasks. Unrelated overrides
        // (including explicit unclassified) must keep taking precedence over templates.
        fun migrate(values: Map<String,String>) = values.mapValues { (_, key) ->
            if (key == id) destination else key
        }
        return TaskLabels(custom.filterNot { it.id == id }, migrate(instances), migrate(templates))
    }

    fun encode(): String = JSONObject().put("format",1)
        .put("custom",JSONArray().apply { custom.forEach { put(JSONArray().put(it.id).put(it.name)) } })
        .put("instances",JSONObject(instances)).put("templates",JSONObject(templates)).toString()

    companion object {
        fun decode(raw: String): TaskLabels {
            val root = JSONObject(raw)
            require(root.getInt("format") == 1)
            fun values(key: String) = root.getJSONObject(key).let { obj ->
                obj.keys().asSequence().associateWith { obj.getString(it) }
            }
            val list = root.getJSONArray("custom")
            return TaskLabels(List(list.length()) { index ->
                val item = list.getJSONArray(index)
                TaskLabel(item.getString(0),item.getString(1))
            }, values("instances"), values("templates"))
        }

        // v18 stores an explicit category in the mission itself, with no distinction
        // between user and creation defaults. Preserve it locally before native reset.
        fun fromLegacy(tasks: List<DailyTask>, day: String): TaskLabels {
            val selected = tasks.filter { it.bridgeCategory in ordinaryCategories }
            return TaskLabels(instances = selected.filter { it.ordinaryTaskSchedule() == "once" }
                .associate { it.instanceKey(day) to checkNotNull(it.bridgeCategory) },
                templates = selected.filter { it.ordinaryTaskSchedule() == "daily" }
                    .associate { it.seriesKey to checkNotNull(it.bridgeCategory) })
        }
    }
}

// Only the task UI writes this private metadata. One atomic replace covers category
// removal, all references and batch edits. A stale editor cannot overwrite newer data.
internal class TaskLabelStore(directory: File) {
    private val file = File(directory, "task-labels-v1.json")
    fun open(tasks: List<DailyTask>, day: String) = synchronized(lock) {
        if (file.exists()) read() else TaskLabels.fromLegacy(tasks, day).also { write(it) }
    }

    fun save(before: TaskLabels, next: TaskLabels) = synchronized(lock) {
        check(read() == before)
        write(next)
    }

    private fun read() = TaskLabels.decode(file.readText())
    private fun write(value: TaskLabels) {
        val tmp = File.createTempFile("labels-", ".tmp", file.parentFile)
        try {
            tmp.outputStream().use { it.write(value.encode().toByteArray()); it.fd.sync() }
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
    private companion object { val lock = Any() }
}
