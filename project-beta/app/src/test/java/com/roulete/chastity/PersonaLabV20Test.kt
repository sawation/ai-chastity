package com.roulete.chastity

import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonaLabV20Test {
    @get:Rule val files = TemporaryFolder()
    private val key = AesPromptBodyProtection { SecretKeySpec(ByteArray(32) { 4 }, "AES") }
    private val settings = LabSettings("gpt-synthetic-model", "medium", 16000, true)
    private val cleanBody = RurikoSkillRouter.requiredModules.associateWith { "# ${it.label}\n安全普通的合成文字。\n" }
    private val persona = testRurikoPersona()
    private val chat = UnifiedChat(persona)
    private val fixed = LabScene("R01", "合成", listOf("第一轮普通输入。", "第二轮普通输入。"))
    private fun repo() = File(files.newFolder(), "persona.bin").let { it to PersonaLabRepository(it, key) }
    private fun start(repo: PersonaLabRepository, pack: SafeRolePack = SafeRolePack(markdown = cleanBody)): LabExperiment {
        val data = repo.applyImport(LabImport(listOf("合成版本" to pack), listOf(fixed)))
        return repo.start(setOf(data.versions.last().id), setOf(fixed.id), settings)
    }

    @Test
    fun confirmationAndPreflightNeverCreateARequestAndOnlyOneTicketMayBeUsed(): Unit = runBlocking {
        val (file, repo) = repo()
        val run = start(repo)
        val slot = requireNotNull(run.next)
        val first = repo.requestConfirmation(run.id, slot, false)
        val waiting = PersonaLabRepository(file, key).recover().runs.single()
        assertEquals(LabDispatchStep.AwaitingConfirmation, waiting.dispatch?.step)
        assertTrue(waiting.attempts.isEmpty())
        repo.noteDispatch(run.id, LabDispatchStep.ConfirmationCancelled, first)
        assertThrows(LabDispatchRejected::class.java) { repo.claim(first) }
        val stale = repo.requestConfirmation(run.id, slot, false)
        val next = repo.requestConfirmation(run.id, slot, false)
        assertThrows(LabDispatchRejected::class.java) { repo.claim(stale) }
        val runner = PersonaLabRunner(repo, chat)
        try {
            runner.sendOne(next, { LabDispatchStep.ForegroundRequired }) { _, _ -> error("must not open endpoint") }
            fail("must reject")
        } catch (expected: LabDispatchRejected) { assertEquals(LabDispatchStep.ForegroundRequired, expected.step) }
        val ready = repo.read().runs.single()
        assertTrue(ready.attempts.isEmpty())
        assertEquals(LabDispatchStep.ForegroundRequired, ready.dispatch?.step)
        assertThrows(LabDispatchRejected::class.java) { repo.claim(next) }
        assertEquals(LabDispatchStep.SubscriptionConsent, labDispatchGate(true, "chatgpt", true, true, false, true, false))
        assertEquals(LabDispatchStep.ModelUnavailable, labDispatchGate(true, "chatgpt", true, true, true, false, false))
    }

    @Test
    fun sseCompletedIsDurableBeforeTransportUnwindsAndCancellationCannotRepeatIt(): Unit = runBlocking {
        val (file, repo) = repo()
        val run = start(repo)
        val slot = requireNotNull(run.next)
        val stages = mutableListOf<LabDispatchStep>()
        var sends = 0
        try {
            PersonaLabRunner(repo, chat).sendOne(repo.requestConfirmation(run.id, slot, false), { null }, stages::add) { selected, capture ->
                SiwcResponses.dialogueEndpoint(selected.model, selected.effort, capture = capture) {
                    sends++
                    capture.bodyWritten()
                    capture.httpStatus(200)
                    val sse = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"SENTINEL_TERMINAL\"}\n\n" +
                        "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":10,\"output_tokens\":5,\"total_tokens\":15,\"output_tokens_details\":{\"reasoning_tokens\":2}}}}\n\n"
                    SiwcResponses.read(sse.reader().buffered(), capture::completedUsage, capture::streamCompleted)
                    val committed = PersonaLabRepository(file, key).read().runs.single().completed.single()
                    assertEquals("SENTINEL_TERMINAL", committed.reply)
                    assertEquals(PromptUsage(10, 5, 15, 2), committed.snapshot?.usage)
                    throw CancellationException("after completed event")
                }
            }
            fail("cancellation should propagate")
        } catch (_: CancellationException) { }
        val resumed = PersonaLabRepository(file, key)
        val saved = resumed.recover().runs.single()
        assertEquals(1, saved.completed.size)
        assertEquals(1, saved.attempts.size)
        assertEquals(1, saved.next?.turn)
        assertEquals(LabDispatchStep.Completed, saved.dispatch?.step)
        assertEquals(listOf(LabDispatchStep.Preparing, LabDispatchStep.Connecting, LabDispatchStep.AwaitingSse), stages)
        assertEquals(1, sends)
        assertThrows(LabDispatchRejected::class.java) { resumed.requestConfirmation(run.id, slot, true) }
        assertFalse(saved.completed.single().snapshot!!.encodePromptSnapshot().has("limit"))
    }

    @Test
    fun processLossBetweenTerminalReceiptAndPrimaryCommitRecoversOneCompleteRow(): Unit = runBlocking {
        val file = File(files.newFolder(), "recovery.bin")
        val crash = object : PromptBodyProtection by key {
            override fun seal(plaintext: ByteArray, binding: ByteArray): ByteArray {
                if (!binding.toString(Charsets.UTF_8).endsWith(":SSE-terminal") &&
                    plaintext.toString(Charsets.UTF_8).contains("\"status\":\"Completed\"")) throw AssertionError("synthetic crash")
                return key.seal(plaintext, binding)
            }
        }
        val repo = PersonaLabRepository(file, crash)
        val run = start(repo)
        val first = requireNotNull(run.next)
        try {
            PersonaLabRunner(repo, chat).sendOne(repo.requestConfirmation(run.id, first, false), { null }) { selected, capture ->
                SiwcResponses.dialogueEndpoint(selected.model, selected.effort, capture = capture) {
                    capture.bodyWritten(); capture.httpStatus(200)
                    capture.streamCompleted("SENTINEL_RECOVER", PromptUsage(1, 1, 2))
                    error("the simulated process should have stopped")
                }
            }
            fail("must simulate loss")
        } catch (expected: AssertionError) { assertEquals("synthetic crash", expected.message) }
        val reopened = PersonaLabRepository(file, key)
        assertEquals(LabStatus.InFlight, reopened.read().runs.single().attempts.single().status)
        repeat(2) {
            val recovered = reopened.recover().runs.single()
            assertEquals("SENTINEL_RECOVER", recovered.completed.single().reply)
            assertEquals(1, recovered.attempts.size)
            assertEquals(1, recovered.next?.turn)
        }
    }

    @Test
    fun draftBudgetDoesNotReplaceFrozenBudgetAndArchivesOnlyRemoveSelection() {
        val (_, repo) = repo()
        val initial = repo.applyImport(LabImport(listOf("A1-旧版" to SafeRolePack(markdown = cleanBody), "新角色" to SafeRolePack(markdown = cleanBody)), listOf(fixed)))
        assertTrue(initial.versions.first().archived)
        assertThrows(IllegalArgumentException::class.java) { repo.start(setOf(initial.versions.first().id), setOf(fixed.id), settings) }
        val role = setOf(initial.versions.last().id)
        val old = repo.start(role, setOf(fixed.id), settings.copy(tokens = 6000))
        val new = repo.start(role, setOf(fixed.id), settings.copy(tokens = 22000))
        assertEquals(6000, repo.read().runs.single { it.id == old.id }.settings.tokens)
        assertEquals(22000, new.settings.tokens)
        assertThrows(IllegalArgumentException::class.java) { settings.copy(tokens = 32001) }
        val large = cleanBody + (RurikoV4TextModule.Natural to "字".repeat(8000))
        val version = LabVersion(UUID.randomUUID(), "合成大模块", SafeRolePack(markdown = large))
        val err = assertThrows(LabBudgetExceeded::class.java) { chat.experimentPrompt("普通输入", emptyList(), version.role(), settings.copy(tokens = 6000)) }
        assertTrue(err.requiredTokens > err.limit)
        assertEquals(7, chat.experimentPrompt("普通输入", emptyList(), version.role(), settings).diagnostics.curatedModules.size)
    }

    @Test
    fun legacyPrivateExportKeepsCompletedUsageWithoutInventingMissingReply() {
        val file = System.getenv("BETA_V20_LEGACY_ZIP") ?: return
        ZipFile(file).use { zip ->
            val json = org.json.JSONArray(zip.getInputStream(zip.getEntry("attempts.json")).bufferedReader().use { it.readText() })
            val old = LabAttempt.from(json.getJSONObject(0))
            assertEquals(LabStatus.Uncertain, old.status)
            assertNull(old.reply)
            assertEquals(200, old.snapshot?.httpStatus)
            assertEquals(PromptWireOutcome.Completed, old.snapshot?.outcome)
            val original = json.getJSONObject(0).getJSONObject("snapshot")
            assertEquals(original.getJSONObject("usage").promptUsage(), old.snapshot?.usage)
            assertEquals(original.getInt("tokenLimit"), old.snapshot?.tokenLimit)
            assertNull(old.snapshot?.limit)
            assertFalse(old.json().getJSONObject("snapshot").has("limit"))
        }
        println("Private legacy export verified: metadata only.")
    }

    @Test
    fun d1PrivateOverlayAllSevenBodiesMatchTheActualWireAndOldWorkspaceSurvives() : Unit = runBlocking {
        val directory = System.getenv("BETA_V20_D1_ASSETS") ?: return@runBlocking
        val source = D1PersonaAssets { File(directory, it).readText() }
        val versions = source.versions()
        assertEquals(D1PersonaAssets.names, versions.map(LabVersion::label))
        val roleFile = File(files.newFolder(), "previous.json")
        val old = SafeRoleWorkspace(roleFile)
        old.save(SafeRolePack(markdown = cleanBody), null)
        val before = roleFile.readBytes()
        for (version in versions) {
            val p = chat.experimentPrompt("纯合成探针", emptyList(), version.role(), settings)
            val body = SiwcResponses.dialogueBody(settings.model, settings.effort, p)
            val instructions = labWire(body, settings).getString("instructions")
            var offset = 0
            val compared = p.diagnostics.inspectedSections.filterNot { it.kind == PromptSectionKind.CurrentInput }.mapNotNull { part ->
                val fragment = instructions.substring(offset, offset + part.characters)
                offset += part.characters
                fragment.takeIf { part.kind == PromptSectionKind.UserRole }
            }
            val expected = RurikoSkillRouter.requiredModules.map { module -> "\n${module.label}：${version.pack.markdown!!.getValue(module)}" }
            assertEquals(expected.map(::dialogueFingerprint), compared.map(::dialogueFingerprint))
            assertFalse(p.diagnostics.inspectedSections.any { it.kind == PromptSectionKind.Example })
        }
        var sent = ""
        val pipeline = UnifiedChat(persona, workingCopy = { source.load(D1PersonaAssets.Full).role() })
        val result = pipeline.send(UnifiedConversationMode.Ordinary, "本机合成", 0, false, false, null,
            SiwcResponses.dialogueEndpoint(settings.model, "") { bytes ->
                sent = JSONObject(bytes.toString(Charsets.UTF_8)).getString("instructions"); "SENTINEL_D1"
            }, continuity = ChatContinuity(inputTokens = D1PersonaAssets.DefaultChatBudget))
        assertTrue(result is UnifiedChatResult.Sent)
        assertTrue(source.load(D1PersonaAssets.Full).pack.markdown!!.values.all(sent::contains))
        assertArrayEquals(before, roleFile.readBytes())
        val restored = UnifiedChat(persona, workingCopy = old::current)
        assertTrue(restored.send(UnifiedConversationMode.Ordinary, "本机合成", 0, false, false, null,
            SiwcResponses.dialogueEndpoint(settings.model, "") { bytes ->
                assertTrue(JSONObject(bytes.toString(Charsets.UTF_8)).getString("instructions").contains("安全普通的合成文字。")); "SENTINEL_OLD"
            }, continuity = ChatContinuity()) is UnifiedChatResult.Sent)
        println("Private D1 parity verified: 3 role packs, 7 exact bodies each, production Full and old profile restoration.")
    }
}
