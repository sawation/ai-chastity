"use client"

import { useCallback, useEffect, useState } from "react"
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
}

export function TrialPanel() {
  const [view, setView] = useState<GrokView | null>(null)
  const [notice, setNotice] = useState("")
  const [busy, setBusy] = useState(false)

  const apply = useCallback((next: GrokView, message = "") => {
    setView(next)
    if (message) setNotice(message)
  }, [])

  useEffect(() => {
    let cancelled = false
    void (async () => {
      const response = await fetch("/api/grok/test", { cache: "no-store" })
      const body = (await response.json()) as GrokView
      if (!cancelled) setView(body)
    })()
    return () => {
      cancelled = true
    }
  }, [])

  useEffect(() => {
    if (view?.phase !== "pending") return
    let cancelled = false
    let timer = 0
    const wait = view.intervalMs || 5000
    const loop = async () => {
      const response = await fetch("/api/grok/poll", { method: "POST" })
      const body = (await response.json()) as { view?: GrokView; notice?: string | null; error?: string }
      if (cancelled) return
      if (body.view) setView(body.view)
      if (body.notice || body.error) setNotice(body.notice || body.error || "")
      if (!body.view || body.view.phase === "pending") {
        timer = window.setTimeout(() => void loop(), body.view?.intervalMs || wait)
      }
    }
    timer = window.setTimeout(() => void loop(), wait)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [view?.phase, view?.userCode, view?.intervalMs])

  async function start() {
    setBusy(true)
    setNotice("")
    try {
      const response = await fetch("/api/grok/start", { method: "POST" })
      const body = (await response.json()) as GrokView & { error?: string }
      if (!response.ok) {
        setNotice(body.error || "登录没有开始。")
        return
      }
      setView(body)
    } finally {
      setBusy(false)
    }
  }

  async function sendTrial() {
    setBusy(true)
    setNotice("")
    try {
      const response = await fetch("/api/grok/test", { method: "POST" })
      const body = (await response.json()) as { view?: GrokView; error?: string }
      if (body.view) apply(body.view, body.error || "")
      else setNotice(body.error || "试验没有完成。")
    } finally {
      setBusy(false)
    }
  }

  async function logout() {
    setBusy(true)
    const response = await fetch("/api/grok/logout", { method: "POST" })
    setView((await response.json()) as GrokView)
    setNotice("登录已从这台机器上清除。")
    setBusy(false)
  }

  const trial = view?.lastTest
  const verdict =
    trial?.verdict === "accepted"
      ? "请求被接受了。打开 grok.com/dashboard 的 Usage，看每周额度有没有减少。这个页面读不到那本账的官方结余。"
      : trial?.verdict === "rejected"
        ? "订阅通道拒绝了这次请求。被拒绝的调用不会从每周额度里扣。"
        : trial?.verdict === "transport_error"
          ? "请求没有送到 Grok。"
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
          <CardTitle>用 Premium 订阅试一次</CardTitle>
          <CardDescription>
            这一步用你自己的 Grok 账号走官方客户端同一条登录。软件没有单独登记过，所以同意页上不会写着这个应用的名字。只发送一句固定的测试，不发送锁定状态，也不能开锁。
          </CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4">
          {view === null ? <p className="text-sm text-muted-foreground">正在读取本机登录状态。</p> : null}
          {view?.phase === "signed_out" ? (
            <Button type="button" size="lg" disabled={busy} onClick={() => void start()}>
              开始登录
            </Button>
          ) : null}
          {view?.phase === "pending" && view.userCode ? (
            <div className="flex flex-col gap-3 rounded-lg bg-muted p-4">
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
              <p className="text-sm text-muted-foreground">等待确认。这一页会自己检查。</p>
            </div>
          ) : null}
          {view?.phase === "signed_in" ? (
            <div className="flex flex-col gap-3 sm:flex-row">
              {trial?.verdict === "accepted" ? null : (
                <Button type="button" size="lg" disabled={busy} onClick={() => void sendTrial()}>
                  发送一次测试
                </Button>
              )}
              <Button type="button" size="lg" variant="outline" disabled={busy} onClick={() => void logout()}>
                清除登录
              </Button>
            </div>
          ) : null}
          {notice ? <p className="text-sm">{notice}</p> : null}
        </CardContent>
      </Card>
      {trial ? (
        <Card>
          <CardHeader>
            <CardTitle>试验结果</CardTitle>
            <CardDescription>{verdict}</CardDescription>
          </CardHeader>
          <CardContent className="flex flex-col gap-2 text-sm">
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
