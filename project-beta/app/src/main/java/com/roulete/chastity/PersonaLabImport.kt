package com.roulete.chastity

import java.io.File
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.ZipFile

internal data class LabImport(val versions: List<Pair<String, SafeRolePack>> = emptyList(), val scenes: List<LabScene> = emptyList(),
    val libraryVersions: List<LabVersion> = emptyList(),
)

internal fun InputStream.readLabText(): String {
    val bytes = readLabBytes(PersonaLabImportLimit)
    require(bytes.size in 1..PersonaLabImportLimit) { "导入的文字文件超过 256 KiB 或为空" }
    return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
}

internal fun InputStream.readLabBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count <= 0) break
        require(output.size() + count <= limit) { "导入文件超过大小上限" }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal fun readLabZip(file: File, ephemeral: Boolean = false): LabImport = ZipFile(file).use { zip ->
    if (ephemeral) file.delete()
    val entries = zip.entries().asSequence().filterNot { it.isDirectory }.take(101).toList()
    require(entries.size <= 100 && entries.map { it.name }.distinct().size == entries.size) { "ZIP 含太多文件或重名" }
    val roles = entries.filter { it.name.matches(Regex("next/Import/[^/\\\\]+\\.json")) }
    val scenes = entries.filter { it.name.matches(Regex("next/[^/\\\\]+\\.jsonl")) }
    require(roles.size in 1..6 && scenes.size == 1) { "ZIP 须包含 next/Import 下的角色 JSON 和 next 下的一份场景 JSONL" }
    LabImport(roles.sortedBy { it.name }.map { entry ->
        val label = entry.name.substringAfterLast('/').removeSuffix(".json")
        val pack = zip.getInputStream(entry).use { SafeRolePack.importPackage(it.readLabText()) }
        label to pack
    }, parseLabScenes(zip.getInputStream(scenes.single()).use { it.readLabText() }))
}
