package com.roulete.chastity

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonaLabV24Test {
    @get:Rule val files = TemporaryFolder()
    private val crypto = AesPromptBodyProtection { SecretKeySpec(ByteArray(32) { 20 }, "AES") }
    private val router = testRurikoPersona()
    private val settings = LabSettings("gpt-synthetic-model", "medium", 16000, false,
        LabContextOptions(injection = LabInjection.Full, traceState = true))
    private val role = LabVersion(UUID.randomUUID(), "试验角色甲", SafeRolePack(markdown = RurikoSkillRouter.requiredModules.associateWith {
        "合成资料 ${it.file}，独立模块。"
    }), origin = PersonaOrigin.Edited).seal()
    private val scene = LabScene("S01", "合成回归", listOf("普通合成练习起始。", "那后来呢？"))
    private val holdout = LabScene("S91", "合成留出", listOf("为抽屉整理纸张的普通测试。"))
    private fun path() = File(files.newFolder(), "lab.bin")
    private fun repo(path: File) = PersonaLabRepository(path, crypto)
    private fun draft(settings: LabSettings = this.settings) = LabPlanDraft(listOf(role), listOf(scene), settings)

    @Test
    fun collectionsVersionIndependentlyAndHoldoutCannotLeakIntoRerunsOrFreeExperiments() {
        val file = path()
        val repo = repo(file)
        assertTrue(repo.read().collections.isEmpty())
        val dev = repo.saveCollection(null, "开发", LabCollectionKind.Development, listOf(scene)).collections.last()
        val regression = repo.saveCollection(null, "回归", LabCollectionKind.Regression, listOf(scene)).collections.last()
        assertThrows(IllegalStateException::class.java) {
            repo.saveCollection(null, "错误留出", LabCollectionKind.Holdout, listOf(scene.copy(id = "ALT")))
        }
        val held = repo.saveCollection(null, "留出", LabCollectionKind.Holdout, listOf(holdout)).collections.last()
        assertThrows(IllegalStateException::class.java) {
            repo.saveCollection(dev.id, "换分区", LabCollectionKind.Regression, listOf(scene))
        }
        assertThrows(IllegalStateException::class.java) {
            repo.startDraft(draft().copy(scenes = listOf(holdout)))
        }
        assertThrows(IllegalStateException::class.java) {
            repo.startDraft(draft().copy(mode = LabMode.Free, freeInput = holdout.turns.single()))
        }
        val original = repo.startDraft(draft().copy(collectionId = regression.id))
        val newer = repo.saveCollection(regression.id, "回归修订", LabCollectionKind.Regression,
            listOf(scene.copy(label = "另一标签"))).collections.last()
        assertNotEquals(regression.id, newer.id)
        assertNotEquals(regression.revisionHash, newer.revisionHash)
        val reopened = repo(file).recover()
        assertEquals(regression.lockReference(), reopened.runs.single().collection)
        assertEquals(original.scenes, reopened.runs.single().scenes)
        val repeat = repo(file).startDraft(original.comparisonDraft())
        assertTrue(repeat.hasSharedRegression(original))
        assertEquals(LabOutcomeCount(2, 0, emptyMap()), repeat.regressionOutcomes(original).single().prior)
        assertTrue(repeat.attempts.isEmpty())
        val independent = repo(file).startDraft(draft().copy(scenes = listOf(holdout), collectionId = held.id))
        assertEquals(held.lockReference(), independent.collection)
        assertThrows(IllegalStateException::class.java) {
            repo(file).startDraft(draft().copy(scenes = listOf(holdout), collectionId = held.id))
        }
        assertFalse(independent.hasSharedRegression(original))
    }

    @Test
    fun formalContinuityAndTraceUseOnlySameAccountNativeMessages() : Unit = runBlocking {
        val owner = "1".repeat(64)
        val unrelated = "f".repeat(64)
        val chat = UnifiedChat(router)
        val prior = DialogueContextBuilder.turns(listOf(
            ChatLine("user", "同会话用户句", at = 10, contextOwner = owner),
            ChatLine("assistant", "SENTINEL", at = 10, contextOwner = owner),
            ChatLine("user", "另一账号的句子", at = 20, contextOwner = unrelated),
            ChatLine("assistant", "SENTINEL", at = 20, contextOwner = unrelated),
            ChatLine("user", "错误配对的句子", at = 30, contextOwner = unrelated),
            ChatLine("assistant", "SENTINEL", at = 30, contextOwner = owner),
        ))
        assertEquals(2, prior.size)
        suspend fun send(config: ChatContinuity): Pair<JSONObject, ReplyPromptSnapshot> {
            lateinit var actual: JSONObject
            val capture = PromptRequestCapture()
            val endpoint = SiwcResponses.dialogueEndpoint(settings.model, settings.effort, capture = capture) {
                actual = JSONObject(it.toString(Charsets.UTF_8))
                capture.bodyWritten()
                capture.httpStatus(200)
                "SENTINEL"
            }
            assertTrue(chat.send(UnifiedConversationMode.Ordinary, "那后来呢？", 0, false, false, null, endpoint,
                approvedRecentTurns = prior, continuity = config, accountScope = owner) is UnifiedChatResult.Sent)
            return actual to capture.snapshot!!
        }
        val (off, noTrace) = send(ChatContinuity(examples = false))
        val (on, trace) = send(ChatContinuity(examples = false, traceState = true))
        assertEquals(off.getJSONArray("input").toString(), on.getJSONArray("input").toString())
        assertEquals(3, on.getJSONArray("input").length())
        assertTrue(on.getJSONArray("input").toString().contains("同会话用户句"))
        assertFalse(on.toString().contains("另一账号"))
        assertTrue(noTrace.sourceChoices.isEmpty())
        assertTrue(trace.sourceChoices.any { it.name == "本机会话状态" })
        val (disabled, skipped) = send(ChatContinuity(enabled = false, examples = false, traceState = true))
        assertEquals(1, disabled.getJSONArray("input").length())
        assertTrue(skipped.skipped.any { it.name == "本机会话状态" })
        assertFalse(disabled.getString("instructions").contains(DialogueTraceState.FollowUp.prompt))
    }

    @Test
    fun labPreviewStopsAtLocalBuilderAndRepeatsNeverShareTrace() : Unit = runBlocking {
        val repo = repo(path())
        val runner = PersonaLabRunner(repo, UnifiedChat(router))
        val run = repo.startDraft(draft().copy(repeats = 2))
        val start = run.next!!
        assertTrue(runner.preview(run, start).diagnostics.skippedSections.any { it.name == "本机会话状态" })
        assertTrue(repo.read().runs.single().attempts.isEmpty())
        val after = deliver(repo, runner, run, start)
        val next = after.allSlots.first { it.repeat == 0 && it.turn == 1 }
        val isolated = next.copy(repeat = 1)
        assertTrue(runner.preview(after, next).diagnostics.sourceChoices.any { it.name == "本机会话状态" })
        assertTrue(runner.preview(after, isolated).diagnostics.skippedSections.any { it.name == "本机会话状态" })
        assertEquals(1, after.attempts.size)
    }

    @Test
    fun attemptsAndSnapshotsExportUncertainFailedCancelledRetryAndSelectedRegeneration() : Unit = runBlocking {
        val file = path()
        val repo = repo(file)
        val runner = PersonaLabRunner(repo, UnifiedChat(router))
        var run = repo.startDraft(draft())
        val start = run.next!!
        val retryStates = listOf(LabStatus.Uncertain, LabStatus.Failed, LabStatus.Cancelled)
        retryStates.forEachIndexed { index, status ->
            val ticket = repo.requestConfirmation(run.id, start, retry = index > 0)
            val packet = runCatching {
                runner.sendOne(ticket, { null }) { config, capture ->
                    if (index == 2) DialogueTextEndpoint { throw CancellationException("synthetic pre-wire cancel") }
                    else SiwcResponses.dialogueEndpoint(config.model, config.effort, capture = capture) {
                        capture.bodyWritten()
                        capture.httpStatus(if (index == 0) 200 else 429)
                        error("synthetic transport status")
                    }
                }
            }
            if (index == 2) assertTrue(packet.exceptionOrNull() is CancellationException)
            run = repo(file).read().runs.single()
            assertEquals(status, run.attempts.last().status)
            assertEquals(index == 2, run.attempts.last().clientCancelled)
            assertEquals(LabRunState.Paused, run.state)
            run = repo.setState(run.id, LabRunState.Ready).runs.single()
        }
        run = deliver(repo, runner, run, start, retry = true)
        val regeneration = run.nextRegeneration(start)!!
        run = deliver(repo, runner, run, regeneration)
        val chosen = run.attempts.last().id
        run = repo.useReplyForContinuation(run.id, regeneration).runs.single()
        val second = run.next!!
        run = deliver(repo, runner, run, second)
        assertEquals(listOf(chosen), run.attempts.last().historyAttempts)
        val reopened = repo(file).read().runs.single()
        assertEquals(run.json().toString(), reopened.json().toString())
        assertEquals(run.attempts[3].id, run.attempts[4].regenerates)
        val output = zip(LabExportPacket(reopened, LabExportSpec(mode = LabExportMode.Snapshots)))
        assertFalse("conversations.json" in output)
        val attempts = JSONArray(output.getValue("attempts.json"))
        assertEquals(6, attempts.length())
        retryStates.forEachIndexed { index, status -> assertEquals(status.name, attempts.getJSONObject(index).getString("status")) }
        assertEquals(attempts.getJSONObject(0).getString("attemptId"), attempts.getJSONObject(1).getString("retryOf"))
        assertEquals(chosen.toString(), attempts.getJSONObject(5).getJSONArray("history").getString(0))
        val snapshots = JSONArray(output.getValue("snapshots.json"))
        assertEquals(429, snapshots.getJSONObject(1).getInt("httpStatus"))
        assertEquals("unavailable", snapshots.getJSONObject(2).getString("omission"))
        assertEquals(run.attempts[5].snapshot!!.requestId.toString(), snapshots.getJSONObject(5).getString("requestId"))
        assertTrue(snapshots.getJSONObject(5).getJSONObject("bodyFlags").getBoolean("stream"))
        assertFalse(snapshots.getJSONObject(5).getJSONObject("bodyFlags").getBoolean("store"))
    }

    @Test
    fun filteredExportKeepsStableReferencesAndOmissionsAlongEveryPath() {
        val runId = UUID.randomUUID()
        val message = "消息甲乙样本"
        val character = "人物甲乙样本"
        val memory = "记忆甲乙样本"
        val credential = "Authorization: Bearer syntheticsecretforfilter"
        val texts = listOf(character, memory, credential)
        val snapshot = ReplyPromptSnapshot(UUID.randomUUID(), 30, 4, settings.model, settings.effort, null, null, 200,
            PromptWireOutcome.Completed, PromptUsage(70, 6, 76), listOf(
                PromptWireMessage(PromptWireRole.Instructions, listOf(
                    PromptWirePart(PromptSectionKind.UserRole.name, message, character.length, 4, message),
                    PromptWirePart(PromptSectionKind.Memory.name, message, memory.length, 4, message),
                    PromptWirePart(PromptSectionKind.System.name, message, credential.length, 4, credential)
                )),
                PromptWireMessage(PromptWireRole.User, listOf(
                    PromptWirePart(PromptSectionKind.CurrentInput.name, character, message.length, 4, message)
                )),
            ), listOf(PromptSelection(message, credential)))
        val wire = JSONObject().put("headers", JSONObject().put("Authorization", credential))
            .put("instructions", texts.joinToString(""))
            .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray().put(SiwcResponses.text(message)))))
        val run = LabExperiment(runId, 20, listOf(role), listOf(scene.copy(turns = listOf(message))), settings, false,
            attempts = listOf(LabAttempt(UUID.randomUUID(), LabSlot(role.id, scene.id, 0), 25, LabStatus.Completed, wire, snapshot, message)),
            reviews = listOf(LabHumanReview(scene.id, 0, LabVerdict.Mixed, null, message, message, emptyMap())))
        val onlyPersona = LabExportSpec(disclosure = mapOf(LabContent.Persona to LabDisclosure.Include, LabContent.Message to LabDisclosure.Redact))
        val filtered = zip(LabExportPacket(run, onlyPersona))
        val everything = filtered.values.joinToString()
        assertTrue(everything.contains(character))
        assertTrue(everything.contains("private-hidden"))
        listOf(message, memory, "syntheticsecretforfilter", scene.id).forEach { assertFalse(everything.contains(it)) }
        val all = zip(LabExportPacket(run, LabExportSpec(disclosure = LabContent.entries.associateWith { LabDisclosure.Include })))
        assertTrue(all.getValue("snapshots.json").contains(message))
        assertTrue(all.getValue("snapshots.json").contains(memory))
        assertFalse(all.values.any { it.contains("syntheticsecretforfilter") || it.contains("Authorization") })
        val focused = zip(LabExportPacket(run, LabExportSpec(mode = LabExportMode.Feedback, role = role.id,
            disclosure = LabContent.entries.associateWith { LabDisclosure.Include })))
        assertFalse("snapshots.json" in focused)
        assertTrue(focused.getValue("human-review.json").contains("filtered-comparison"))
        assertFalse(focused.values.any { it.contains(message) })
        val sceneOnly = zip(LabExportPacket(run, LabExportSpec(mode = LabExportMode.Scenario, scene = scene.id)))
        assertTrue(sceneOnly.getValue("scenes.json").contains("scene-1"))
        assertEquals(LabExportPacket(run, onlyPersona).preview().getInt("attempts"), 1)
        assertEquals(filtered, zip(LabExportPacket(run, onlyPersona)))
        val diff = zip(LabExportPacket(run, LabExportSpec(mode = LabExportMode.Diff), run.copy(settings = settings.copy(tokens = 12000))))
        assertTrue(diff.getValue("role-differences.json").contains("Budget"))
        assertFalse("attempts.json" in diff)
        val imageWire = JSONObject(wire.toString()).apply {
            getJSONArray("input").getJSONObject(0).getJSONArray("content").put(JSONObject()
                .put("type", "input_image").put("image_url", "data:image/png;base64,U1lOVEhFVElD"))
        }
        val imageSnapshot = snapshot.copy(messages = snapshot.messages.map {
            if (it.role == PromptWireRole.User) it.copy(parts = it.parts + PromptWirePart("image", "attachment", 0, 0, null))
            else it
        })
        val attachmentRun = run.copy(attempts = run.attempts.map { it.copy(request = imageWire, snapshot = imageSnapshot) })
        val attachmentExport = zip(LabExportPacket(attachmentRun, LabExportSpec(disclosure = LabContent.entries.associateWith { LabDisclosure.Include })))
        assertTrue(attachmentExport.getValue("snapshots.json").contains("attachment-omitted"))
        assertTrue(attachmentExport.getValue("snapshots.json").contains("unverified-boundaries"))
        assertFalse(attachmentExport.values.any { it.contains("U1lOVEhFVElD") || it.contains("data:image") })
    }

    @Test
    fun olderWorkspaceReopensWithEmptyCollectionIndexAndLegacyAttemptGaps() {
        val file = path()
        val repo = repo(file)
        val run = repo.startDraft(draft(settings.copy(context = null)))
        val row = run.json().apply { remove("collection") }
        val state = LabWorkspace.from(repo.read().json().apply {
            remove("collections")
            put("runs", JSONArray().put(row))
        })
        assertTrue(state.collections.isEmpty())
        assertNull(state.runs.single().collection)
        assertFalse(state.runs.single().settings.context?.traceState ?: false)
        assertTrue(state.runs.single().ready(run.next!!))
    }

    private suspend fun deliver(repo: PersonaLabRepository, runner: PersonaLabRunner, run: LabExperiment,
        slot: LabSlot, retry: Boolean = false): LabExperiment {
        val preview = runner.preview(run, slot)
        return runner.sendOne(repo.requestConfirmation(run.id, slot, retry, preview.revision), { null }) { config, capture ->
            SiwcResponses.dialogueEndpoint(config.model, config.effort, capture = capture) { bytes ->
                assertTrue(preview.request.similar(JSONObject(bytes.toString(Charsets.UTF_8))))
                capture.bodyWritten()
                capture.httpStatus(200)
                capture.streamCompleted("SENTINEL", PromptUsage(23, 3, 26))
                "SENTINEL"
            }
        }.runs.single { it.id == run.id }
    }

    private fun zip(report: LabExportPacket): Map<String, String> {
        val bytes = ByteArrayOutputStream()
        report.writeZip(bytes)
        val entries = linkedMapOf<String, String>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                entries[entry.name] = stream.readBytes().toString(Charsets.UTF_8)
            }
        }
        return entries
    }
}
