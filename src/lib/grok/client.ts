// Public OAuth client id published by the Grok CLI. It is not a secret.
const CLIENT_ID = "b1a00492-073a-47ea-816f-4c329264a828"
const SCOPE = "openid profile email offline_access grok-cli:access api:access"
const DEVICE_URL = "https://auth.x.ai/oauth2/device/code"
const TOKEN_URL = "https://auth.x.ai/oauth2/token"
const PROXY_ORIGIN = "https://cli-chat-proxy.grok.com/v1"
const DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"
const FALLBACK_VERSION = "1.0.100"

export type DeviceLogin = {
  deviceCode: string
  userCode: string
  verificationUri: string
  verificationUriComplete?: string
  intervalMs: number
  expiresAt: number
}

export type GrokTokens = {
  access: string
  refresh: string
  expiresAt: number
}

export type DevicePoll =
  | { kind: "pending" }
  | { kind: "slow_down" }
  | { kind: "tokens"; tokens: GrokTokens }
  | { kind: "denied" }
  | { kind: "expired" }
  | { kind: "error"; status: number; message: string }

export type TrialResult = {
  at: number
  httpStatus: number
  verdict: "accepted" | "rejected" | "transport_error"
  reply: string
  error: string
  billing: string
}

let versionCache: { value: string; at: number } | null = null

function formHeaders(): HeadersInit {
  return {
    "Content-Type": "application/x-www-form-urlencoded",
    Accept: "application/json",
  }
}

function clip(value: string, max: number): string {
  const cleaned = value.replace(/bearer\s+[a-z0-9._~+/-]+=*/gi, "bearer [redacted]")
  return cleaned.length > max ? `${cleaned.slice(0, max)}…` : cleaned
}

export async function grokClientVersion(): Promise<string> {
  if (versionCache && Date.now() - versionCache.at < 60 * 60 * 1000) return versionCache.value
  try {
    const response = await fetch("https://x.ai/cli/stable", { cache: "no-store" })
    const text = (await response.text()).trim()
    if (/^\d+\.\d+\.\d+$/.test(text)) {
      versionCache = { value: text, at: Date.now() }
      return text
    }
  } catch {
    // The pinned fallback is the last version observed from the same endpoint.
  }
  return FALLBACK_VERSION
}

export async function requestDeviceLogin(): Promise<DeviceLogin> {
  const body = new URLSearchParams({
    client_id: CLIENT_ID,
    scope: SCOPE,
    referrer: "luna-local",
  })
  let response = await fetch(DEVICE_URL, { method: "POST", headers: formHeaders(), body, cache: "no-store" })
  if (!response.ok) {
    body.delete("referrer")
    response = await fetch(DEVICE_URL, { method: "POST", headers: formHeaders(), body, cache: "no-store" })
  }
  const text = await response.text()
  if (!response.ok) {
    throw new Error(`登录服务返回 ${response.status}：${clip(text, 240)}`)
  }
  const json = JSON.parse(text) as {
    device_code?: string
    user_code?: string
    verification_uri?: string
    verification_uri_complete?: string
    expires_in?: number
    interval?: number
  }
  if (!json.device_code || !json.user_code || !json.verification_uri) {
    throw new Error("登录服务没有返回可用的设备码。")
  }
  const intervalSeconds = Number(json.interval)
  const expiresSeconds = Number(json.expires_in)
  return {
    deviceCode: json.device_code,
    userCode: json.user_code,
    verificationUri: json.verification_uri,
    verificationUriComplete: json.verification_uri_complete,
    intervalMs: Number.isFinite(intervalSeconds) && intervalSeconds > 0 ? intervalSeconds * 1000 : 5000,
    expiresAt: Date.now() + (Number.isFinite(expiresSeconds) && expiresSeconds > 0 ? expiresSeconds * 1000 : 5 * 60 * 1000),
  }
}

export async function pollDeviceLogin(deviceCode: string): Promise<DevicePoll> {
  const response = await fetch(TOKEN_URL, {
    method: "POST",
    headers: formHeaders(),
    body: new URLSearchParams({
      grant_type: DEVICE_GRANT,
      client_id: CLIENT_ID,
      device_code: deviceCode,
    }),
    cache: "no-store",
  })
  const text = await response.text()
  if (response.ok) {
    const json = JSON.parse(text) as { access_token?: string; refresh_token?: string; expires_in?: number }
    if (!json.access_token || !json.refresh_token) {
      return { kind: "error", status: response.status, message: "登录成功响应里缺少令牌。" }
    }
    const expiresSeconds = Number(json.expires_in)
    return {
      kind: "tokens",
      tokens: {
        access: json.access_token,
        refresh: json.refresh_token,
        expiresAt: Date.now() + (Number.isFinite(expiresSeconds) && expiresSeconds > 0 ? expiresSeconds * 1000 : 3600 * 1000),
      },
    }
  }
  let error = ""
  try {
    error = String((JSON.parse(text) as { error?: string }).error ?? "")
  } catch {
    error = ""
  }
  if (error === "authorization_pending") return { kind: "pending" }
  if (error === "slow_down") return { kind: "slow_down" }
  if (error === "access_denied" || error === "authorization_denied") return { kind: "denied" }
  if (error === "expired_token") return { kind: "expired" }
  return { kind: "error", status: response.status, message: clip(text, 240) || `令牌交换失败（${response.status}）` }
}

