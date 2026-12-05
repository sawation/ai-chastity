package com.roulete.chastity

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

@Entity(tableName = "ruriko_records")
data class RurikoRecord(
    @PrimaryKey val key: String,
    val body: String,
    val updatedAt: Long,
)

@Dao
interface RurikoDao {
    @Query("SELECT * FROM ruriko_records WHERE `key` = :key LIMIT 1")
    fun get(key: String): RurikoRecord?

    @Query("SELECT * FROM ruriko_records")
    fun all(): List<RurikoRecord>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(record: RurikoRecord)
}

@Database(entities = [RurikoRecord::class], version = 1, exportSchema = false)
abstract class RurikoDatabase : RoomDatabase() {
    abstract fun dao(): RurikoDao

    companion object {
        @Volatile private var instance: RurikoDatabase? = null

        fun get(context: Context): RurikoDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, RurikoDatabase::class.java, "ruriko.db")
                    .allowMainThreadQueries()
                    .build()
                    .also { instance = it }
            }
    }
}

internal data class NovelQuota(
    val limit: Int = 5,
    val intervalSec: Int = 60,
    val used: Int = 0,
    val day: String = "",
    val lastAt: Long = 0L,
    val allowSpend: Boolean = false,
    val model: String = "nai-diffusion-4-5-full",
)

internal object RurikoStore {
    val documents = listOf(
        "doc:system" to "核心人格",
        "doc:character" to "人格比例",
        "doc:examples" to "语气示例",
        "doc:worldview" to "世界观",
        "skill:personality" to "人格与情绪",
        "skill:speech-style" to "语言",
        "skill:natural-dialogue" to "自然对话",
        "skill:relationship" to "关系",
        "skill:life-management" to "生活管理",
        "skill:supervision" to "检查追责",
        "skill:punishment" to "处罚说明",
        "skill:reward" to "奖励说明",
        "skill:novelai-image" to "生图说明",
    )

    fun body(context: Context, key: String): String {
        val saved = RurikoDatabase.get(context).dao().get(key)?.body
        if (saved != null) return saved
        return defaultBody(context, key)
    }

    fun save(context: Context, key: String, body: String) {
        RurikoDatabase.get(context).dao().insert(RurikoRecord(key, body, System.currentTimeMillis()))
    }

    fun restore(context: Context, key: String) {
        save(context, key, defaultBody(context, key))
    }

    fun restoreDocuments(context: Context) {
        documents.forEach { (key, _) -> restore(context, key) }
        restore(context, "config:punishment")
        restore(context, "config:reward")
        restore(context, "config:management")
        restore(context, "visual:appearance")
        restore(context, "visual:style")
        restore(context, "visual:outfits")
    }

    fun clearMemory(context: Context) {
        listOf("memory:rules", "memory:tasks", "memory:relationship", "memory:visual").forEach { restore(context, it) }
    }

    fun snapshot(context: Context): RurikoPack {
        val style = JSONObject(body(context, "visual:style").ifBlank { "{}" })
        return RurikoPack(
            system = stripFront(body(context, "doc:system")),
            character = body(context, "doc:character"),
            worldview = stripFront(body(context, "doc:worldview")),
            examples = body(context, "doc:examples"),
            skills = documents.filter { it.first.startsWith("skill:") }.associate { (key, _) ->
                key.removePrefix("skill:") to stripFront(body(context, key))
            },
            punishment = body(context, "config:punishment"),
            reward = body(context, "config:reward"),
            management = body(context, "config:management"),
            appearance = JSONObject(body(context, "visual:appearance").ifBlank { "{\"prompt\":\"\"}" }).optString("prompt"),
            style = style.optString("prompt"),
            negative = style.optString("negative_prompt"),
            outfits = body(context, "visual:outfits"),
            memoryRules = body(context, "memory:rules"),
            memoryTasks = body(context, "memory:tasks"),
            memoryRelationship = body(context, "memory:relationship"),
            memoryVisual = body(context, "memory:visual"),
        )
    }

    fun exportJson(context: Context): String {
        val root = JSONObject().put("version", "4.0")
        val records = JSONObject()
        val keys = documents.map { it.first } + listOf(
            "config:punishment",
            "config:reward",
            "config:management",
            "visual:appearance",
            "visual:style",
            "visual:outfits",
            "memory:rules",
            "memory:tasks",
            "memory:relationship",
            "memory:visual",
        )
        keys.forEach { records.put(it, body(context, it)) }
        return root.put("records", records).toString()
    }

