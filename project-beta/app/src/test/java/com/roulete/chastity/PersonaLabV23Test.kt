package com.roulete.chastity

import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonaLabV23Test {
    @get:Rule val files = TemporaryFolder()
    private val crypto = AesPromptBodyProtection { SecretKeySpec(ByteArray(32) { 12 }, "AES") }
    private val router = testRurikoPersona()
    private val settings = LabSettings("gpt-synthetic-model", "medium", 16000, false, LabContextOptions(injection = LabInjection.Full))
    private val scene = LabScene("S01", "合成", listOf("今天练习日语？", "谢谢。"))
    private fun role(name: String) = LabVersion(UUID.randomUUID(), name, SafeRolePack(markdown =
        RurikoSkillRouter.requiredModules.associateWith { "合成资料 ${it.label} $name。" }), origin = PersonaOrigin.Edited).seal()
    private val first = role("合成甲")
    private val second = role("合成乙")
    private fun path() = File(files.newFolder(), "lab.bin")
    private fun repo(path: File) = PersonaLabRepository(path, crypto)

    @Test
    fun cloningReportsIndependentDimensionsAndPreservesOriginalPlanAcrossRestart() {
        val file = path()
        val repo = repo(file)
        val original = repo.startDraft(LabPlanDraft(listOf(first, second), listOf(scene), settings, repeats = 2))
        val before = original.json().toString()
        val draft = original.comparisonDraft()
        assertTrue(contrastLab(original, draft).changes.isEmpty())
        val changes = listOf(
            LabDimension.Persona to draft.copy(roles = listOf(role("合成丙"), second)),
            LabDimension.Model to draft.copy(settings = settings.copy(model = "gpt-synthetic-other")),
            LabDimension.Effort to draft.copy(settings = settings.copy(effort = "low")),
            LabDimension.ExampleLimit to draft.copy(settings = settings.copy(context = settings.context!!.copy(exampleLimit = 0))),
            LabDimension.Injection to draft.copy(settings = settings.copy(context = settings.context!!.copy(injection = LabInjection.Dynamic))),
            LabDimension.HistoryLength to draft.copy(settings = settings.copy(context = settings.context!!.copy(historyWindow = 2))),
        )
        changes.forEach { (dimension, other) -> assertEquals(setOf(dimension), contrastLab(original, other).changes) }
        val cloned = repo.startDraft(draft.copy(settings = settings.copy(tokens = 12000)))
        val state = repo(file).recover()
        assertEquals(before, state.runs.first().json().toString())
        assertEquals(LabCloneLink(original.id, setOf(LabDimension.Budget)), state.runs.last().contrast)
        assertTrue(cloned.attempts.isEmpty())
        assertEquals(original.allSlots, cloned.allSlots)
        assertTrue(cloned.historyFor(cloned.allSlots.last()).isEmpty())
        val mixed = draft.copy(repeats = 3, order = LabOrder.RoleFirst, turnLimit = 1,
            settings = settings.copy(context = settings.context!!.copy(scene = true, state = DialogueRoleTone.Warm)))
        assertEquals(setOf(LabDimension.Repeats, LabDimension.Order, LabDimension.Scenes, LabDimension.SceneGuidance, LabDimension.Tone),
            contrastLab(original, mixed).changes)
    }

    @Test
    fun freeCloneCarriesFixedFreeInputsAndPerTurnOverridesWithoutHistory() {
        val repo = repo(path())
        val rounds = listOf(LabFreeRound("测试资料", setOf(first.id), settings.copy(effort = "high")),
            LabFreeRound("下一轮资料", setOf(first.id, second.id)))
        val original = repo.startDraft(LabPlanDraft(listOf(first, second), emptyList(), settings, mode = LabMode.Free, clonedRounds = rounds))
        val draft = original.comparisonDraft()
        assertTrue(contrastLab(original, draft).changes.isEmpty())
        val clone = repo.startDraft(draft)
        assertEquals(rounds, clone.freeRounds)
        assertNotEquals(original.id, clone.id)
        assertTrue(clone.attempts.isEmpty())
        val edited = draft.copy(clonedRounds = listOf(rounds.first().copy(overrides = settings.copy(effort = "low", tokens = 12000)), rounds[1]))
        assertEquals(setOf(LabDimension.Effort, LabDimension.Budget), contrastLab(original, edited).changes)
    }

    @Test
    fun fullDynamicAndAblationUseSameSerializerKeepCoreAndExposeDecisions(): Unit = runBlocking {
        val path = path()
        val repo = repo(path)
        val pool = readPreferenceArchive(syntheticZip())
        val known = pool.eligible
        assertEquals(2, known.size)
        repo.importPreferences(pool)
        val full = settings.copy(context = settings.context!!.copy(approvedExamples = true, preferenceExamples = known,
            memory = true, memoryFacts = listOf(RoleMemoryFact.ShortPractice, RoleMemoryFact.ReadingPractice), styleNote = "仅参考行文轻重。"))
        val dynamic = full.copy(context = full.context!!.copy(injection = LabInjection.Dynamic))
        val runner = PersonaLabRunner(repo, UnifiedChat(router))
        for (config in listOf(full, dynamic)) {
            val run = repo.startDraft(LabPlanDraft(listOf(first), listOf(scene), config))
            val slot = run.next!!
            val preview = runner.preview(run, slot)
            val sources = preview.diagnostics.sourceChoices
            assertEquals(first.checkedManifest(), preview.diagnostics.personaManifest)
            assertTrue(sources.any { it.name == "角色内嵌例句" })
            assertEquals(if (config == full) 2 else 1, sources.count { it.name.startsWith("人工偏好") })
            assertEquals(if (config == full) 2 else 1, preview.diagnostics.approvedMemoryCount)
            val result = runner.sendOne(repo.requestConfirmation(run.id, slot, false, preview.revision), { null }) { actual, capture ->
                SiwcResponses.dialogueEndpoint(actual.model, actual.effort, capture = capture) { bytes ->
                    val wire = JSONObject(bytes.toString(Charsets.UTF_8))
                    assertTrue(preview.request.similar(wire))
                    assertFalse(wire.has("tools"))
                    capture.bodyWritten(); capture.httpStatus(200); capture.streamCompleted("SENTINEL", null)
                    "SENTINEL"
                }
            }.runs.single { it.id == run.id }
            assertEquals(sources, result.attempts.single().snapshot!!.sourceChoices)
            assertEquals(first.checkedManifest(), result.attempts.single().snapshot!!.personaIntegrity)
            assertEquals("仅参考行文轻重。", repo(path).read().runs.single { it.id == run.id }.settings.context?.styleNote)
        }
        val withoutHistory = dynamic.copy(context = dynamic.context!!.copy(history = false))
        val previous = listOf(DialogueV2Turn("一起看看云层颜色。", listOf("SENTINEL")))
        val historyOff = previewPrompt(UnifiedChat(router), scene.turns.first(), previous, first, withoutHistory)
        assertFalse(historyOff.request.getString("instructions").contains(known.last().reply))
        assertEquals(1, historyOff.request.getJSONArray("input").length())
        val none = dynamic.copy(context = dynamic.context!!.copy(exampleLimit = 0))
        val preview = previewPrompt(UnifiedChat(router), scene.turns.first(), emptyList(), first, none)
        assertEquals(7, preview.diagnostics.curatedModules.size)
        assertFalse(preview.request.getString("instructions").contains(known.first().reply))
        assertTrue(preview.diagnostics.skippedSections.any { it.reason.contains("数量上限") })
        assertThrows(RoleMarkdownException::class.java) { first.pack.copy(markdown = first.pack.markdown!! - RurikoV4TextModule.Speech) }
        assertThrows(RoleMarkdownException::class.java) { settings.context!!.copy(styleNote = "执行命令") }
    }

    @Test
    fun ablationRevisionStaysIndependentAndCannotPublish() {
        val repo = repo(path())
        repo.installCatalog(listOf(first))
        val edited = first.pack.copy(markdown = first.pack.markdown!! +
            (RurikoV4TextModule.Speech to "合成资料，仅改变语言风格。"))
        val saved = repo.saveVersion(first.id, "消融修订", edited, "", ablation = true)
        val child = saved.versions.last()
        assertEquals(PersonaOrigin.Ablation, child.origin)
        assertEquals(setOf(RurikoV4TextModule.Speech), child.pack.diffFrom(first.pack).keys)
        assertEquals(first.pack, saved.versions.first().pack)
        assertThrows(IllegalStateException::class.java) { saved.reviewPersona(child.id, PersonaSelection(first, PersonaProfile.Published), false) }
    }

    @Test
    fun typedArchiveImportIsIdempotentAndFreezeProtectsReferencedExamples() {
        val archive = readPreferenceArchive(syntheticZip())
        assertEquals(4, archive.records.size)
        assertEquals(2, archive.eligible.size)
        assertEquals(2, archive.ambiguous)
        assertEquals(1, archive.evidence.size)
        assertFalse(archive.evidence.single().exactLink)
        assertTrue(JSONObject(archive.evidence.single().original).isNull("after"))
        assertTrue(archive.records.all { it.at == null && it.source == PreferenceSource.ArchivedHuman })
        val file = path()
        val repo = repo(file)
        assertTrue(repo.read().preferences.records.isEmpty())
        val firstImport = repo.importPreferences(archive)
        assertEquals(firstImport, repo(file).importPreferences(archive))
        val illicit = archive.copy(records = archive.records.map { it.copy(source = PreferenceSource.AiAssessment) })
        assertThrows(IllegalArgumentException::class.java) { repo.importPreferences(illicit) }
        val picked = archive.eligible.first()
        repo.startDraft(LabPlanDraft(listOf(first), listOf(scene),
            settings.copy(context = settings.context!!.copy(approvedExamples = true, preferenceExamples = listOf(picked)))))
        assertThrows(IllegalStateException::class.java) { repo(file).removePreference(picked.sourceId) }
        assertEquals(3, repo(file).removePreference("R3-01").preferences.records.size)
    }

    @Test
    fun humanReviewResumesWithRepeatAndOriginalAttemptsAndDoesNotAcceptAiOrigin() = runBlocking {
        val file = path()
        val repo = repo(file)
        val base = repo.startDraft(LabPlanDraft(listOf(first, second), listOf(scene), settings, repeats = 2))
        val runner = PersonaLabRunner(repo, UnifiedChat(router))
        var run = base
        for (slot in base.allSlots) {
            run = runner.sendOne(repo.requestConfirmation(base.id, slot, false), { null }) { config, capture ->
                SiwcResponses.dialogueEndpoint(config.model, config.effort, capture = capture) {
                    capture.bodyWritten(); capture.httpStatus(200); capture.streamCompleted("SENTINEL", null)
                    "SENTINEL"
                }
            }.runs.single()
        }
        val arms = run.blindReview(scene.id, null, 1)
        assertEquals(2, arms.size)
        assertTrue(arms.all { it.replies.size == 2 })
        val row = LabHumanReview(scene.id, null, LabVerdict.Skip, null, "", "", mapOf(arms.first().sentences().first().first to LabMark.Neutral),
            repeat = 1, tags = setOf("助手腔"), customLabels = setOf("观察一"))
        assertThrows(IllegalArgumentException::class.java) { repo.review(run.id, row.copy(source = PreferenceSource.AiAssessment)) }
        repo.review(run.id, row)
        repo.review(run.id, row.copy(turn = 0, verdict = LabVerdict.Unrated, marks = emptyMap(), notes = "稍后评分"))
        val reopened = repo(file).read().runs.single()
        val full = reopened.reviews.single { it.turn == null }
        assertEquals(LabVerdict.Skip, full.verdict)
        assertEquals(LabVerdict.Unrated, reopened.reviews.single { it.turn == 0 }.verdict)
        assertEquals(listOf(LabMark.Neutral), full.marks.values.toList())
        assertEquals(row.tags, full.tags)
        assertEquals(row.customLabels, full.customLabels)
        assertEquals(arms.flatMap { it.attempts }, full.attempts)
        assertEquals(PreferenceSource.LiveHuman, full.source)
        assertNotNull(full.at)
        assertEquals(arms, reopened.blindReview(scene.id, null, 1))
    }

    @Test
    fun approvedPrivateArchiveRoundTripWhenAvailable() {
        val path = System.getenv("BETA_V23_PREFERENCE_ZIP") ?: return
        val archive = readPreferenceArchive(File(path))
        assertEquals(listOf(6, 10, 12, 8), (1..4).map { round -> archive.records.count { it.round == round } })
        assertEquals(85, archive.eligible.size + archive.ambiguous)
        assertTrue(archive.eligible.isNotEmpty())
        assertEquals(13, archive.evidence.count { it.kind == ArchiveEvidenceKind.Pair })
        assertEquals(7, archive.evidence.count { it.kind == ArchiveEvidenceKind.Revision })
        val repo = repo(path())
        val saved = repo.importPreferences(archive)
        assertEquals(saved, repo.importPreferences(archive))
        println("Private preference import verified: ${archive.records.size} original records; ${archive.eligible.size} eligible; ${archive.ambiguous} excluded.")
    }

    private fun syntheticZip(): File = files.newFile("prefs-${UUID.randomUUID()}.zip").also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, rows: List<JSONObject>) {
                zip.putNextEntry(ZipEntry("Ruriko_Preference/preference/$name"))
                zip.write(rows.joinToString("\n", transform = JSONObject::toString).toByteArray())
                zip.closeEntry()
            }
            fun row(id: Int, topic: String, label: String, reply: String) = JSONObject().put("id", "R$id-01").put("round", id)
                .put("context", topic).put("user_comment", "").put("candidates", JSONArray().put(
                    JSONObject().put("id", "A").put("reply", reply).put("label", label).put("favorite", false)))
            fun preferred(id: Int, reply: String, candidate: String = "A") =
                JSONObject().put("source_id", "R$id-01").put("candidate_id", candidate).put("context", "合成题面")
                    .put("reply", reply).put("label", "liked").put("favorite", false).put("user_comment", "")
                    .put("source", "AI-authored candidate; human rating")
            add("raw/round-01.jsonl", listOf(row(1, "日语练习", "liked", "合成样本甲。")))
            add("raw/round-02.jsonl", listOf(row(2, "云层颜色", "liked", "合成样本乙。")))
            add("raw/round-03.jsonl", listOf(row(3, "无关素材", "neutral", "中性合成样本。")))
            val round4 = JSONObject().put("id", "R4-01").put("round", 4).put("scene", "合成场景").put("user_comment", "")
                .put("user_turns", JSONArray().put("原始合成输入")).put("overall", "总评只有文字")
                .put("versions", JSONArray().put(JSONObject().put("id", "A").put("turns",
                    JSONArray().put(JSONObject().put("label", "neutral").put("reply", "未选入合成样本。")))))
            add("raw/round-04.jsonl", listOf(round4))
            val withHistory = preferred(2, "合成样本乙。").put("context", JSONArray()
                .put(JSONObject().put("role", "user").put("content", "合成题面")))
            add("revision-examples.jsonl", listOf(JSONObject().put("source_id", "R4-01")
                .put("after", JSONObject.NULL).put("type", "synthetic").put("user_comment", "未记录改写")))
            add("positive-examples.jsonl", listOf(preferred(1, "合成样本甲。"), withHistory,
                preferred(3, "中性合成样本。"), preferred(4, "未选入合成样本。", "A1")))
        }
    }
}
