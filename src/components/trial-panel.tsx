"use client"

import { useEffect, useState } from "react"
import { Button, buttonVariants } from "@/components/ui/button"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"

type Trial = {
  at: number
  httpStatus: number
  verdict: "accepted" | "rejected" | "transport_error"
  reply: string
  error: string
  billing: string
}

type GrokView = {
  phase: "signed_out" | "pending" | "signed_in"
  userCode: string | null
  verificationUri: string | null
  verificationUriComplete: string | null
  expiresAt: number | null
  intervalMs: number
  lastTest: Trial | null
  deviceCode?: string
}

const idle = "还没开始。点下面的按钮会先给出登录码。你在 Grok 里批准之后，这一页会自动发一条测试，并写明有没有连上、会不会计入额度。"

export function TrialPanel() {
  const [view, setView] = useState<GrokView | null>(null)
  const [deviceCode, setDeviceCode] = useState<string | null>(null)
  const [status, setStatus] = useState("正在读取页面。")
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    let cancelled = false
    void (async () => {
      try {
        const response = await fetch("/api/grok/test", { cache: "no-store" })
        const body = (await response.json()) as GrokView
        if (cancelled) return
        setView(body)
        setStatus(idle)
      } catch {
        if (!cancelled) setStatus("页面状态没有读到。可以直接开始试验。")
      }
    })()
    return () => {
      cancelled = true
    }
  }, [])

  useEffect(() => {
    if (view?.phase !== "pending" || !deviceCode) return
    let cancelled = false
    let timer = 0
    const wait = view.intervalMs || 5000
    const loop = async () => {
      try {
        const response = await fetch("/api/grok/poll", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ deviceCode }),
        })
        const body = (await response.json()) as { view?: GrokView | null; notice?: string | null; error?: string }
        if (cancelled) return
        if (body.notice || body.error) setStatus(body.notice || body.error || "")
        if (body.view?.phase === "signed_in") {
          setView(body.view)
          setDeviceCode(null)
          setStatus(body.view.lastTest ? "测试已经返回，结果在下面。" : "登录完成了，但测试没有返回结果。")
          return
        }
        if (body.view?.phase === "signed_out") {
          setView(body.view)
          setDeviceCode(null)
          return
        }
        timer = window.setTimeout(() => void loop(), wait)
      } catch {
        if (!cancelled) {
          setStatus("检查登录确认时没有连上这个网站。几秒后会再试。")
          timer = window.setTimeout(() => void loop(), wait)
        }
      }
    }
    timer = window.setTimeout(() => void loop(), wait)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [view?.phase, view?.userCode, view?.intervalMs, deviceCode])

  async function start() {
    setBusy(true)
    setStatus("正在向 Grok 申请登录码。")
    try {
      const response = await fetch("/api/grok/start", { method: "POST" })
      const body = (await response.json()) as GrokView & { error?: string }
      if (!response.ok) {
        setStatus(body.error || "登录没有开始。")
        return
      }
      setDeviceCode(body.deviceCode ?? null)
      setView(body)
      setStatus("登录码已经出来。打开确认页，用你的 Grok 账号批准。批准后留在这一页，测试会自己开始。")
    } catch {
      setStatus("申请登录码失败。这个网站没有连上 Grok 的登录服务。")
    } finally {
      setBusy(false)
    }
  }

  const trial = view?.lastTest
  const connection =
    trial?.verdict === "accepted"
      ? "已连上。Grok 接受了这条测试。"
      : trial?.verdict === "rejected"
        ? "登录之后，订阅通道拒绝了这条测试。"
        : trial?.verdict === "transport_error"
          ? "没有送到 Grok。"
          : ""
  const quota =
    trial?.verdict === "accepted"
      ? "被接受的这一次会计入每周额度。这一页读不到扣了多少，也读不到你还有没有重置券。"
      : trial?.verdict === "rejected"
        ? "被拒绝的调用不会从每周额度里扣。这一页也读不到重置券。"
        : trial?.verdict === "transport_error"
          ? "请求没有发生，不会扣额度。"
          : ""

  return (
    <div className="mx-auto flex w-full max-w-3xl flex-col gap-4 px-4 py-6">
      <Card>
        <CardHeader>
          <CardTitle>下载 Luna Control</CardTitle>
          <CardDescription>
            小米 11 用的 arm64 正式包，版本 4.0.0-dev.1。手机上如果已经装着旧包，先在应用里备份，卸载后再装。签名不同，不能直接覆盖。
          </CardDescription>
        </CardHeader>
        <CardContent>
          <a
            className={buttonVariants({ size: "lg" })}
            href="/luna-control-arm64.apk"
            download="luna-control-arm64.apk"
          >
            下载 APK
          </a>
        </CardContent>
      </Card>
      <Card>
        <CardHeader>
          <CardTitle>下载 betalocker</CardTitle>
          <CardDescription>
            这一版可以不绑定锁盒直接进入。设置里可以选择 Grok 订阅，证明照片可以在「佩戴照片」和「锁盒照片」之间切换。包名是 com.roulete.chastity.debug，会装在你现在的正式包旁边，不会盖掉旧数据。签名是这份工程自己的调试证书。
          </CardDescription>
        </CardHeader>
        <CardContent>
          <a
            className={buttonVariants({ size: "lg" })}
            href="/project-beta.apk"
            download="betalocker.apk"
          >
            下载 betalocker
          </a>
        </CardContent>
      </Card>
      <Card>
        <CardHeader>
          <CardTitle>用 Premium 订阅试一次</CardTitle>
          <CardDescription>
            只发送一句固定的测试，不发送锁定状态，也不能开锁。重置券不在这一页：grok.com 的 Settings → Usage 显示用量百分比和每周重置时间；Grok Bot 的重置券在设置里的 Usage & billing → Resets，没有券时那里是空的。
          </CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4">
          <p className="rounded-lg bg-muted p-4 text-sm" role="status">
            {status}
          </p>
          {view?.phase === "pending" && view.userCode ? (
            <div className="flex flex-col gap-3 rounded-lg border p-4">
              <p className="text-sm">在浏览器里打开下面的地址，用你的 Grok 账号确认这组码。</p>
              <p className="font-mono text-2xl tracking-widest">{view.userCode}</p>
              <a
                className="text-sm underline underline-offset-4"
                href={view.verificationUriComplete || view.verificationUri || "https://auth.x.ai"}
                target="_blank"
                rel="noreferrer"
              >
                打开确认页
              </a>
            </div>
          ) : (
            <Button type="button" size="lg" disabled={busy} onClick={() => void start()}>
              {busy ? "正在申请登录码" : trial ? "再试一次" : "开始试验"}
            </Button>
          )}
        </CardContent>
      </Card>
      {trial ? (
        <Card>
          <CardHeader>
            <CardTitle>试验结果</CardTitle>
            <CardDescription>{connection}</CardDescription>
          </CardHeader>
          <CardContent className="flex flex-col gap-2 text-sm">
            <p>{quota}</p>
            <p>HTTP {trial.httpStatus || "无响应"}</p>
            {trial.reply ? <p>回复：{trial.reply}</p> : null}
            {trial.error ? <p className="whitespace-pre-wrap">{trial.error}</p> : null}
            {trial.billing ? <p className="whitespace-pre-wrap text-muted-foreground">{trial.billing}</p> : null}
          </CardContent>
        </Card>
      ) : null}
    </div>
  )
}
