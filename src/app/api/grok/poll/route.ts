import { pollDeviceLogin } from "@/lib/grok/client"
import { ensureSessionId, publicGrok, withSession } from "@/lib/store"

export async function POST() {
  const id = await ensureSessionId()
  try {
  const outcome = await withSession(id, async (session) => {
    const device = session.grok.device
    if (!device) return { view: publicGrok(session), notice: null as string | null }
    if (device.expiresAt <= Date.now()) {
      session.grok.device = null
      return { view: publicGrok(session), notice: "这组登录码已过期。" }
    }
    const polled = await pollDeviceLogin(device.deviceCode)
    if (polled.kind === "tokens") {
      session.grok.tokens = polled.tokens
      session.grok.device = null
      return { view: publicGrok(session), notice: null }
    }
    if (polled.kind === "denied") {
      session.grok.device = null
      return { view: publicGrok(session), notice: "这次登录被拒绝了。" }
    }
    if (polled.kind === "expired") {
      session.grok.device = null
      return { view: publicGrok(session), notice: "这组登录码已过期。" }
    }
    if (polled.kind === "error") {
      return { view: publicGrok(session), notice: polled.message }
    }
    return { view: publicGrok(session), notice: null }
  })
  return Response.json(outcome)
  } catch (error) {
    const message = error instanceof Error ? error.message : "暂时没有连上登录服务。"
    return Response.json({ error: message }, { status: 502 })
  }
}
