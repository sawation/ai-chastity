import assert from "node:assert/strict"
import { test } from "node:test"
import {
  MANUAL_COOLDOWN_MS,
  MAX_DURATION_MS,
  MIN_DURATION_MS,
  arm,
  completeUnlock,
  emergencyUnlock,
  freshLock,
  manualUnlock,
  tick,
} from "./engine"

const start = 1_700_000_000_000

test("arming starts a lock that ignores a forward clock jump", () => {
  const armed = arm(freshLock(), start, 60 * 60 * 1000)
  assert.equal(armed.ok, true)
  if (!armed.ok) return
  const jumped = tick(armed.state, start + 3 * 60 * 60 * 1000)
  assert.equal(jumped.elapsedMs, 0)
  assert.equal(jumped.events.at(-1)?.kind, "clock_jump")
  const early = completeUnlock(jumped, start + 3 * 60 * 60 * 1000 + 1000)
  assert.equal(early.ok, false)
})

test("a backward clock change does not shorten the lock", () => {
  const armed = arm(freshLock(), start, MIN_DURATION_MS)
  assert.equal(armed.ok, true)
  if (!armed.ok) return
  const moved = tick(armed.state, start + 30_000)
  const rewound = tick(moved, start + 10_000)
  assert.equal(rewound.elapsedMs, 30_000)
  assert.equal(rewound.events.at(-1)?.kind, "clock_setback")
})

test("elapsed time opens only after the chosen duration", () => {
  const armed = arm(freshLock(), start, MIN_DURATION_MS)
  assert.equal(armed.ok, true)
  if (!armed.ok) return
  let state = armed.state
  for (let second = 1; second <= 119; second += 1) {
    state = tick(state, start + second * 1000)
  }
  assert.equal(completeUnlock(state, start + 119_000).ok, false)
  state = tick(state, start + 120_000)
  const opened = completeUnlock(state, start + 120_000)
  assert.equal(opened.ok, true)
  if (!opened.ok) return
  assert.equal(opened.state.phase, "open")
})

test("emergency unlock is immediate and does not start the manual cooldown", () => {
  const armed = arm(freshLock(), start, MAX_DURATION_MS)
  assert.equal(armed.ok, true)
  if (!armed.ok) return
  const opened = emergencyUnlock(armed.state, start + 5_000)
  assert.equal(opened.ok, true)
  if (!opened.ok) return
  assert.equal(opened.state.phase, "emergency_open")
  assert.equal(opened.state.cooldownRemainingMs, 0)
  const again = arm(opened.state, start + 6_000, MIN_DURATION_MS)
  assert.equal(again.ok, true)
  if (!again.ok) return
  assert.equal(manualUnlock(again.state, start + 7_000).ok, true)
})

test("manual unlock works once and then waits 72 hours", () => {
  const armed = arm(freshLock(), start, 60 * 60 * 1000)
  assert.equal(armed.ok, true)
  if (!armed.ok) return
  const opened = manualUnlock(armed.state, start + 1_000)
  assert.equal(opened.ok, true)
  if (!opened.ok) return
  assert.equal(opened.state.cooldownRemainingMs, MANUAL_COOLDOWN_MS)
  const relocked = arm(opened.state, start + 2_000, MIN_DURATION_MS)
  assert.equal(relocked.ok, true)
  if (!relocked.ok) return
  const blocked = manualUnlock(relocked.state, start + 3_000)
  assert.equal(blocked.ok, false)
  let cooled = blocked.state
  let cursor = start + 3_000
  while (cooled.cooldownRemainingMs > 0) {
    cursor += 2 * 60 * 1000
    cooled = tick(cooled, cursor)
  }
  assert.equal(manualUnlock(cooled, cursor).ok, true)
})

test("duration outside the allowed range is refused", () => {
  assert.equal(arm(freshLock(), start, MIN_DURATION_MS - 1).ok, false)
  assert.equal(arm(freshLock(), start, MAX_DURATION_MS + 1).ok, false)
})