    fun importJson(context: Context, raw: String) {
        val records = JSONObject(raw).optJSONObject("records") ?: throw IllegalArgumentException("这个文件不是角色包。")
        val keys = records.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!key.startsWith("doc:") && !key.startsWith("skill:") && !key.startsWith("config:") && !key.startsWith("visual:") && !key.startsWith("memory:")) {
                continue
            }
            save(context, key, records.optString(key))
        }
    }

    fun token(context: Context): String = secret(context).getString("novelai_token", "").orEmpty()

    fun saveToken(context: Context, token: String) {
        secret(context).edit().putString("novelai_token", token.trim()).apply()
    }

    fun quota(context: Context): NovelQuota {
        val json = runCatching { JSONObject(body(context, "quota:novelai")) }.getOrNull() ?: return NovelQuota()
        return NovelQuota(
            limit = json.optInt("limit", 5).coerceIn(1, 50),
            intervalSec = json.optInt("intervalSec", 60).coerceIn(10, 3600),
            used = json.optInt("used", 0),
            day = json.optString("day"),
            lastAt = json.optLong("lastAt", 0L),
            allowSpend = json.optBoolean("allowSpend", false),
            model = json.optString("model", "nai-diffusion-4-5-full").ifBlank { "nai-diffusion-4-5-full" },
        )
    }

    fun saveQuota(context: Context, quota: NovelQuota) {
        save(
            context,
            "quota:novelai",
            JSONObject()
                .put("limit", quota.limit)
                .put("intervalSec", quota.intervalSec)
                .put("used", quota.used)
                .put("day", quota.day)
                .put("lastAt", quota.lastAt)
                .put("allowSpend", quota.allowSpend)
                .put("model", quota.model)
                .toString(),
        )
    }

    fun rememberRelationship(context: Context, text: String) {
        val clean = text.trim().take(240)
        if (clean.isBlank()) return
        val current = JSONObject(body(context, "memory:relationship").ifBlank { "{}" })
        val notes = current.optJSONArray("notes") ?: JSONArray()
        notes.put(JSONObject().put("text", clean).put("at", System.currentTimeMillis()))
        while (notes.length() > 30) notes.remove(0)
        current.put("notes", notes)
        save(context, "memory:relationship", current.toString())
    }

    fun upsertRule(context: Context, rule: JSONObject) {
        val name = rule.optString("name").trim()
        val applies = rule.optString("applies").trim()
        if (name.isBlank() || !RurikoLogic.ruleAllowed(name, applies)) return
        val rules = JSONArray(body(context, "memory:rules").ifBlank { "[]" })
        var replaced = false
        for (index in 0 until rules.length()) {
            val item = rules.optJSONObject(index) ?: continue
            if (item.optString("name") == name) {
                rules.put(index, rule.put("status", "active").put("at", System.currentTimeMillis()))
                replaced = true
            }
        }
        if (!replaced) rules.put(rule.put("status", "active").put("at", System.currentTimeMillis()))
        save(context, "memory:rules", rules.toString())
    }

    fun revokeRule(context: Context, name: String) {
        val rules = JSONArray(body(context, "memory:rules").ifBlank { "[]" })
        for (index in 0 until rules.length()) {
            val item = rules.optJSONObject(index) ?: continue
            if (item.optString("name") == name) item.put("status", "revoked")
        }
        save(context, "memory:rules", rules.toString())
    }

    fun addPunishments(context: Context, choices: List<PunishmentChoice>) {
        val library = JSONObject(body(context, "config:punishment"))
        val items = library.optJSONArray("items") ?: JSONArray()
        val tasks = JSONArray(body(context, "memory:tasks").ifBlank { "[]" })
        choices.forEach { choice ->
            var name = choice.id
            var unit = ""
            var category = ""
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                if (item.optString("id") == choice.id) {
                    name = item.optString("name")
                    unit = item.optString("unit")
                    category = item.optString("category")
                }
            }
            tasks.put(
                JSONObject()
                    .put("id", choice.id)
                    .put("name", name)
                    .put("amount", choice.amount)
                    .put("unit", unit)
                    .put("category", category)
                    .put("status", "assigned")
                    .put("at", System.currentTimeMillis()),
            )
        }
        save(context, "memory:tasks", tasks.toString())
    }

    fun stopActivePunishments(context: Context) {
        val tasks = JSONArray(body(context, "memory:tasks").ifBlank { "[]" })
        for (index in 0 until tasks.length()) {
            val item = tasks.optJSONObject(index) ?: continue
            val status = item.optString("status")
            if (status == "assigned" || status == "in_progress" || status == "awaiting_review") item.put("status", "cancelled")
        }
        save(context, "memory:tasks", tasks.toString())
    }

    fun physicalUsedToday(context: Context, now: Long = System.currentTimeMillis()): Pair<Int, Int> {
        val tasks = runCatching { JSONArray(body(context, "memory:tasks")) }.getOrNull() ?: return 0 to 0
        val day = LocalDate.ofInstant(java.time.Instant.ofEpochMilli(now), ZoneId.systemDefault())
        var minutes = 0
        var reps = 0
        for (index in 0 until tasks.length()) {
            val item = tasks.optJSONObject(index) ?: continue
            if (item.optString("category") != "physical" || item.optString("status") == "cancelled") continue
            val at = item.optLong("at")
            val itemDay = LocalDate.ofInstant(java.time.Instant.ofEpochMilli(at), ZoneId.systemDefault())
            if (itemDay != day) continue
            if (item.optString("unit") == "分钟") minutes += item.optInt("amount")
            if (item.optString("unit") == "次") reps += item.optInt("amount")
        }
        return minutes to reps
    }

    fun activePunishmentLabel(context: Context): String? {
        val tasks = runCatching { JSONArray(body(context, "memory:tasks")) }.getOrNull() ?: return null
        val names = buildList {
            for (index in 0 until tasks.length()) {
                val item = tasks.optJSONObject(index) ?: continue
                val status = item.optString("status")
                if (status == "assigned" || status == "in_progress" || status == "awaiting_review") {
                    add("${item.optString("name")} ${item.optInt("amount")}${item.optString("unit")}")
                }
            }
        }
        return names.takeIf { it.isNotEmpty() }?.joinToString("、")
    }

    fun saveVisual(context: Context, scene: ScenePrompt) {
        save(context, "memory:visual", JSONObject().put("mode", scene.mode).put("tags", RurikoLogic.dynamicTags(scene)).put("at", System.currentTimeMillis()).toString())
    }

    fun setPunishmentEnabled(context: Context, id: String, enabled: Boolean) {
        val root = JSONObject(body(context, "config:punishment"))
        val items = root.optJSONArray("items") ?: return
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            if (item.optString("id") == id) item.put("enabled", enabled)
        }
        save(context, "config:punishment", root.toString())
    }

    fun setRewardEnabled(context: Context, id: String, enabled: Boolean) {
        val root = JSONObject(body(context, "config:reward"))
        val items = root.optJSONArray("items") ?: return
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            if (item.optString("id") == id) item.put("enabled", enabled)
        }
        save(context, "config:reward", root.toString())
    }

    fun setManagementLevel(context: Context, level: Int) {
        val root = JSONObject(body(context, "config:management").ifBlank { "{}" })
        root.put("default_level", level.coerceIn(0, 3))
        save(context, "config:management", root.toString())
    }

    private fun defaultBody(context: Context, key: String): String {
        val path = when (key) {
            "doc:system" -> "ruriko/SYSTEM.md"
            "doc:character" -> "ruriko/character.json"
            "doc:examples" -> "ruriko/dialogue-examples.json"
            "doc:worldview" -> "ruriko/worldview.md"
            "config:punishment" -> "ruriko/config/punishment-library.json"
            "config:reward" -> "ruriko/config/reward-library.json"
            "config:management" -> "ruriko/config/management-rules.json"
            "visual:appearance" -> "ruriko/visual/appearance.json"
            "visual:style" -> "ruriko/visual/style.json"
            "visual:outfits" -> "ruriko/visual/outfit-presets.json"
            "memory:rules" -> "ruriko/memory/active-rules.json"
            "memory:tasks" -> "ruriko/memory/pending-tasks.json"
            "memory:relationship" -> "ruriko/memory/relationship.json"
            "memory:visual" -> "ruriko/memory/visual-state.json"
            "quota:novelai" -> return NovelQuota().let {
                JSONObject().put("limit", it.limit).put("intervalSec", it.intervalSec).put("used", 0).put("day", "").put("lastAt", 0).put("allowSpend", false).put("model", it.model).toString()
            }
            else -> if (key.startsWith("skill:")) "ruriko/skills/${key.removePrefix("skill:")}/SKILL.md" else return ""
        }
        return runCatching { context.assets.open(path).bufferedReader().use { it.readText() } }.getOrDefault("")
    }

    private fun secret(context: Context) = EncryptedSharedPreferences.create(
        context.applicationContext,
        "ruriko_secret",
        MasterKey.Builder(context.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )
}

internal fun stripFront(text: String): String {
    if (!text.trimStart().startsWith("---")) return text.trim()
    val end = text.indexOf("\n---", 3)
    return if (end < 0) text.trim() else text.substring(end + 4).trim()
}
