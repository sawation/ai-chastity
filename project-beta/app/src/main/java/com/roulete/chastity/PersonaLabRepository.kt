package com.roulete.chastity

import java.io.File
import java.util.UUID
import org.json.JSONObject

internal class PersonaLabRepository(private val file: File, private val protection: PromptBodyProtection) {
    private val path = file.absolutePath
    private val binding = "project-beta-persona-lab-v1:${file.name}".toByteArray()
    private val terminal = File(file.path + ".completed")
    private val terminalBinding = binding + ":SSE-terminal".toByteArray()

    fun read(): LabWorkspace = synchronized(lock) { readLocal() }

    fun recover(): LabWorkspace = synchronized(lock) {
        recoverTerminal()
        edit { workspace ->
            workspace.copy(runs = workspace.runs.map { run ->
                val interrupted = run.attempts.any { it.status == LabStatus.InFlight && flights[path] != it.id }
                if (!interrupted) run else run.copy(state = LabRunState.Paused, dispatch = LabDispatch(LabDispatchStep.Incomplete), attempts = run.attempts.map { row ->
                    if (row.status == LabStatus.InFlight) row.copy(status = LabStatus.Uncertain) else row
                })
            })
        }
    }

    private fun recoverTerminal() {
        if (!terminal.exists()) return
        check(terminal.length() in 28..LabStoreLimit)
        val plain = protection.open(terminal.readBytes(), terminalBinding)
        val receipt = try { JSONObject(plain.toString(Charsets.UTF_8)) } finally { plain.fill(0) }
        val id = UUID.fromString(receipt.getString("attempt"))
        update(UUID.fromString(receipt.getString("run"))) { run ->
            val row = run.attempts.single { it.id == id }
            if (row.status == LabStatus.Completed) run else run.changeAttempt(id) {
                check(it.request != null)
                it.copy(status = LabStatus.Completed, reply = receipt.getString("reply"),
                    snapshot = receipt.getJSONObject("snapshot").decodePromptSnapshot(), elapsed = receipt.getLong("elapsed"), bodyWritten = true)
            }.copy(dispatch = LabDispatch(LabDispatchStep.Completed))
        }
        terminal.delete()
    }

    fun applyImport(input: LabImport): LabWorkspace = edit { current ->
        require(current.versions.size + input.versions.size <= 24) { "此空间最多保存 24 个角色版本" }
        val merged = (current.scenes + input.scenes).associateBy(LabScene::id).values.toList()
        require(merged.size <= 24) { "此空间最多保存 24 个场景" }
        current.copy(scenes = merged, versions = current.versions + input.versions.map { (label, pack) ->
            LabVersion(UUID.randomUUID(), label, pack)
        })
    }

    fun installD1(versions: List<LabVersion>): LabWorkspace = edit { current ->
        val known = current.versions.map(LabVersion::id).toSet()
        current.copy(versions = current.versions + versions.filterNot { it.id in known })
    }

    fun saveDraft(draft: LabPlanDraft): LabWorkspace = edit { it.copy(draft = draft) }

    fun notePreview(id: UUID, slot: LabSlot, revision: LabPreviewRevision): LabWorkspace = update(id) { run ->
        check(slot.original() in run.allowedSlots)
        run.copy(previews = (run.previews + (slot to revision)).entries.toList().takeLast(240).associate { it.toPair() })
    }

    fun useReplyForContinuation(id: UUID, slot: LabSlot): LabWorkspace = update(id) { run ->
        check(flights[path] == null && run.state != LabRunState.Cancelled && run.completed.any { it.slot == slot }) {
            "只可选用已完成且未取消的实验回复。"
        }
        run.copy(selectedReplies = run.selectedReplies + (slot.original() to slot.generation))
    }

    fun start(roles: Set<UUID>, scenes: Set<String>, settings: LabSettings): LabExperiment {
        val workspace = read()
        val versions = workspace.versions.filter { it.id in roles && !it.archived }
        val cases = workspace.scenes.filter { it.id in scenes }
        require(versions.size == roles.size && cases.size == scenes.size) { "选择的角色或场景不可用" }
        return startDraft(LabPlanDraft(versions, cases, settings, order = LabOrder.RoleFirst))
    }

