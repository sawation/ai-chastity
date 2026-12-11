package com.roulete.chastity

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonaLabTest {
    @get:Rule val files = TemporaryFolder()
    private val protection = AesPromptBodyProtection { SecretKeySpec(ByteArray(32) { 1 }, "AES") }
    private val settings = LabSettings("gpt-synthetic-model", "medium", 6000, true)
    private val bodies = RurikoSkillRouter.requiredModules.associateWith { "## ${it.label}\n\n用简洁、诚实的普通中文交流。" }
    private val roles = listOf("版甲", "版乙", "版丙").map { it to SafeRolePack(markdown = bodies) }
    private val scenarios = (1..6).map { scene ->
        LabScene("R0$scene", "合成场景 $scene", (1..4).map { "合成场景 $scene 的第 $it 条普通用户测试输入。" })
    }
    private fun file() = File(files.newFolder(), "persona.bin")
    private fun PersonaLabRepository.startPilot() = applyImport(LabImport(roles, scenarios)).let { state ->
        start(state.versions.map(LabVersion::id).toSet(), state.scenes.map(LabScene::id).toSet(), settings)
    }
    private val chat = UnifiedChat(testRurikoPersona(), workingCopy = { error("production role read") }) { error("expression ledger read") }

    @Test
    fun directEntrySendsTwelveThenSixtyMoreWithoutResendingAndKeepsLanesIsolated(): Unit = runBlocking {
        val durable = file()
        val initial = PersonaLabRepository(durable, protection).startPilot()
        assertEquals(72, initial.allSlots.size)
        assertEquals(12, initial.allowedSlots.size)
        val scope = PersonaLabRepository(durable, protection)
        val sent = mutableSetOf<LabSlot>()
        suspend fun drive(expected: LabExperiment): LabExperiment {
            val next = checkNotNull(expected.next)
            val runner = PersonaLabRunner(scope, chat)
            val result = runner.sendOne(scope.requestConfirmation(expected.id, next, false), { null }) { locked, capture ->
                assertEquals(settings, locked)
                SiwcResponses.dialogueEndpoint(locked.model, locked.effort, capture = capture) { bytes ->
                    val wire = JSONObject(bytes.toString(Charsets.UTF_8))
                    assertTrue(sent.add(next))
                    val active = scope.read().runs.single().attempts.last()
                    assertEquals(LabStatus.InFlight, active.status)
                    assertEquals(wire.toString(), active.request?.toString())
                    val messages = wire.getJSONArray("input")
                    assertEquals(next.turn * 2 + 1, messages.length())
                    for (index in 0 until next.turn) {
                        assertEquals(expected.scene(next).turns[index], messages.getJSONObject(index * 2).getString("content"))
                        assertEquals("SENTINEL_SSE_OK", messages.getJSONObject(index * 2 + 1).getString("content"))
                    }
                    assertEquals(expected.scene(next).turns[next.turn], messages.getJSONObject(messages.length() - 1)
                        .getJSONArray("content").getJSONObject(0).getString("text"))
                    assertFalse(wire.has("tools"))
                    assertFalse(wire.getBoolean("store"))
                    assertTrue(wire.getBoolean("stream"))
                    assertFalse(wire.has("previous_response_id"))
                    capture.bodyWritten()
                    capture.httpStatus(200)
                    SiwcResponses.read(completedStream().reader().buffered(), capture::completedUsage)
                }
            }
            return result.runs.single()
        }
        var report = initial
        repeat(12) { report = drive(report) }
        assertNull(report.next)
        assertEquals(12, PersonaLabRepository(durable, protection).recover().runs.single().completed.size)
        val originalRoles = report.roles
        scope.applyImport(LabImport(versions = listOf("后续版本" to SafeRolePack(markdown = bodies)), scenes = listOf(scenarios.first().copy(label = "新版场景"))))
        report = scope.approvePilot(report.id).runs.single()
        assertEquals(originalRoles, report.roles)
        assertEquals(scenarios.first().label, report.scenes.first().label)
        repeat(60) { report = drive(report) }
        assertNull(report.next)
        assertEquals(72, report.completed.size)
        assertEquals(72, sent.size)
        assertEquals(PromptUsage(12, 2, 14), report.completed.last().snapshot?.usage)
        assertFalse(durable.readBytes().toString(Charsets.ISO_8859_1).contains("SENTINEL_SSE_OK"))
        val blind = report.blind(report.scenes.first(), 0)
        assertEquals(blind.map { it.role }, PersonaLabRepository(durable, protection).read().runs.single().blind(report.scenes.first(), null).map { it.role })
        val choice = blind.first()
        val review = LabHumanReview("R01", 0, LabVerdict.Best, choice.number, "合成评审备注", "", mapOf(choice.sentences().first().first to LabMark.Neutral))
        val reviewed = scope.review(report.id, review).runs.single()
        val persistedReview = PersonaLabRepository(durable, protection).read().runs.single().reviews.single()
        assertEquals(review, persistedReview.copy(at = null, updated = null, attempts = emptyList()))
        assertTrue(persistedReview.at != null && persistedReview.attempts.size == 3)
        val bytes = ByteArrayOutputStream()
        reviewed.writeZip(bytes)
        val entries = mutableMapOf<String, String>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8) }
        }
        assertEquals(setOf("README.md", "schema.json", "manifest.json", "experiment.json", "personas.json", "scenes.json", "conversations.json",
            "attempts.json", "snapshots.json", "human-review.json", "ai-review.json", "role-differences.json", "stats.json"), entries.keys)
        assertEquals("human", JSONObject(entries.getValue("human-review.json")).getString("origin"))
        assertEquals(72, JSONObject(entries.getValue("stats.json")).getInt("completed"))
        assertTrue(entries.values.none { it.contains("Authorization") || it.contains("access_token") })
    }

    @Test
    fun incompleteSseAndRateLimitPauseManualRetryAndRestartCannotResendSuccess(): Unit = runBlocking {
        val durable = file()
        val repo = PersonaLabRepository(durable, protection)
        val run = repo.startPilot()
        val first = checkNotNull(run.next)
        var callbacks = 0
        val runner = PersonaLabRunner(repo, chat)
        fun response(code: Int, stream: String) = { conf: LabSettings, capture: PromptRequestCapture ->
            SiwcResponses.dialogueEndpoint(conf.model, conf.effort, capture = capture) {
                callbacks++
                capture.bodyWritten(); capture.httpStatus(code)
                SiwcResponses.read(stream.reader().buffered(), capture::completedUsage)
            }
        }
        val early = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"SENTINEL_PARTIAL\"}\n\n"
        val uncertain = runner.sendOne(repo.requestConfirmation(run.id, first, false), { null }, endpoint = response(200, early)).runs.single()
        assertEquals(LabStatus.Uncertain, uncertain.attempts.single().status)
        assertNull(uncertain.attempts.single().reply)
        assertEquals(LabRunState.Paused, uncertain.state)
        repo.setState(run.id, LabRunState.Ready)
        assertThrows(IllegalStateException::class.java) { repo.requestConfirmation(run.id, first, retry = false) }
        val limited = runner.sendOne(repo.requestConfirmation(run.id, first, true), { null }, endpoint = response(429, early)).runs.single()
        assertEquals(LabStatus.Failed, limited.attempts.last().status)
        assertEquals(429, limited.attempts.last().snapshot?.httpStatus)
        assertEquals(LabRunState.Paused, limited.state)
        repo.setState(run.id, LabRunState.Ready)
        assertEquals(1, runner.sendOne(repo.requestConfirmation(run.id, first, true), { null }, endpoint = response(200, completedStream())).runs.single().completed.size)
        assertThrows(IllegalStateException::class.java) { PersonaLabRepository(durable, protection).requestConfirmation(run.id, first, retry = true) }
        assertEquals(3, callbacks)
        val second = checkNotNull(repo.read().runs.single().next)
        val base = repo.read()
        val processKilled = base.copy(runs = base.runs.map { it.copy(attempts = it.attempts + LabAttempt(UUID.randomUUID(), second, 2, LabStatus.InFlight)) })
        val binding = "project-beta-persona-lab-v1:${durable.name}".toByteArray()
        durable.writeBytes(protection.seal(processKilled.json().toString().toByteArray(), binding))
        val restarted = PersonaLabRepository(durable, protection).recover().runs.single()
        assertEquals(LabStatus.Uncertain, restarted.attempts.last().status)
        assertEquals(second, restarted.next)
        assertEquals(1, restarted.completed.size)
    }

    @Test
    fun actualWireRejectsUnknownFieldsAndCredentialsBeforeTransportAndCompatibleJsonlLoads() {
        val body = SiwcResponses.dialogueBody(settings.model, settings.effort,
            chat.experimentPrompt(scenarios[0].turns[0], emptyList(), LabVersion(UUID.randomUUID(), "合成", roles[0].second).role(), settings))
        assertNotNull(labWire(body, settings))
        val extra = JSONObject(body.toString(Charsets.UTF_8)).put("headers", JSONObject().put("Authorization", "Bearer SYNTHETIC"))
        assertThrows(IllegalStateException::class.java) { labWire(extra.toString().toByteArray(), settings) }
        val text = JSONObject(body.toString(Charsets.UTF_8)).put("instructions", "Authorization: Bearer SYNTHETIC")
        assertThrows(IllegalStateException::class.java) { labWire(text.toString().toByteArray(), settings) }
        val lines = scenarios.joinToString("\n") { it.json().toString() }
        assertEquals(scenarios, parseLabScenes(lines))
        assertEquals("合成标签", parseLabScenes("""[{"scene_id":"R01","labels":["合成标签"],"user_turns":["普通合成输入"]}]""").single().label)
    }

    @Test
    fun foregroundGateAndCancellationKeepAnUncertainRecordWithoutACompletedReply(): Unit = runBlocking {
        val durable = file()
        val repo = PersonaLabRepository(durable, protection)
        val run = repo.startPilot()
        val slot = checkNotNull(run.next)
        val runner = PersonaLabRunner(repo, chat)
        var reached = false
        fun endpoint(config: LabSettings, capture: PromptRequestCapture) =
            SiwcResponses.dialogueEndpoint(config.model, config.effort, capture = capture) {
                reached = true
                capture.bodyWritten()
                throw CancellationException("foreground lost")
            }
        try { runner.sendOne(repo.requestConfirmation(run.id, slot, false), { LabDispatchStep.ForegroundRequired }, endpoint = ::endpoint); fail("background should be rejected") }
        catch (_: IllegalStateException) { }
        assertFalse(reached)
        assertTrue(repo.read().runs.single().attempts.isEmpty())
        try { runner.sendOne(repo.requestConfirmation(run.id, slot, false), { null }, endpoint = ::endpoint); fail("cancellation should propagate") }
        catch (_: CancellationException) { }
        assertTrue(reached)
        val saved = PersonaLabRepository(durable, protection).recover().runs.single()
        assertEquals(LabRunState.Paused, saved.state)
        assertEquals(LabStatus.Uncertain, saved.attempts.single().status)
        assertNotNull(saved.attempts.single().request)
        assertNull(saved.attempts.single().reply)
        assertEquals(slot, saved.next)
    }

    @Test
    fun selectedPrivateArchiveWhenSuppliedUsesOnlyNextInputs() {
        val path = System.getenv("BETA_PERSONA_LAB_IMPORT_ZIP") ?: return
        val prepared = readLabZip(File(path))
        assertEquals(3, prepared.versions.size)
        assertEquals(6, prepared.scenes.size)
        assertTrue(prepared.scenes.all { it.turns.size == 4 })
        assertTrue(prepared.versions.all { it.second.markdown?.size == 7 })
        val first = prepared.scenes.single { it.id == "R01" }.turns.first()
        prepared.versions.forEach { (label, pack) ->
            val prompt = chat.experimentPrompt(first, emptyList(), LabVersion(UUID.randomUUID(), label, pack).role(), settings)
            assertEquals(7, prompt.diagnostics.curatedModules.size)
            assertEquals(1, labWire(SiwcResponses.dialogueBody(settings.model, settings.effort, prompt), settings).getJSONArray("input").length())
        }
        println("Private next-only archive verified: 3 roles, 6 scenes, four fixed user turns each, initial projected request offline.")
    }

    private fun completedStream() = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"SENTINEL_SSE_OK\"}\n\n" +
        "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":12,\"output_tokens\":2,\"total_tokens\":14}}}\n\n"
}
