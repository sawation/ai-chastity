package com.roulete.chastity

import java.io.File
import java.util.UUID
import org.json.JSONObject

internal class PersonaLabRepository(private val file: File, private val protection: PromptBodyProtection) {
    private val path = file.absolutePath
    private val binding = "project-beta-persona-lab-v1:${file.name}".toByteArray()

    fun read(): LabWorkspace = synchronized(lock) { readLocal() }

    fun recover(): LabWorkspace = edit { workspace ->
        workspace.copy(runs = workspace.runs.map { run ->
            val interrupted = run.attempts.any { it.status == LabStatus.InFlight && flights[path] != it.id }
            if (!interrupted) run else run.copy(state = LabRunState.Paused, attempts = run.attempts.map { row ->
                if (row.status == LabStatus.InFlight) row.copy(status = LabStatus.Uncertain) else row
            })
        })
    }

    fun applyImport(input: LabImport): LabWorkspace = edit { current ->
        require(current.versions.size + input.versions.size <= 24) { "此空间最多保存 24 个角色版本" }
        val merged = (current.scenes + input.scenes).associateBy(LabScene::id).values.toList()
        require(merged.size <= 24) { "此空间最多保存 24 个场景" }
        current.copy(scenes = merged, versions = current.versions + input.versions.map { (label, pack) ->
            LabVersion(UUID.randomUUID(), label, pack)
        })
    }

    fun start(roles: Set<UUID>, scenes: Set<String>, settings: LabSettings): LabExperiment {
        val id = UUID.randomUUID()
        return edit { current ->
            require(current.runs.size < 12) { "最多保存 12 个冻结实验" }
            val versions = current.versions.filter { it.id in roles }
            val cases = current.scenes.filter { it.id in scenes }
            require(versions.size == roles.size && versions.size in 1..6 && cases.size == scenes.size && cases.isNotEmpty()) {
                "请选择 1–6 个角色和至少一个场景"
            }
            require(versions.size * cases.sumOf { it.turns.size } <= 120) { "每个实验最多 120 个计划轮次" }
            val pilot = cases.size > 1 && versions.size == 3 && cases.any { it.id == "R01" && it.turns.size == 4 }
            current.copy(runs = current.runs + LabExperiment(id, System.currentTimeMillis(), versions, cases, settings, pilot))
        }.runs.single { it.id == id }
    }

    fun setState(id: UUID, state: LabRunState): LabWorkspace = update(id) { run ->
        check(run.state != LabRunState.Cancelled || state == LabRunState.Cancelled) { "已取消的实验保留为只读" }
        run.copy(state = state)
    }

    fun approvePilot(id: UUID): LabWorkspace = update(id) { run ->
        check(run.pilot && !run.pilotApproved && run.next == null && run.state != LabRunState.Cancelled) { "请先完成 R01 的前置验收" }
        run.copy(pilotApproved = true)
    }

    fun claim(id: UUID, expected: LabSlot, retry: Boolean): Pair<LabExperiment, LabAttempt> = synchronized(lock) {
        check(flights[path] == null) { "已有一轮请求正在处理" }
        val row = LabAttempt(UUID.randomUUID(), expected, System.currentTimeMillis(), LabStatus.InFlight)
        val run = update(id) { run ->
            check(run.state == LabRunState.Ready && run.next == expected) { "实验状态已改变，请重新确认" }
            val earlier = run.recentAttempt(expected)
            check(if (retry) earlier?.status in setOf(LabStatus.Failed, LabStatus.Uncertain) else earlier == null) {
                "失败或不确定的轮次须由用户明确重试"
            }
            check(run.attempts.size < 240) { "本实验达到尝试记录上限" }
            run.copy(attempts = run.attempts + row)
        }.runs.single { it.id == id }
        flights[path] = row.id
        run to row
    }

    fun recordWire(runId: UUID, id: UUID, wire: JSONObject, snapshot: ReplyPromptSnapshot) = update(runId) { run ->
        check(flights[path] == id && run.state == LabRunState.Ready)
        run.changeAttempt(id) { row -> row.copy(request = wire, snapshot = snapshot) }
    }

    fun finish(runId: UUID, id: UUID, status: LabStatus, reply: String?, snapshot: ReplyPromptSnapshot?, elapsed: Long): LabWorkspace = synchronized(lock) {
        try {
            check(flights[path] == id && status != LabStatus.InFlight)
            update(runId) { run ->
                val changed = run.changeAttempt(id) { row ->
                    check(status != LabStatus.Completed || row.request != null && snapshot != null && reply != null)
                    row.copy(snapshot = snapshot ?: row.snapshot, status = status, reply = reply, elapsed = elapsed)
                }
                if (status == LabStatus.Completed || changed.state == LabRunState.Cancelled) changed else changed.copy(state = LabRunState.Paused)
            }
        } finally {
            if (flights[path] == id) flights.remove(path)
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
