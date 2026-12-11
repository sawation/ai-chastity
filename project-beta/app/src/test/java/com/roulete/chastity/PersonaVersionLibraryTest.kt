package com.roulete.chastity

import java.io.File
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonaVersionLibraryTest {
    @get:Rule val files = TemporaryFolder()
    private val protection = AesPromptBodyProtection { SecretKeySpec(ByteArray(32) { 8 }, "AES") }
    private val router = testRurikoPersona()
    private val settings = LabSettings("gpt-synthetic-model", "medium", 16000, false, LabContextOptions())
    private val scene = LabScene("S01", "校验场景", listOf("离线校验。"))
    private val previous = LabVersion(UUID.randomUUID(), "正式旧版", pack("旧版"), at = 101, origin = PersonaOrigin.PreviousOfficial).seal()
    private val initial = PersonaSelection(previous, PersonaProfile.Legacy)

    private fun pack(tag: String) = SafeRolePack(markdown = RurikoSkillRouter.requiredModules.associateWith {
        "# ${it.file}\n\n资料 ${it.label} $tag。\n末行资料。\n"
    })

    private fun store() = File(files.newFolder(), "library.bin")
    private fun repo(file: File) = PersonaLabRepository(file, protection)

    @Test
    fun importExportPreservesExactMarkdownAndDetectsTamperedRedundantOrUnknownModules() {
        val base = LabVersion(UUID.randomUUID(), "导出版本", pack("导入校验"), at = 42,
            origin = PersonaOrigin.Edited, notes = "本地备注").seal()
        val export = base.exportPersona()
        val imported = importPersona(export.toString(), "文件名")
        assertNotEquals(base.id, imported.id)
        assertEquals(base.id, imported.importedFrom)
        assertEquals(PersonaImportSource(base.at, base.parent, base.origin), imported.importedSource)
        assertEquals(base.notes, imported.notes)
        assertEquals(base.checkedManifest(), imported.checkedManifest())
        assertEquals(base.pack.markdown, imported.pack.markdown)
        assertTrue(imported.preflight().isEmpty())

        val differentOrder = imported.pack.copy(markdown = imported.pack.markdown!!.entries.reversed().associate { it.toPair() })
        assertEquals(imported.checkedManifest(), PersonaManifest.of(differentOrder))
        val altered = export.getJSONObject("pack").getJSONObject("markdown")
        altered.put("SYSTEM", altered.getString("SYSTEM") + "新增资料。")
        val hashError = assertThrows(RoleMarkdownException::class.java) { importPersona(export.toString(), "文件名") }
        assertTrue(hashError.detail.contains("SYSTEM"))

        val unknown = imported.pack.packageJson().apply { getJSONObject("markdown").put("unmapped", "合成资料") }
        val unknownError = assertThrows(RoleMarkdownException::class.java) { importPersona(unknown.toString(), "文件名") }
        assertTrue(unknownError.detail.contains("unmapped"))
        val duplicate = imported.pack.packageJson().toString().replaceFirst("\"markdown\"", "\"modules\":{},\"markdown\"")
        assertThrows(IllegalArgumentException::class.java) { importPersona(duplicate, "文件名") }
        val repeated = LabVersion(UUID.randomUUID(), "重复", SafeRolePack(markdown =
            RurikoSkillRouter.requiredModules.associateWith { "相同模块正文。" }), origin = PersonaOrigin.Import).seal()
        assertTrue(repeated.preflight().any { it.contains("重复") && it.contains("SYSTEM") })
        assertThrows(RoleMarkdownException::class.java) { repeated.role() }
        val malformedUnicode = base.pack.markdown!!.toMutableMap().apply { put(RurikoV4TextModule.System, "正文" + '\uD800') }
        assertThrows(RoleMarkdownException::class.java) { base.pack.copy(markdown = malformedUnicode) }
    }

    @Test
    fun libraryRevisionsRenameAndArchiveNeverRewriteLockedExperimentsOrRelatedReviews() {
        val path = store()
        val repo = repo(path)
        val version = repo.applyImport(LabImport(versions = listOf("先前角色" to pack("原始正文")))).versions.single()
        val run = repo.startDraft(LabPlanDraft(listOf(version), listOf(scene), settings))
        val locked = run.roles.single().json().toString()
        repo.saveVersion(version.id, "独立修订", pack("修改正文"), "校验备注")
        repo.renameVersion(version.id, "当前目录名", "新备注")
        repo.archiveVersion(version.id, true, initial)
        val reopened = repo(path)
        val state = reopened.recover()
        assertEquals("当前目录名", state.versions.first().label)
        assertTrue(state.versions.first().archived)
        assertEquals(version.id, state.versions.last().parent)
        assertNotEquals(version.checkedManifest(), state.versions.last().checkedManifest())
        assertEquals(locked, state.runs.single().roles.single().json().toString())
        assertEquals(version.pack, state.runs.single().roles.single().pack)
        assertThrows(IllegalStateException::class.java) { reopened.deleteVersion(version.id, initial) }
        assertThrows(IllegalStateException::class.java) { reopened.startDraft(LabPlanDraft(listOf(version), listOf(scene), settings)) }
        reopened.deleteVersion(state.versions.last().id, initial)
        assertEquals(1, reopened.read().versions.size)
    }

    @Test
    fun oldWorkspaceRowsStayReadableAndHistoricalProofIsNeverBackfilled() {
        val path = store()
        val oldRole = LabVersion(UUID.randomUUID(), "A1-旧档", pack("档案"), archived = false)
        val oldRun = LabExperiment(UUID.randomUUID(), 20L, listOf(oldRole), listOf(scene), settings, false)
        val oldWorkspace = LabWorkspace(listOf(oldRole), listOf(scene), listOf(oldRun))
        val bytes = oldWorkspace.json().apply { remove("publications") }.toString().toByteArray()
        writeDialogueLocalFile(path, protection.seal(bytes, "project-beta-persona-lab-v1:${path.name}".toByteArray()), LabStoreLimit)

        val repo = repo(path)
        repo.installCatalog(listOf(previous))
        repo.renameVersion(oldRole.id, "归档重命名", "")
        val migrated = repo(path).read()
        assertTrue(migrated.versions.first().archived)
        assertNotNull(migrated.versions.first().manifest)
        assertFalse(migrated.runs.single().roles.single().archived)
        assertNull(migrated.runs.single().roles.single().manifest)
        assertEquals(oldRun.roles.single().json().toString(), migrated.runs.single().roles.single().json().toString())
        assertThrows(IllegalStateException::class.java) { repo.archiveVersion(oldRole.id, false, initial) }
    }

    @Test
    fun publicationNeedsConfirmedReviewAndRollbackChangesOnlyRoleSelection() {
        val path = store()
        val repo = repo(path)
        val first = repo.installCatalog(listOf(previous)).versions.single()
        val imported = repo.applyImport(LabImport(versions = listOf("实验修订" to pack("待发布")))).versions.last()
        val run = repo.startDraft(LabPlanDraft(listOf(imported), listOf(scene), settings))
        val before = repo.read()
        val reviewed = before.reviewPersona(imported.id, initial, rollback = false)
        assertEquals(1, reviewed.experiments)
        assertEquals(0, reviewed.reviewed)
        assertEquals(7, reviewed.changed.size)
        assertTrue((reviewed.estimatedCoreTokens ?: 0) > 0)
        // Reading review or dismissing it has no write side effect.
        assertEquals(before.json().toString(), repo.read().json().toString())
        val stale = reviewed.intent.copy(targetHash = previous.checkedManifest().content)
        assertThrows(IllegalStateException::class.java) { repo.confirmPublication(stale, initial, now = 50) }
        val published = repo.confirmPublication(reviewed.intent, initial, now = 51)
        assertEquals(imported.id, published.personaSelection(initial).version.id)
        assertEquals(listOf(first.id, imported.id), published.publications.map(PersonaPublication::version))
        assertEquals(run.json().toString(), published.runs.single().json().toString())
        assertEquals(before.draft?.json().toString(), published.draft?.json().toString())
        assertThrows(IllegalStateException::class.java) { repo.deleteVersion(imported.id, initial) }
        assertThrows(IllegalStateException::class.java) { repo.confirmPublication(reviewed.intent, initial) }

        val reopened = repo(path)
        val rollback = reopened.read().reviewPersona(previous.id, initial, rollback = true)
        val restored = reopened.confirmPublication(rollback.intent, initial, now = 52)
        assertEquals(previous.id, restored.personaSelection(initial).version.id)
        assertEquals(PersonaProfile.Legacy, restored.personaSelection(initial).profile)
        assertEquals(run.json().toString(), restored.runs.single().json().toString())
        assertEquals(before.draft?.json().toString(), restored.draft?.json().toString())
        assertEquals(previous.id, repo(store()).read().personaSelection(initial).version.id)
    }

    @Test
    fun exactCoreManifestSurvivesActualSerializerAndIndependentSnapshotForLabAndProduction(): Unit = runBlocking {
        val path = store()
        val repo = repo(path)
        val version = repo.applyImport(LabImport(versions = listOf("七模块角色" to pack("实际正文")))).versions.single()
        val run = repo.startDraft(LabPlanDraft(listOf(version), listOf(scene), settings))
        val original = repo(path).read().runs.single()
        val lab = PersonaLabRunner(repo, UnifiedChat(router))
        val slot = original.next!!
        val preview = lab.preview(original, slot)
        val expected = version.checkedManifest()
        assertEquals(expected, preview.diagnostics.personaManifest)
        val core = preview.request.getString("instructions")
        assertEquals(7, preview.diagnostics.inspectedSections.count { it.kind == PromptSectionKind.UserRole })
        assertThrows(PersonaConfigurationException::class.java) {
            verifyPersonaInstructions(core.replaceFirst("实际正文", "替换正文"), preview.diagnostics)
        }
        assertThrows(PersonaConfigurationException::class.java) {
            verifyPersonaInstructions(core + "多余角色区块", preview.diagnostics)
        }
        val sent = lab.sendOne(repo.requestConfirmation(run.id, slot, false, preview.revision), { null }) { config, capture ->
            SiwcResponses.dialogueEndpoint(config.model, config.effort, capture = capture) { bytes ->
                val wire = JSONObject(bytes.toString(Charsets.UTF_8))
                assertEquals(core, wire.getString("instructions"))
                assertFalse(wire.has("tools"))
                assertFalse(wire.has("authorization"))
                capture.bodyWritten()
                capture.httpStatus(200)
                capture.streamCompleted("SENTINEL", null)
                "SENTINEL"
            }
        }
        assertEquals(expected, sent.runs.single().attempts.single().snapshot?.personaIntegrity)
        val attempt = repo(path).read().runs.single().attempts.single()
        assertEquals(expected, attempt.snapshot?.personaIntegrity)
        assertEquals(false, attempt.revision?.changed)
        val persisted = attempt.json().toString()
        val release = repo.read().reviewPersona(version.id, initial, rollback = false)
        repo.confirmPublication(release.intent, initial)
        val published = repo(path).read().personaSelection(initial)
        var actual: JSONObject? = null
        val recording = SiwcResponses.dialogueEndpoint(settings.model, settings.effort) {
            actual = JSONObject(it.toString(Charsets.UTF_8))
            "SENTINEL"
        }
        val result = UnifiedChat(router, workingCopy = published::role).send(
            UnifiedConversationMode.Ordinary, scene.turns.single(), 0, false, false, null, recording,
            continuity = ChatContinuity(inputTokens = 16000, examples = false),
        )
        assertTrue(result is UnifiedChatResult.Sent)
        assertEquals(core, actual!!.getString("instructions"))
        assertEquals(persisted, repo(path).read().runs.single().attempts.single().json().toString())
    }

    @Test
    fun bundledOfficialBaselineAndPrivateDefaultStaySeparateFromExplicitPublication() {
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first(File::isDirectory)
        val assetRouter = RurikoSkillRouter { File(assets, it).readText() }.withReviewedOriginal(true)
        val builtin = { SafeRolePack(markdown = assetRouter.required().toMap()) }
        val official = LabVersion(UUID.randomUUID(), D1PersonaAssets.Full, pack("私包替身"),
            origin = PersonaOrigin.OfficialD1, exactSource = true).seal()
        val base = personaLibraryBase(emptyList(), builtin, listOf(official), d1Selected = true)
        val restored = personaLibraryBase(emptyList(), builtin, listOf(official), d1Selected = false)
        assertEquals(official.id, base.initial.version.id)
        assertEquals(PersonaProfile.Legacy, restored.initial.profile)
        val path = store()
        val repo = repo(path)
        val library = repo.installCatalog(base.seeds)
        assertEquals(official.id, library.personaSelection(base.initial).version.id)
        val renamed = repo.renameVersion(official.id, "本地官方别名", "")
        assertEquals("本地官方别名", renamed.personaSelection(base.initial).version.label)
        val priorId = restored.initial.version.id
        repo.confirmPublication(library.reviewPersona(priorId, base.initial, rollback = true).intent, base.initial)
        assertEquals(priorId, repo(path).installCatalog(base.seeds).personaSelection(base.initial).version.id)
    }
}
