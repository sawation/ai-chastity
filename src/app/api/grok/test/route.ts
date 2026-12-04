import { refreshTokens, runSubscriptionTrial } from "@/lib/grok/client"
import { ensureSessionId, publicGrok, withSession } from "@/lib/store"

export async function GET() {
  const id = await ensureSessionId()
  const view = await withSession(id, (session) => publicGrok(session))
  return Response.json(view)
}

export async function POST() {
  const id = await ensureSessionId()
  try {
    const result = await withSession(id, async (session) => {
      if (!session.grok.tokens) {
        return { status: 401, body: { error: "还没有登录。", view: publicGrok(session) } }
      }
      if (session.grok.lastTest?.verdict === "accepted") {
        return {
          status: 409,
          body: { error: "这次试验已经发送过。", view: publicGrok(session) },
        }
      }
      let tokens = session.grok.tokens
      if (tokens.expiresAt - Date.now() < 2 * 60 * 1000) {
        tokens = await refreshTokens(tokens.refresh)
        session.grok.tokens = tokens
      }
      const trial = await runSubscriptionTrial(tokens.access)
      session.grok.lastTest = trial
      return { status: 200, body: { view: publicGrok(session) } }
    })
    return Response.json(result.body, { status: result.status })
  } catch (error) {
    const cleared = await withSession(id, (session) => {
      session.grok.tokens = null
      return publicGrok(session)
    })
    const message = error instanceof Error ? error.message : "试验没有完成。"
    return Response.json({ error: message, view: cleared }, { status: 401 })
  }
}
