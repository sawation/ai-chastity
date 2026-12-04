import { arm, completeUnlock, emergencyUnlock, manualUnlock, toView } from "@/lib/lock/engine"
import { ensureSessionId, tickLock, withSession } from "@/lib/store"

export async function GET() {
  const id = await ensureSessionId()
  const view = await withSession(id, (session) => tickLock(session))
  return Response.json(view)
}

export async function POST(request: Request) {
  const id = await ensureSessionId()
  const body = (await request.json().catch(() => null)) as { action?: string; durationMs?: number } | null
  const action = body?.action
  const result = await withSession(id, (session) => {
    const now = Date.now()
    if (action === "tick") return { ok: true as const, view: tickLock(session, now) }
    const current =
      action === "arm"
        ? arm(session.lock, now, Number(body?.durationMs))
        : action === "emergency"
          ? emergencyUnlock(session.lock, now)
          : action === "manual"
            ? manualUnlock(session.lock, now)
            : action === "complete"
              ? completeUnlock(session.lock, now)
              : { ok: false as const, error: "未知操作。", state: session.lock }
    session.lock = current.state
    return {
      ok: current.ok,
      error: current.ok ? undefined : current.error,
      view: toView(current.state),
    }
  })
  return Response.json(result, { status: result.ok ? 200 : 400 })
}
