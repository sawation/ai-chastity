import { randomBytes } from "node:crypto"
import { mkdir, readFile, rename, writeFile } from "node:fs/promises"
import path from "node:path"
import { cookies } from "next/headers"
import type { DeviceLogin, GrokTokens, TrialResult } from "@/lib/grok/client"
import { freshLock, tick, toView, type LockState, type LockView } from "@/lib/lock/engine"

const COOKIE = "luna_local"
const sessions = path.join(process.cwd(), "data", "sessions")
const chains = new Map<string, Promise<unknown>>()

export type SessionRecord = {
  id: string
  grok: {
    device: DeviceLogin | null
    tokens: GrokTokens | null
    lastTest: TrialResult | null
  }
  lock: LockState
}

function emptySession(id: string): SessionRecord {
  return { id, grok: { device: null, tokens: null, lastTest: null }, lock: freshLock() }
}

function fileFor(id: string): string {
  if (!/^[a-f0-9]{32}$/.test(id)) throw new Error("无效的会话。")
  return path.join(sessions, `${id}.json`)
}

async function readSession(id: string): Promise<SessionRecord> {
  try {
    const parsed = JSON.parse(await readFile(fileFor(id), "utf8")) as SessionRecord
    if (!parsed.lock || !parsed.grok) return emptySession(id)
    return parsed
  } catch {
    return emptySession(id)
  }
}

async function writeSession(session: SessionRecord): Promise<void> {
  await mkdir(sessions, { recursive: true })
  const destination = fileFor(session.id)
  const temporary = `${destination}.${process.pid}.tmp`
  await writeFile(temporary, JSON.stringify(session), { mode: 0o600 })
  await rename(temporary, destination)
}

export function withSession<T>(id: string, change: (session: SessionRecord) => Promise<T> | T): Promise<T> {
  const previous = chains.get(id) ?? Promise.resolve()
  const run = previous.catch(() => undefined).then(async () => {
    const session = await readSession(id)
    try {
      return await change(session)
    } finally {
      await writeSession(session)
    }
  })
  chains.set(
    id,
    run.then(
      () => undefined,
      () => undefined,
    ),
  )
  return run
}

export async function ensureSessionId(): Promise<string> {
  const jar = await cookies()
  const existing = jar.get(COOKIE)?.value
  if (existing && /^[a-f0-9]{32}$/.test(existing)) return existing
  const id = randomBytes(16).toString("hex")
  jar.set(COOKIE, id, {
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    maxAge: 60 * 60 * 24 * 30,
  })
  return id
}

export function allowedVerificationUrl(value: string | undefined): string | null {
  if (!value) return null
  try {
    const url = new URL(value)
    if (url.protocol !== "https:") return null
    if (url.hostname !== "accounts.x.ai" && url.hostname !== "auth.x.ai") return null
    return url.toString()
  } catch {
    return null
  }
}

export function publicGrok(session: SessionRecord, now = Date.now()) {
  const device = session.grok.device
  const pending = device && device.expiresAt > now ? device : null
  return {
    phase: session.grok.tokens ? "signed_in" : pending ? "pending" : "signed_out",
    userCode: pending?.userCode ?? null,
    verificationUri: allowedVerificationUrl(pending?.verificationUri),
    verificationUriComplete: allowedVerificationUrl(pending?.verificationUriComplete),
    expiresAt: pending?.expiresAt ?? null,
    intervalMs: pending?.intervalMs ?? 5000,
    lastTest: session.grok.lastTest,
  }
}

export function tickLock(session: SessionRecord, now = Date.now()): LockView {
  session.lock = tick(session.lock, now)
  return toView(session.lock)
}