    fun startDraft(draft: LabPlanDraft): LabExperiment {
        val id = UUID.randomUUID()
        return edit { current ->
            require(current.runs.size < 12) { "最多保存 12 个冻结实验" }
            val versions = draft.roles
            require(versions.size in 1..6 && versions.none(LabVersion::archived) && versions.distinctBy(LabVersion::id).size == versions.size) {
                "请选择 1–6 个未归档角色"
            }
            val cases = if (draft.mode == LabMode.Fixed) draft.scenes.map { it.copy(turns = it.turns.take(draft.turnLimit)) } else emptyList()
            require(draft.mode == LabMode.Free || cases.isNotEmpty()) { "至少选择一个连续场景" }
            val free = if (draft.mode == LabMode.Free && draft.freeInput.isNotBlank()) listOf(LabFreeRound(draft.freeInput, versions.map(LabVersion::id).toSet())) else emptyList()
            val pilot = cases.size > 1 && versions.size == 3 && cases.any { it.id == "R01" && it.turns.size == 4 }
            val run = LabExperiment(id, System.currentTimeMillis(), versions, cases, draft.settings, pilot,
                mode = draft.mode, repeats = if (draft.mode == LabMode.Fixed) draft.repeats else 1, order = draft.order, freeRounds = free)
            require(run.allSlots.size <= 120) { "每个实验最多 120 个计划轮次" }
            current.copy(runs = current.runs + run, draft = draft)
        }.runs.single { it.id == id }
    }

    fun appendFreeRound(id: UUID, input: String, roles: Set<UUID>, overrides: LabSettings? = null): LabWorkspace = update(id) { run ->
        check(run.mode == LabMode.Free && run.state == LabRunState.Ready && run.next == null && flights[path] == null) {
            "先处理现有轮次，再添加新输入。"
        }
        require(run.roles.map(LabVersion::id).containsAll(roles) && run.freeRounds.size < 20 && run.allSlots.size + roles.size <= 120)
        run.copy(freeRounds = run.freeRounds + LabFreeRound(input, roles, overrides))
    }

    fun setState(id: UUID, state: LabRunState): LabWorkspace = update(id) { run ->
        check(run.state != LabRunState.Cancelled || state == LabRunState.Cancelled) { "已取消的实验保留为只读" }
        run.copy(state = state)
    }

    fun approvePilot(id: UUID): LabWorkspace = update(id) { run ->
        check(run.pilot && !run.pilotApproved && run.next == null && run.state != LabRunState.Cancelled) { "请先完成 R01 的前置验收" }
        run.copy(pilotApproved = true)
    }

    fun requestConfirmation(id: UUID, slot: LabSlot, retry: Boolean, preview: LabPreviewRevision? = null): LabSendTicket = synchronized(lock) {
        if (flights[path] != null) throw LabDispatchRejected(LabDispatchStep.Busy)
        val ticket = LabSendTicket(UUID.randomUUID(), id, slot, retry, preview)
        update(id) { run ->
            checkQueue(run, ticket)
            run.copy(dispatch = LabDispatch(LabDispatchStep.AwaitingConfirmation, confirmation = ticket.id))
        }
        ticket
    }

    fun noteDispatch(id: UUID, step: LabDispatchStep, ticket: LabSendTicket? = null): LabWorkspace = update(id) { run ->
        val activeFlight = run.attempts.any { it.id == flights[path] }
        if (activeFlight || (ticket != null && run.dispatch?.confirmation != ticket.id)) run
        else run.copy(dispatch = LabDispatch(step))
    }

    fun claim(ticket: LabSendTicket): Pair<LabExperiment, LabAttempt> = synchronized(lock) {
        recoverTerminal()
        if (flights[path] != null) throw LabDispatchRejected(LabDispatchStep.Busy)
        val row = LabAttempt(UUID.randomUUID(), ticket.slot, System.currentTimeMillis(), LabStatus.InFlight)
        val run = update(ticket.runId) { run ->
            if (run.dispatch?.confirmation != ticket.id) throw LabDispatchRejected(LabDispatchStep.QueueChanged)
            checkQueue(run, ticket)
            run.copy(attempts = run.attempts + row, dispatch = LabDispatch(LabDispatchStep.Preparing))
        }.runs.single { it.id == ticket.runId }
        flights[path] = row.id
        run to row
    }

