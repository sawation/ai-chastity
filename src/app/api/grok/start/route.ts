import { requestDeviceLogin } from "@/lib/grok/client"
import { ensureSessionId, publicGrok, withSession } from "@/lib/store"

export async function POST() {
  const id = await ensureSessionId()
  try {
    const view = await withSession(id, async (session) => {
      if (session.grok.tokens) return publicGrok(session)
      if (session.grok.device && session.grok.device.expiresAt > Date.now()) return publicGrok(session)
      const device = await requestDeviceLogin()
      session.grok.device = device
      return publicGrok(session)
    })
    return Response.json(view)
  } catch (error) {
    const message = error instanceof Error ? error.message : "无法开始登录。"
    return Response.json({ error: message }, { status: 502 })
  }
}
