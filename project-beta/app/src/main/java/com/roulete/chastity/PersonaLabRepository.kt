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
                    if (row.status == LabStatus.InFlight) row.copy(status = LabStatus.Uncertain, step = LabDispatchStep.Incomplete) else row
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
                    snapshot = receipt.getJSONObject("snapshot").decodePromptSnapshot(), elapsed = receipt.getLong("elapsed"), bodyWritten = true,
                    step = LabDispatchStep.Completed)
            }.copy(dispatch = LabDispatch(LabDispatchStep.Completed))
        }
        terminal.delete()
    }

    fun applyImport(input: LabImport): LabWorkspace = edit { current ->
        val merged = (current.scenes + input.scenes).associateBy(LabScene::id).values.toList()
        require(merged.size <= 24) { "此空间最多保存 24 个场景" }
        val imported = input.versions.map { (label, pack) ->
            LabVersion(UUID.randomUUID(), label, pack, at = System.currentTimeMillis(), origin = PersonaOrigin.Import).seal()
        } + input.libraryVersions
        current.copy(scenes = merged, versions = appendVersions(current.versions, imported))
    }

    fun installD1(versions: List<LabVersion>): LabWorkspace = installCatalog(versions)

    fun installCatalog(seeds: List<LabVersion>): LabWorkspace = edit { current ->
        val seeded = seeds.associateBy(LabVersion::id)
        val old = current.versions.map { version ->
            val known = seeded[version.id]
            if (known == null) {
                val migrated = version.copy(archived = version.archived || version.retiredLegacy)
                if (migrated.manifest == null) migrated.seal() else migrated
            }
            else {
                check(known.checkedManifest() == version.checkedManifest()) { "内置角色与已存版本的哈希不一致。" }
                version.copy(origin = known.origin, exactSource = known.exactSource, builtIn = known.builtIn).seal()
            }
        }
        val knownIds = old.map(LabVersion::id).toSet()
        val now = System.currentTimeMillis()
        current.copy(versions = old + seeds.filterNot { it.id in knownIds }.map { row ->
            if (row.origin == PersonaOrigin.OfficialD1 && row.at == 0L) row.copy(at = now).seal() else row.seal()
        })
    }

    private fun appendVersions(current: List<LabVersion>, newRows: List<LabVersion>): List<LabVersion> {
        require(current.size + newRows.size <= 48) { "本机版本库最多容纳 48 个版本。" }
        val all = current + newRows.map(LabVersion::seal)
        check(all.map(LabVersion::id).distinct().size == all.size) { "角色版本 ID 重复。" }
        return all
    }

    fun saveVersion(parent: UUID?, label: String, pack: SafeRolePack, notes: String, copy: Boolean = false, ablation: Boolean = false): LabWorkspace = edit { current ->
        if (parent != null) check(current.versions.any { it.id == parent }) { "父版本已不可用。" }
        val child = LabVersion(UUID.randomUUID(), label, pack, at = System.currentTimeMillis(),
            origin = when {
                ablation || current.versions.any { it.id == parent && it.origin == PersonaOrigin.Ablation } -> PersonaOrigin.Ablation
                copy -> PersonaOrigin.Copy
                else -> PersonaOrigin.Edited
            }, parent = parent, notes = notes)
        current.copy(versions = appendVersions(current.versions, listOf(child)))
    }

    fun renameVersion(id: UUID, label: String, notes: String) = changeVersion(id) { it.copy(label = label, notes = notes) }

    fun archiveVersion(id: UUID, archived: Boolean, initial: PersonaSelection) = edit { current ->
        val version = current.versions.single { it.id == id }
        check(current.personaSelection(initial).version.id != id) { "当前正式版本不能归档。" }
        check(archived || !version.retiredLegacy) { "A1 / B1 / C1 保持归档。" }
        current.copy(versions = current.versions.map { if (it.id == id) version.copy(archived = archived) else it })
    }

    fun deleteVersion(id: UUID, initial: PersonaSelection) = edit { current ->
        val version = current.versions.single { it.id == id }
        check(version.origin !in setOf(PersonaOrigin.OfficialD1, PersonaOrigin.PreviousOfficial) &&
            current.personaSelection(initial).version.id != id && current.publications.none { it.version == id } &&
            current.versions.none { it.parent == id } && current.draft?.roles.orEmpty().none { it.id == id || it.parent == id } &&
            current.runs.none { run -> run.roles.any { it.id == id || it.parent == id } }) {
            "被草稿、实验、派生版本或发布历史引用的角色不能删除。请用归档。"
        }
        current.copy(versions = current.versions.filterNot { it.id == id })
    }

    private fun changeVersion(id: UUID, change: (LabVersion) -> LabVersion) = edit { current ->
        check(current.versions.any { it.id == id }) { "角色版本已不可用。" }
        current.copy(versions = current.versions.map { if (it.id == id) change(it) else it })
    }

    fun confirmPublication(intent: PersonaPublicationIntent, initial: PersonaSelection, now: Long = System.currentTimeMillis()) = edit { current ->
        val review = current.reviewPersona(intent.target, initial, intent.rollback)
        check(review.intent == intent) { "当前或目标版本已改变，请重新审核。" }
        val previous = if (current.publications.isNotEmpty()) current.publications else
            listOf(PersonaPublication(review.current.version.id, review.current.profile, now))
        val seed = if (current.versions.any { it.id == review.current.version.id }) emptyList() else listOf(review.current.version.seal())
        val receipt = PersonaPublication(review.target.version.id, review.target.profile, now)
        current.copy(versions = current.versions + seed, publications = previous + receipt)
    }

    fun importPreferences(archive: PreferenceArchive): LabWorkspace = edit { current ->
        require(archive.records.all { it.source == PreferenceSource.ArchivedHuman } &&
            archive.eligible.all { example -> archive.records.any { it.id == example.sourceId } }) { "偏好来源类型不符。" }
        val existing = current.preferences
        val known = existing.records.associateBy(ArchivedPreference::id)
        check(archive.records.all { known[it.id]?.let { stored -> stored == it } != false }) {
            "已有相同来源 ID 的不同版本，无法覆盖原始评审。"
        }
        val records = (existing.records + archive.records).distinctBy(ArchivedPreference::id)
        val oldExamples = existing.eligible.associateBy(LabPreferenceExample::key)
        check(archive.eligible.all { oldExamples[it.key]?.let { stored -> stored == it } != false }) {
            "同一出处的例句对不上原记录，原库保持不变。"
        }
        val eligible = (existing.eligible + archive.eligible).distinctBy(LabPreferenceExample::key)
        val evidence = (existing.evidence + archive.evidence).distinctBy(ArchiveEvidence::key)
        require(records.size <= 120 && eligible.size <= 200 && evidence.size <= 120) { "偏好资料达到本机上限。" }
        current.copy(preferences = PreferenceArchive(records, eligible, maxOf(existing.ambiguous, archive.ambiguous), evidence))
    }

    fun removePreference(id: String): LabWorkspace = edit { current ->
        fun references(settings: LabSettings?) = settings?.context?.preferenceExamples.orEmpty().any { it.sourceId == id }
        check(!references(current.draft?.settings) && current.draft?.clonedRounds.orEmpty().none { references(it.overrides) } &&
            current.runs.none { references(it.settings) || it.freeRounds.any { round -> references(round.overrides) } }) {
            "此来源仍被草稿或冻结实验使用。"
        }
        val pool = current.preferences
        current.copy(preferences = pool.copy(records = pool.records.filterNot { it.id == id },
            eligible = pool.eligible.filterNot { it.sourceId == id }, evidence = pool.evidence.filterNot { it.sourceId == id }))
    }

    fun saveCollection(parent: UUID?, label: String, kind: LabCollectionKind, scenes: List<LabScene>): LabWorkspace = edit { current ->
        val previous = parent?.let { id -> current.collections.singleOrNull { it.id == id } ?: error("找不到集合父版。") }
        check(previous == null || previous.kind == kind) { "版本不能更换开发、回归或留出用途。" }
        require(current.collections.size < 36) { "集合版本库已满。" }
        val compared = current.collections.filter { (it.kind == LabCollectionKind.Holdout) != (kind == LabCollectionKind.Holdout) }
            .flatMap(LabScenarioCollection::scenes).map(LabScene::turns)
        val used = if (kind == LabCollectionKind.Holdout) {
            current.runs.flatMap { run -> run.scenes.map(LabScene::turns) + run.freeRounds.map { listOf(it.input) } } +
                current.preferences.eligible.map { listOf(it.topic) }
        } else emptyList()
        check(scenes.none { scene -> (compared + used).any { likelyReused(scene.turns, it) } }) {
            "发现与已使用材料或独立留出集重叠的原始轮次。"
        }
        val edition = LabScenarioCollection(UUID.randomUUID(), parent, System.currentTimeMillis(), label, kind, scenes)
        current.copy(collections = current.collections + edition)
    }

    private fun LabWorkspace.collectionFor(draft: LabPlanDraft, cases: List<LabScene>, free: List<LabFreeRound>): LabCollectionRef? {
        val chosen = draft.collectionId?.let { id -> collections.singleOrNull { it.id == id } ?: error("找不到冻结集合版本。") }
        val held = collections.filter { it.kind == LabCollectionKind.Holdout }.flatMap(LabScenarioCollection::scenes)
        if (chosen != null) {
            require(draft.mode == LabMode.Fixed && cases.all { scene ->
                chosen.scenes.any { base -> base.id == scene.id && base.label == scene.label && base.turns.take(draft.turnLimit) == scene.turns }
            }) { "锁定的场景必须来自所选集合版本。" }
        }
        if (chosen?.kind == LabCollectionKind.Holdout) {
            check(draft.source == null && draft.repeats == 1 && cases.all(chosen.scenes::contains)) {
                "留出只允许独立开封一次，保留原轮次。"
            }
            check(cases.none { scene -> runs.any { prior -> prior.scenes.any { likelyReused(scene.turns, it.turns) } } }) {
                "该留出场景已经开封。请在历史实验查看。"
            }
        } else {
            check((cases.map(LabScene::turns) + free.map { listOf(it.input) }).none { turns -> held.any { likelyReused(turns, it.turns) } }) {
                "所选输入与留出集合重叠。请使用明确的留出评估入口。"
            }
        }
        return chosen?.lockReference()
    }

    private fun LabWorkspace.validateExampleSelection(settings: LabSettings?) {
        val selected = settings?.context?.preferenceExamples.orEmpty()
        require(selected.all { it in preferences.eligible }) { "草稿包含未经核对或已移除的独立例句。" }
        val held = collections.filter { it.kind == LabCollectionKind.Holdout }.flatMap(LabScenarioCollection::scenes)
        require(selected.none { example -> held.any { scene -> likelyReused(listOf(example.topic), scene.turns) } }) {
            "独立例句与留出材料重叠。"
        }
    }

    fun saveDraft(draft: LabPlanDraft): LabWorkspace = edit {
        it.validateExampleSelection(draft.settings)
        draft.clonedRounds.forEach { round -> it.validateExampleSelection(round.overrides) }
        it.copy(draft = draft)
    }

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
            val versions = draft.roles.map { selected ->
                val stored = current.versions.firstOrNull { it.id == selected.id }
                if (stored != null) {
                    check(!stored.archived && stored.checkedManifest() == selected.checkedManifest()) {
                        "角色已归档或完整性不一致，请重新选择。"
                    }
                }
                selected.seal()
            }
            require(versions.size in 1..6 && versions.none(LabVersion::archived) && versions.distinctBy(LabVersion::id).size == versions.size) {
                "请选择 1–6 个未归档角色"
            }
            val cases = if (draft.mode == LabMode.Fixed) draft.scenes.map { it.copy(turns = it.turns.take(draft.turnLimit)) } else emptyList()
            require(draft.mode == LabMode.Free || cases.isNotEmpty()) { "至少选择一个连续场景" }
            current.validateExampleSelection(draft.settings)
            val free = when {
                draft.mode != LabMode.Free -> emptyList()
                draft.clonedRounds.isNotEmpty() -> draft.clonedRounds.also { rounds ->
                    require(rounds.size <= 20 && rounds.all { round -> versions.map(LabVersion::id).containsAll(round.roles) }) {
                        "原自由轮的目标角色有变动，请保留原目标或另建自由实验。"
                    }
                    rounds.forEach { current.validateExampleSelection(it.overrides) }
                }
                draft.freeInput.isNotBlank() -> listOf(LabFreeRound(draft.freeInput, versions.map(LabVersion::id).toSet()))
                else -> emptyList()
            }
            val collection = current.collectionFor(draft, cases, free)
            val contrast = draft.source?.let { sourceId ->
                val source = current.runs.singleOrNull { it.id == sourceId } ?: error("找不到对照源实验。")
                LabCloneLink(sourceId, contrastLab(source, draft.copy(roles = versions, scenes = cases, clonedRounds = free)).changes)
            }
            val pilot = cases.size > 1 && versions.size == 3 && cases.any { it.id == "R01" && it.turns.size == 4 }
            val run = LabExperiment(id, System.currentTimeMillis(), versions, cases, draft.settings, pilot,
                mode = draft.mode, repeats = if (draft.mode == LabMode.Fixed) draft.repeats else 1, order = draft.order, freeRounds = free, contrast = contrast, collection = collection)
            require(run.allSlots.size <= 120) { "每个实验最多 120 个计划轮次" }
            current.copy(runs = current.runs + run, draft = draft)
        }.runs.single { it.id == id }
    }

    fun appendFreeRound(id: UUID, input: String, roles: Set<UUID>, overrides: LabSettings? = null): LabWorkspace = synchronized(lock) {
        val current = readLocal()
        current.validateExampleSelection(overrides)
        check(current.collections.filter { it.kind == LabCollectionKind.Holdout }.flatMap(LabScenarioCollection::scenes)
            .none { likelyReused(listOf(input), it.turns) }) { "此自由轮与留出材料重叠。" }
        update(id) { run ->
            check(run.mode == LabMode.Free && run.state == LabRunState.Ready && run.next == null && flights[path] == null) {
                "先处理现有轮次，再添加新输入。"
            }
            require(run.roles.map(LabVersion::id).containsAll(roles) && run.freeRounds.size < 20 && run.allSlots.size + roles.size <= 120)
            run.copy(freeRounds = run.freeRounds + LabFreeRound(input, roles, overrides))
        }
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
        val id = UUID.randomUUID()
        val now = System.currentTimeMillis()
        val run = update(ticket.runId) { run ->
            if (run.dispatch?.confirmation != ticket.id) throw LabDispatchRejected(LabDispatchStep.QueueChanged)
            checkQueue(run, ticket)
            val slot = ticket.slot
            val original = run.completedRounds.firstOrNull { it.slot == slot.original() }?.id.takeIf { slot.generation > 0 }
            val row = LabAttempt(id, slot, now, LabStatus.InFlight, step = LabDispatchStep.Preparing,
                retryOf = run.recentAttempt(slot)?.id.takeIf { ticket.retry }, regenerates = original)
            run.copy(attempts = run.attempts + row, dispatch = LabDispatch(LabDispatchStep.Preparing))
        }.runs.single { it.id == ticket.runId }
        flights[path] = id
        run to run.attempts.last()
    }

    fun recordWire(runId: UUID, id: UUID, wire: JSONObject, snapshot: ReplyPromptSnapshot, revision: LabWireRevision? = null,
        historyAttempts: List<UUID>? = null) = update(runId) { run ->
        check(flights[path] == id && run.state == LabRunState.Ready)
        run.changeAttempt(id) { row -> row.copy(request = wire, snapshot = snapshot, revision = revision, step = LabDispatchStep.Connecting, historyAttempts = historyAttempts) }
            .copy(dispatch = LabDispatch(LabDispatchStep.Connecting))
    }

    fun finish(runId: UUID, id: UUID, status: LabStatus, reply: String?, snapshot: ReplyPromptSnapshot?, elapsed: Long,
        step: LabDispatchStep, bodyWritten: Boolean, requiredTokens: Int? = null, detail: String? = null, clientCancelled: Boolean = false): LabWorkspace = synchronized(lock) {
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
                    row.copy(snapshot = snapshot ?: row.snapshot, status = status, reply = reply, elapsed = elapsed, bodyWritten = bodyWritten,
                        step = step, clientCancelled = clientCancelled)
                }.copy(dispatch = LabDispatch(step, requiredTokens = requiredTokens, detail = detail))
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
        val mayTry = if (ticket.retry) earlier?.status in setOf(LabStatus.Failed, LabStatus.Uncertain, LabStatus.Cancelled) else earlier == null
        val available = if (ticket.slot.generation == 0) run.ready(ticket.slot) else run.nextRegeneration(ticket.slot.original()) == ticket.slot
        if (run.state != LabRunState.Ready || !available || !mayTry || run.attempts.size >= 240) {
            throw LabDispatchRejected(LabDispatchStep.QueueChanged)
        }
    }

    fun review(runId: UUID, review: LabHumanReview): LabWorkspace = update(runId) { run ->
        review.validate(run)
        val existing = run.reviews.firstOrNull { it.scene == review.scene && it.turn == review.turn && it.repeat == review.repeat }
        if (review.sameAnnotations(existing)) return@update run
        val now = System.currentTimeMillis()
        val references = run.blindReview(review.scene, review.turn, review.repeat).flatMap { it.attempts }
        val saved = review.copy(at = existing?.at ?: if (existing == null) now else null, updated = now, attempts = references)
        run.copy(reviews = run.reviews.filterNot { it === existing } + saved)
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