    fun recordWire(runId: UUID, id: UUID, wire: JSONObject, snapshot: ReplyPromptSnapshot, revision: LabWireRevision? = null) = update(runId) { run ->
        check(flights[path] == id && run.state == LabRunState.Ready)
        run.changeAttempt(id) { row -> row.copy(request = wire, snapshot = snapshot, revision = revision) }
            .copy(dispatch = LabDispatch(LabDispatchStep.Connecting))
    }

    fun finish(runId: UUID, id: UUID, status: LabStatus, reply: String?, snapshot: ReplyPromptSnapshot?, elapsed: Long,
        step: LabDispatchStep, bodyWritten: Boolean, requiredTokens: Int? = null): LabWorkspace = synchronized(lock) {
        try {
            check(flights[path] == id && status != LabStatus.InFlight)
            if (status == LabStatus.Completed) {
                val replyBytes = JSONObject().put("attempt", id.toString()).put("run", runId.toString()).put("elapsed", elapsed)
                    .put("reply", checkNotNull(reply)).put("snapshot", checkNotNull(snapshot).encodePromptSnapshot()).toString().toByteArray()
                try { writeDialogueLocalFile(terminal, protection.seal(replyBytes, terminalBinding), LabStoreLimit) }
                finally { replyBytes.fill(0) }
            }
            val saved = update(runId) { run ->
                val changed = run.changeAttempt(id) { row ->
                    check(status != LabStatus.Completed || row.request != null && snapshot != null && reply != null)
                    row.copy(snapshot = snapshot ?: row.snapshot, status = status, reply = reply, elapsed = elapsed, bodyWritten = bodyWritten)
                }.copy(dispatch = LabDispatch(step, requiredTokens = requiredTokens))
                if (status == LabStatus.Completed || changed.state == LabRunState.Cancelled) changed else changed.copy(state = LabRunState.Paused)
            }
            if (status == LabStatus.Completed) terminal.delete()
            saved
        } finally {
            if (flights[path] == id) flights.remove(path)
        }
    }

    private fun checkQueue(run: LabExperiment, ticket: LabSendTicket) {
        val earlier = run.recentAttempt(ticket.slot)
        val mayTry = if (ticket.retry) earlier?.status in setOf(LabStatus.Failed, LabStatus.Uncertain) else earlier == null
        val available = if (ticket.slot.generation == 0) run.ready(ticket.slot) else run.nextRegeneration(ticket.slot.original()) == ticket.slot
        if (run.state != LabRunState.Ready || !available || !mayTry || run.attempts.size >= 240) {
            throw LabDispatchRejected(LabDispatchStep.QueueChanged)
        }
    }

    fun review(runId: UUID, review: LabHumanReview): LabWorkspace = update(runId) { run ->
        review.validate(run)
        run.copy(reviews = run.reviews.filterNot { it.scene == review.scene && it.turn == review.turn } + review)
    }

    private fun LabExperiment.changeAttempt(id: UUID, transform: (LabAttempt) -> LabAttempt): LabExperiment {
        val indexed = attempts.indexOfFirst { it.id == id && it.status == LabStatus.InFlight }
        check(indexed != -1)
        return copy(attempts = attempts.toMutableList().apply { this[indexed] = transform(this[indexed]) })
    }

    private fun update(id: UUID, transform: (LabExperiment) -> LabExperiment): LabWorkspace = edit { state ->
        check(state.runs.any { it.id == id })
        state.copy(runs = state.runs.map { if (it.id == id) transform(it) else it })
    }

    private fun edit(transform: (LabWorkspace) -> LabWorkspace): LabWorkspace = synchronized(lock) {
        val previous = readLocal()
        val current = transform(previous)
        if (current != previous) {
            val plain = current.json().toString().toByteArray(Charsets.UTF_8)
            try {
                check(plain.size + 28 <= LabStoreLimit) { "本机实验空间达到上限" }
                writeDialogueLocalFile(file, protection.seal(plain, binding), LabStoreLimit)
            } finally { plain.fill(0) }
        }
        current
    }

    private fun readLocal(): LabWorkspace {
        if (!file.exists()) return LabWorkspace()
        check(file.length() in 28..LabStoreLimit)
        val plain = protection.open(file.readBytes(), binding)
        return try { LabWorkspace.from(JSONObject(plain.toString(Charsets.UTF_8))) } finally { plain.fill(0) }
    }

    private companion object {
        val lock = Any()
        val flights = mutableMapOf<String, UUID>()
    }
}
