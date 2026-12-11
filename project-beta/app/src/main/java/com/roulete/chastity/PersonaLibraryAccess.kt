package com.roulete.chastity

import android.content.Context
import java.io.File
import java.util.UUID

internal fun personaLabRepository(context: Context, accountScope: String?): PersonaLabRepository {
    val partition = dialogueFingerprint("persona-lab-install-scope:${accountScope ?: "offline"}")
    return PersonaLabRepository(File(context.noBackupFilesDir, "persona-lab/$partition.bin"), PersonaLabDeviceProtection)
}

internal data class PersonaLibraryBase(val initial: PersonaSelection, val seeds: List<LabVersion>)

/** Existing preferences are read once to seed the official baseline; publication never writes them. */
internal fun personaLibraryBase(
    old: List<SafeRoleVersion>,
    builtIn: () -> SafeRolePack,
    d1: List<LabVersion>,
    d1Selected: Boolean,
): PersonaLibraryBase {
    val legacy = old.mapIndexed { index, version ->
        LabVersion(version.id, if (index == 0) "升级前正式角色" else "旧正式角色 · ${index + 1}",
            version.pack, archived = index != 0, at = version.at, origin = PersonaOrigin.PreviousOfficial).seal()
    }.ifEmpty {
        val pack = builtIn()
        val id = UUID.nameUUIDFromBytes("legacy-official:${PersonaManifest.of(pack).content}".toByteArray(Charsets.UTF_8))
        listOf(LabVersion(id, "升级前内置正式角色", pack, origin = PersonaOrigin.PreviousOfficial, builtIn = true).seal())
    }
    val full = if (d1Selected) d1.firstOrNull { it.label == D1PersonaAssets.Full } else null
    val initial = if (full == null) PersonaSelection(legacy.first(), PersonaProfile.Legacy) else PersonaSelection(full, PersonaProfile.D1)
    return PersonaLibraryBase(initial, d1 + legacy)
}
