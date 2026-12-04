import { ensureSessionId, publicGrok, withSession } from "@/lib/store"

export async function POST() {
  const id = await ensureSessionId()
  const view = await withSession(id, (session) => {
    session.grok.tokens = null
    session.grok.device = null
    return publicGrok(session)
  })
  return Response.json(view)
}
