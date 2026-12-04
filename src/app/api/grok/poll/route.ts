import { pollDeviceLogin, runSubscriptionTrial, type TrialResult } from "@/lib/grok/client"

const signedOut = {
  phase: "signed_out" as const,
  userCode: null,
  verificationUri: null,
  verificationUriComplete: null,
  expiresAt: null,
  intervalMs: 5000,
  lastTest: null as TrialResult | null,
}

export async function POST(request: Request) {
  let deviceCode = ""
  try {
    const body = (await request.json()) as { deviceCode?: unknown }
    if (typeof body.deviceCode === "string") deviceCode = body.deviceCode.trim()
  } catch {
    deviceCode = ""
  }
  if (!deviceCode || deviceCode.length > 512) {
    return Response.json({ view: signedOut, notice: "没有正在进行的登录。" }, { status: 400 })
  }

  try {
    const polled = await pollDeviceLogin(deviceCode)
    if (polled.kind === "pending" || polled.kind === "slow_down") {
      return Response.json({ view: null, notice: null })
    }
    if (polled.kind === "denied") {
      return Response.json({ view: signedOut, notice: "这次登录被拒绝了。" })
    }
    if (polled.kind === "expired") {
      return Response.json({ view: signedOut, notice: "这组登录码已过期。再点一次开始试验。" })
    }
    if (polled.kind === "error") {
      const notice = /unknown device code|invalid_grant/i.test(polled.message)
        ? "这组登录码无效。再点一次开始试验。"
        : polled.message
      return Response.json({ view: signedOut, notice })
    }
    const trial = await runSubscriptionTrial(polled.tokens.access)
    return Response.json({
      view: { ...signedOut, phase: "signed_in", lastTest: trial },
      notice: null,
    })
  } catch (error) {
    const message = error instanceof Error ? error.message : "暂时没有连上登录服务。"
    return Response.json({ view: signedOut, error: message }, { status: 502 })
  }
}
