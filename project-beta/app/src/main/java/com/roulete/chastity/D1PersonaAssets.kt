package com.roulete.chastity

import java.io.FileNotFoundException
import java.util.UUID
import org.json.JSONObject

/** An optional, signed private debug asset overlay. Public builds contain no supplied persona text. */
internal class D1PersonaAssets(private val readAsset: (String) -> String) {
    fun present(): Boolean = try { readAsset("persona-d1/release.json"); true } catch (_: FileNotFoundException) { false }

    fun load(label: String): LabVersion {
        require(label in names)
        try {
            val manifest = JSONObject(readAsset("persona-d1/release.json"))
            check(manifest.getInt("schema") == 1)
            val raw = readAsset("persona-d1/$label.json")
            val hash = dialogueFingerprint(raw)
            check(hash == manifest.getJSONObject("packs").getString(label))
            val pack = SafeRolePack.importPackage(raw)
            check(pack.markdown?.size == 7 && pack.lines.isEmpty() && pack.styles.isEmpty())
            return LabVersion(UUID.nameUUIDFromBytes("d1:$hash".toByteArray()), label, pack, exactSource = true, origin = PersonaOrigin.OfficialD1).seal()
        } catch (invalid: RoleMarkdownException) {
            throw PersonaConfigurationException("$label · ${invalid.detail}")
        } catch (_: Exception) {
            throw PersonaConfigurationException("$label 私人资源缺失或校验失败")
        }
    }

    fun versions(): List<LabVersion> = names.map(::load)

    companion object {
        val names = listOf("D1-Compact", "D1-Full", "D1-Extended")
        const val Full = "D1-Full"
        const val DefaultChatBudget = 16000
    }
}
