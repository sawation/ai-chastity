export const MANUAL_COOLDOWN_MS = 72 * 60 * 60 * 1000
export const MIN_DURATION_MS = 2 * 60 * 1000
export const MAX_DURATION_MS = 14 * 24 * 60 * 60 * 1000
export const MAX_GAP_MS = 2 * 60 * 1000
const MAX_EVENTS = 40

export type LockPhase = "open" | "locked" | "emergency_open"

export type LockEventKind =
  | "armed"
  | "emergency"
  | "manual"
  | "opened"
  | "clock_setback"
  | "clock_jump"

export type LockEvent = {
  at: number
  kind: LockEventKind
  detail: string
}

export type LockState = {
  phase: LockPhase
  durationMs: number
  elapsedMs: number
  cooldownRemainingMs: number
  lastWallMs: number | null
  events: LockEvent[]
}

export type LockResult =
  | { ok: true; state: LockState }
  | { ok: false; error: string; state: LockState }

export function freshLock(): LockState {
  return {
    phase: "open",
    durationMs: 0,
    elapsedMs: 0,
    cooldownRemainingMs: 0,
    lastWallMs: null,
    events: [],
  }
}

function withEvent(state: LockState, event: LockEvent): LockEvent[] {
  return [...state.events, event].slice(-MAX_EVENTS)
}

export function tick(state: LockState, now: number): LockState {
  if (state.lastWallMs === null) {
    return { ...state, lastWallMs: now }
  }
  const delta = now - state.lastWallMs
  if (delta === 0) return state
  if (delta < 0) {
    return {
      ...state,
      lastWallMs: now,
      events: withEvent(state, {
        at: now,
        kind: "clock_setback",
        detail: "系统时间回拨，剩余时间没有缩短。",
      }),
    }
  }
  if (delta > MAX_GAP_MS) {
    return {
      ...state,
      lastWallMs: now,
      events: withEvent(state, {
        at: now,
        kind: "clock_jump",
        detail: "时间跳变超过 2 分钟，剩余时间没有缩短。",
      }),
    }
  }
  return {
    ...state,
    elapsedMs: state.phase === "locked" ? state.elapsedMs + delta : state.elapsedMs,
    cooldownRemainingMs: Math.max(0, state.cooldownRemainingMs - delta),
    lastWallMs: now,
  }
}

export function remainingMs(state: LockState): number {
  if (state.phase !== "locked") return 0
  return Math.max(0, state.durationMs - state.elapsedMs)
}

export function arm(state: LockState, now: number, durationMs: number): LockResult {
  const current = tick(state, now)
  if (current.phase === "locked") {
    return { ok: false, error: "这段锁定还没结束。", state: current }
  }
  if (!Number.isFinite(durationMs) || durationMs < MIN_DURATION_MS || durationMs > MAX_DURATION_MS) {
    return { ok: false, error: "时长需要在 2 分钟到 14 天之间。", state: current }
  }
  return {
    ok: true,
    state: {
      ...current,
      phase: "locked",
      durationMs,
      elapsedMs: 0,
      lastWallMs: now,
      events: withEvent(current, {
        at: now,
        kind: "armed",
        detail: "已确认上锁。到点之前，这里发不出开锁命令。",
      }),
    },
  }
}

export function emergencyUnlock(state: LockState, now: number): LockResult {
  const current = tick(state, now)
  if (current.phase !== "locked") {
    return { ok: false, error: "现在没有进行中的锁定。", state: current }
  }
  return {
    ok: true,
    state: {
      ...current,
      phase: "emergency_open",
      lastWallMs: now,
      events: withEvent(current, {
        at: now,
        kind: "emergency",
        detail: "紧急开锁已在本机执行，没有询问 Grok。",
      }),
    },
  }
}

export function manualUnlock(state: LockState, now: number): LockResult {
  const current = tick(state, now)
  if (current.phase !== "locked") {
    return { ok: false, error: "现在没有进行中的锁定。", state: current }
  }
  if (current.cooldownRemainingMs > 0) {
    return { ok: false, error: "距离上一次手动开锁还没到 72 小时。", state: current }
  }
  return {
    ok: true,
    state: {
      ...current,
      phase: "open",
      cooldownRemainingMs: MANUAL_COOLDOWN_MS,
      lastWallMs: now,
      events: withEvent(current, {
        at: now,
        kind: "manual",
        detail: "手动开锁已使用。接下来 72 小时不能再用这一条。",
      }),
    },
  }
}

export function completeUnlock(state: LockState, now: number): LockResult {
  const current = tick(state, now)
  if (current.phase !== "locked") {
    return { ok: false, error: "现在没有进行中的锁定。", state: current }
  }
  if (current.elapsedMs < current.durationMs) {
    return { ok: false, error: "还没到点。", state: current }
  }
  return {
    ok: true,
    state: {
      ...current,
      phase: "open",
      lastWallMs: now,
      events: withEvent(current, {
        at: now,
        kind: "opened",
        detail: "到点，模拟锁盒已允许打开。",
      }),
    },
  }
}

export type LockView = {
  phase: LockPhase
  remainingMs: number
  cooldownRemainingMs: number
  durationMs: number
  elapsedMs: number
  canComplete: boolean
  canManual: boolean
  events: LockEvent[]
}

export function toView(state: LockState): LockView {
  return {
    phase: state.phase,
    remainingMs: remainingMs(state),
    cooldownRemainingMs: state.cooldownRemainingMs,
    durationMs: state.durationMs,
    elapsedMs: state.elapsedMs,
    canComplete: state.phase === "locked" && state.elapsedMs >= state.durationMs,
    canManual: state.phase === "locked" && state.cooldownRemainingMs <= 0,
    events: state.events.slice(-12).reverse(),
  }
}
