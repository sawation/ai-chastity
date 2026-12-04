import { requestDeviceLogin } from "@/lib/grok/client"
import { allowedVerificationUrl } from "@/lib/store"

export async function POST() {
  try {
    const device = await requestDeviceLogin()
    return Response.json({
      phase: "pending",
      userCode: device.userCode,
      verificationUri: allowedVerificationUrl(device.verificationUri),
      verificationUriComplete: allowedVerificationUrl(device.verificationUriComplete),
      expiresAt: device.expiresAt,
      intervalMs: device.intervalMs,
      lastTest: null,
      deviceCode: device.deviceCode,
    })
  } catch (error) {
    const message = error instanceof Error ? error.message : "无法开始登录。"
    return Response.json({ error: message }, { status: 502 })
  }
}
