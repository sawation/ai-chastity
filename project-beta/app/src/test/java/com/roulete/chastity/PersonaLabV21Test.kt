package com.roulete.chastity

import java.io.File
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonaLabV21Test {
    @get:Rule val files = TemporaryFolder()
    private val crypto = AesPromptBodyProtection { SecretKeySpec(ByteArray(32) { 6 }, "AES") }
    private val chat = UnifiedChat(testRurikoPersona(), workingCopy = { error("Not a lab source") }) { error("Not a lab source") }
    private val settings = LabSettings("gpt-synthetic-model", "medium", 16000, false, LabContextOptions())
    private fun role(label: String): LabVersion {
        val markdown = RurikoSkillRouter.requiredModules.associateWith { "# ${it.label}\n资料 $label 合成正文。" }
        return LabVersion(UUID.randomUUID(), label, SafeRolePack(markdown = markdown), exactSource = true)
    }
    private val left = role("合成甲")
    private val right = role("合成乙")
    private val scene = LabScene("S01", "合成一", listOf("场景一的相同首轮输入。", "场景一的相同后续输入。"))
    private val otherScene = LabScene("S02", "合成二", listOf("场景二的相同首轮输入。", "场景二的相同后续输入。"))
    private fun repo(): Pair<File, PersonaLabRepository> = File(files.newFolder(), "lab.bin").let { it to PersonaLabRepository(it, crypto) }

    private suspend fun dispatch(repo: PersonaLabRepository, run: LabExperiment, slot: LabSlot, sentinel: String,
        inspect: (JSONObject) -> Unit = {}): LabExperiment {
        val runner = PersonaLabRunner(repo, chat)
        val result = runner.sendOne(repo.requestConfirmation(run.id, slot, false, run.previews[slot]), { null }) { config, capture ->
            SiwcResponses.dialogueEndpoint(config.model, config.effort, capture = capture) { bytes ->
                inspect(JSONObject(bytes.toString(Charsets.UTF_8)))
                capture.bodyWritten(); capture.httpStatus(200)
                val delta = JSONObject().put("type", "response.output_text.delta").put("delta", sentinel)
                val complete = JSONObject().put("type", "response.completed").put("response", JSONObject())
                SiwcResponses.read("data: $delta\n\ndata: $complete\n\n".reader().buffered(), capture::completedUsage, capture::streamCompleted)
            }
        }
        return result.runs.single { it.id == run.id }
    }

    @Test
    fun roundwiseTargetedRegenerationPreservesOriginalAndRecordsActualRevisionAfterPreview(): Unit = runBlocking {
        val (disk, repo) = repo()
        var run = repo.startDraft(LabPlanDraft(listOf(left, right), listOf(scene, otherScene), settings,
            repeats = 2, order = LabOrder.RoundFirst))
        val l0 = LabSlot(left.id, scene.id, 0)
        val r0 = LabSlot(right.id, scene.id, 0)
        val l1 = l0.copy(turn = 1)
        assertEquals(16, run.allSlots.size)
        assertEquals(listOf(l0, r0, l1, r0.copy(turn = 1)), run.allSlots.take(4))
        val runner = PersonaLabRunner(repo, chat)
        val before = runner.preview(run, r0)
        assertEquals(0, repo.read().runs.single().attempts.size)
        run = repo.notePreview(run.id, r0, before.revision).runs.single()
        run = dispatch(repo, run, r0, "SENTINEL_RIGHT") { assertEquals(before.request.toString(), it.toString()) }
        assertFalse(run.completed.single().revision!!.changed)
        run = dispatch(repo, run, l0, "SENTINEL_LEFT_ORIGINAL") { assertEquals(1, it.getJSONArray("input").length()) }
        val original = run.completed.single { it.slot == l0 }
        val later = runner.preview(run, l1)
        assertEquals("SENTINEL_LEFT_ORIGINAL", later.request.getJSONArray("input").getJSONObject(1).getString("content"))
        run = repo.notePreview(run.id, l1, later.revision).runs.single()
        val regen = requireNotNull(run.nextRegeneration(l0))
        run = dispatch(repo, run, regen, "SENTINEL_LEFT_REGEN") { assertEquals(1, it.getJSONArray("input").length()) }
        assertEquals("SENTINEL_LEFT_ORIGINAL", run.historyFor(l1).single().reply)
        run = repo.useReplyForContinuation(run.id, regen).runs.single()
        assertEquals(original.snapshot?.requestId, run.completed.single { it.slot == l0 }.snapshot?.requestId)
        assertEquals(original.reply, run.completed.single { it.slot == l0 }.reply)
        assertEquals(2, run.completedRounds.size)
        val reopened = PersonaLabRepository(disk, crypto)
        run = reopened.recover().runs.single()
        run = dispatch(reopened, run, l1, "SENTINEL_LEFT_NEXT") { actual ->
            val items = actual.getJSONArray("input")
            assertEquals("SENTINEL_LEFT_REGEN", items.getJSONObject(1).getString("content"))
            assertFalse(actual.toString().contains("SENTINEL_RIGHT"))
        }
        val proof = run.completed.last().revision!!
        assertEquals(later.revision, proof.preview)
        assertTrue(proof.changed)
        assertNotEquals(proof.preview?.history, proof.sent.history)
        assertEquals(listOf("已发送历史"), proof.changedSections)
        assertEquals(1, runner.preview(run, l0.copy(repeat = 1)).request.getJSONArray("input").length())
        assertEquals(1, runner.preview(run, l0.copy(scene = otherScene.id)).request.getJSONArray("input").length())
        assertThrows(LabDispatchRejected::class.java) { reopened.requestConfirmation(run.id, l0, false) }
    }

    @Test
    fun freeInputAllowsOneOrSeveralArmsAndOverrideDoesNotChangeFrozenOrLiveConfiguration(): Unit = runBlocking {
        val (disk, repo) = repo()
        val draft = LabPlanDraft(listOf(left, right), emptyList(), settings, LabMode.Free, freeInput = "大家的自由首轮。")
        repo.saveDraft(draft)
        assertEquals(draft, PersonaLabRepository(disk, crypto).read().draft)
        var run = repo.startDraft(draft)
        val right0 = LabSlot(right.id, LabFreeScene, 0)
        val left0 = LabSlot(left.id, LabFreeScene, 0)
        run = dispatch(repo, run, right0, "SENTINEL_FREE_RIGHT")
        assertThrows(IllegalStateException::class.java) { repo.appendFreeRound(run.id, "太早。", setOf(right.id)) }
        run = dispatch(repo, run, left0, "SENTINEL_FREE_LEFT")
        val override = settings.copy(tokens = 22000, effort = "high", context = LabContextOptions(history = false))
        run = repo.appendFreeRound(run.id, "只继续第二个角色。", setOf(right.id), override).runs.single()
        val right1 = requireNotNull(run.next)
        assertEquals(right0.copy(turn = 1), right1)
        run = dispatch(repo, run, right1, "SENTINEL_FREE_RIGHT_NEXT") { wire ->
            assertEquals(1, wire.getJSONArray("input").length())
            assertEquals("high", wire.getJSONObject("reasoning").getString("effort"))
        }
        assertEquals(22000, run.completed.last().snapshot?.tokenLimit)
        assertEquals(16000, run.settings.tokens)
        run = repo.appendFreeRound(run.id, "再次给两个角色同一轮。", setOf(left.id, right.id)).runs.single()
        val preview = PersonaLabRunner(repo, chat).preview(run, left0.copy(turn = 2))
        assertTrue(preview.request.toString().contains("SENTINEL_FREE_LEFT"))
        assertFalse(preview.request.toString().contains("SENTINEL_FREE_RIGHT"))
        assertTrue(repo.read().versions.isEmpty()) // Temporary roles exist only in the saved draft and frozen run.
        val copy = run.editableDraft().copy(settings = settings.copy(tokens = 12000))
        val independent = repo.startDraft(copy)
        assertTrue(independent.attempts.isEmpty())
        assertEquals(3, repo.read().runs.first().completed.size)
    }

    @Test
    fun independentContextOptionsPreviewOnlyAndUntrustedInputsDoNotPass(): Unit = runBlocking {
        val (_, repo) = repo()
        val options = LabContextOptions(scene = true, history = true, legacyExamples = true, approvedExamples = true,
            expressions = true, memory = true, business = StudyPractice.OneSentence, state = DialogueRoleTone.Brief,
            memoryFacts = listOf(RoleMemoryFact.ExampleFirst), expressionHints = listOf(DialogueStyleHint.Shorter))
        val history = listOf(DialogueV2Turn("刚才在谈普通聊天。", "SENTINEL_HISTORY"))
        val probe = previewPrompt(chat, "还在听吗？", history, left, settings.copy(examples = true, context = options))
        val kinds = probe.diagnostics.inspectedSections.map { it.kind }.toSet()
        assertTrue(kinds.containsAll(setOf(PromptSectionKind.Scene, PromptSectionKind.Tone, PromptSectionKind.Example,
            PromptSectionKind.StudyTask, PromptSectionKind.Memory, PromptSectionKind.Expression)))
        assertEquals(7, probe.diagnostics.curatedModules.size)
        assertTrue(probe.diagnostics.skippedSections.any { it.name == "独立偏好例句" })
        assertEquals("offline-no-dispatch", probe.json().getString("mode"))
        val without = previewPrompt(chat, "还在听吗？", history, left, settings.copy(context = LabContextOptions(history = false)))
        assertEquals(1, without.request.getJSONArray("input").length())
        assertEquals(7, without.diagnostics.curatedModules.size)
        assertTrue(without.diagnostics.inspectedSections.none { it.kind in setOf(PromptSectionKind.Scene, PromptSectionKind.Tone,
            PromptSectionKind.Example, PromptSectionKind.StudyTask, PromptSectionKind.Memory, PromptSectionKind.Expression) })
        assertTrue(repo.read().runs.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            previewPrompt(chat, "Authorization: Bearer SYNTHETIC_SECRET", emptyList(), left, settings)
        }
        val run = repo.startDraft(LabPlanDraft(listOf(left), listOf(scene), settings))
        val blocked = dispatch(repo, run, requireNotNull(run.next), "Authorization: Bearer SYNTHETIC_SECRET")
        assertTrue(blocked.completed.isEmpty())
        assertFalse(blocked.attempts.single().reply.orEmpty().contains("SYNTHETIC_SECRET"))
    }

    @Test
    fun privateD1ThreeVersionOfflinePreviewIsAvailableWithoutAnySender() {
        val assets = System.getenv("BETA_V20_D1_ASSETS") ?: return
        val source = D1PersonaAssets { File(assets, it).readText() }
        val config = LabSettings("gpt-6.2-sol", "medium", 16000, false, LabContextOptions())
        val previews = source.versions().map { role -> previewPrompt(chat, "你好，今天想聊些什么？", emptyList(), role, config) }
        assertEquals(3, previews.map { it.revision.request }.toSet().size)
        assertTrue(previews.all { it.diagnostics.curatedModules.size == 7 && it.request.getJSONArray("input").length() == 1 })
        assertTrue(previews.all { !it.request.has("tools") && it.request.getBoolean("stream") && !it.request.getBoolean("store") })
        System.getenv("BETA_V21_PREVIEWS_OUT")?.let { target ->
            File(target).writeText(JSONObject().put("previews", JSONArray(previews.map(LabRequestPreview::json))).toString(2))
        }
        println("Three private D1 bodies validated via the zero-dispatch preview path.")
    }

    @Test
    fun uncertainRegenerationStaysTheSamePendingVariantAcrossRestartAndRequiresRetryConsent(): Unit = runBlocking {
        val (disk, repo) = repo()
        val run = repo.startDraft(LabPlanDraft(listOf(left), listOf(scene), settings))
        val original = requireNotNull(run.next)
        val began = dispatch(repo, run, original, "SENTINEL_FIRST")
        val variant = requireNotNull(began.nextRegeneration(original))
        val pending = PersonaLabRunner(repo, chat).sendOne(repo.requestConfirmation(run.id, variant, false), { null }) { config, capture ->
            SiwcResponses.dialogueEndpoint(config.model, config.effort, capture = capture) {
                capture.bodyWritten(); capture.httpStatus(200)
                SiwcResponses.read("".reader().buffered(), capture::completedUsage, capture::streamCompleted)
            }
        }.runs.single()
        assertEquals(LabStatus.Uncertain, pending.recentAttempt(variant)?.status)
        val reopened = PersonaLabRepository(disk, crypto)
        assertEquals(variant, reopened.recover().runs.single().nextRegeneration(original))
        reopened.setState(run.id, LabRunState.Ready)
        assertThrows(LabDispatchRejected::class.java) { reopened.requestConfirmation(run.id, variant, false) }
        assertEquals(variant, reopened.requestConfirmation(run.id, variant, true).slot)
        assertEquals("SENTINEL_FIRST", reopened.read().runs.single().completedRounds.single().reply)
    }
}