export async function refreshTokens(refresh: string): Promise<GrokTokens> {
  const response = await fetch(TOKEN_URL, {
    method: "POST",
    headers: formHeaders(),
    body: new URLSearchParams({
      grant_type: "refresh_token",
      refresh_token: refresh,
      client_id: CLIENT_ID,
    }),
    cache: "no-store",
  })
  const text = await response.text()
  if (!response.ok) throw new Error(`刷新登录失败（${response.status}）`)
  const json = JSON.parse(text) as { access_token?: string; refresh_token?: string; expires_in?: number }
  if (!json.access_token) throw new Error("刷新登录没有返回访问令牌。")
  const expiresSeconds = Number(json.expires_in)
  return {
    access: json.access_token,
    refresh: json.refresh_token || refresh,
    expiresAt: Date.now() + (Number.isFinite(expiresSeconds) && expiresSeconds > 0 ? expiresSeconds * 1000 : 3600 * 1000),
  }
}

function proxyHeaders(access: string, version: string, accept: string): HeadersInit {
  return {
    Authorization: `Bearer ${access}`,
    "X-XAI-Token-Auth": "xai-grok-cli",
    "x-grok-client-identifier": "grok-shell",
    "x-grok-client-version": version,
    Accept: accept,
    "Content-Type": "application/json",
    "User-Agent": `grok-shell/${version}`,
  }
}

function extractReply(body: unknown): string {
  if (!body || typeof body !== "object") return ""
  const record = body as Record<string, unknown>
  if (typeof record.output_text === "string") return record.output_text
  if (Array.isArray(record.output)) {
    const texts: string[] = []
    for (const item of record.output) {
      if (!item || typeof item !== "object") continue
      const content = (item as { content?: unknown }).content
      if (!Array.isArray(content)) continue
      for (const part of content) {
        if (part && typeof part === "object" && typeof (part as { text?: unknown }).text === "string") {
          texts.push((part as { text: string }).text)
        }
      }
    }
    if (texts.length > 0) return texts.join("")
  }
  if (Array.isArray(record.choices)) {
    const choice = record.choices[0] as { message?: { content?: unknown } } | undefined
    if (typeof choice?.message?.content === "string") return choice.message.content
  }
  return ""
}

function summarizeBilling(status: number, text: string): string {
  if (!text) return `额度接口返回 ${status}，没有正文。`
  let body: unknown
  try {
    body = JSON.parse(text)
  } catch {
    return `额度接口返回 ${status}：${clip(text, 180)}`
  }
  const lines: string[] = []
  const interesting = ["tier", "plan", "subscription", "status", "remaining", "used", "limit", "credit", "balance", "reset", "quota", "weekly"]
  const walk = (value: unknown, prefix: string, depth: number) => {
    if (depth > 3 || lines.length >= 8 || !value || typeof value !== "object" || Array.isArray(value)) return
    for (const [key, child] of Object.entries(value as Record<string, unknown>)) {
      const path = prefix ? `${prefix}.${key}` : key
      const keyLooksUseful = interesting.some((part) => key.toLowerCase().includes(part))
      if (
        keyLooksUseful &&
        (typeof child === "number" ||
          typeof child === "boolean" ||
          (typeof child === "string" && child.length < 80 && !/eyJ|token/i.test(child)))
      ) {
        lines.push(`${path}: ${String(child)}`)
      } else if (child && typeof child === "object") {
        walk(child, path, depth + 1)
      }
    }
  }
  walk(body, "", 0)
  if (lines.length > 0) return lines.join("\n")
  const keys = Object.keys(body as Record<string, unknown>).slice(0, 8)
  return keys.length > 0
    ? `额度接口返回 ${status}，字段是 ${keys.join("、")}。其中没有直接写出剩余每周额度。`
    : `额度接口返回 ${status}，没有可读字段。`
}

async function postModel(access: string, version: string, model: string): Promise<{ status: number; text: string }> {
  const response = await fetch(`${PROXY_ORIGIN}/responses`, {
    method: "POST",
    headers: proxyHeaders(access, version, "application/json"),
    body: JSON.stringify({
      model,
      input: "Reply with exactly: pong",
      stream: false,
    }),
    cache: "no-store",
  })
  return { status: response.status, text: await response.text() }
}

export async function runSubscriptionTrial(access: string): Promise<TrialResult> {
  const at = Date.now()
  const version = await grokClientVersion()
  let status = 0
  let text = ""
  try {
    const first = await postModel(access, version, "grok-4.7")
    status = first.status
    text = first.text
    if (status === 404 || /model/i.test(text)) {
      const second = await postModel(access, version, "grok-4.5")
      if (second.status !== 404) {
        status = second.status
        text = second.text
      }
    }
  } catch (error) {
    return {
      at,
      httpStatus: 0,
      verdict: "transport_error",
      reply: "",
      error: error instanceof Error ? error.message : "网络请求失败",
      billing: "",
    }
  }

  let reply = ""
  let error = ""
  try {
    const json = JSON.parse(text) as unknown
    reply = clip(extractReply(json), 200)
    if (!reply && status >= 400) error = clip(text, 400)
  } catch {
    if (status >= 400) error = clip(text, 400)
    else reply = clip(text, 200)
  }

  let billing = ""
  try {
    const billingResponse = await fetch(`${PROXY_ORIGIN}/billing?format=credits`, {
      headers: proxyHeaders(access, version, "application/json"),
      cache: "no-store",
    })
    billing = summarizeBilling(billingResponse.status, await billingResponse.text())
  } catch (billingError) {
    billing = billingError instanceof Error ? billingError.message : "额度接口没有连上。"
  }

  return {
    at,
    httpStatus: status,
    verdict: status >= 200 && status < 300 ? "accepted" : "rejected",
    reply,
    error,
    billing,
  }
}
