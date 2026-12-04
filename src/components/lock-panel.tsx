"use client"

import { useEffect, useState } from "react"
import { Button } from "@/components/ui/button"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import { Label } from "@/components/ui/label"
import { formatDuration } from "@/lib/format"

const DURATIONS = [
  { label: "演示 2 分钟", ms: 2 * 60 * 1000 },
  { label: "1 小时", ms: 60 * 60 * 1000 },
  { label: "6 小时", ms: 6 * 60 * 60 * 1000 },
  { label: "1 天", ms: 24 * 60 * 60 * 1000 },
  { label: "3 天", ms: 3 * 24 * 60 * 60 * 1000 },
  { label: "7 天", ms: 7 * 24 * 60 * 60 * 1000 },
  { label: "14 天", ms: 14 * 24 * 60 * 60 * 1000 },
]

type LockEvent = { at: number; kind: string; detail: string }
type LockView = {
  phase: "open" | "locked" | "emergency_open"
  remainingMs: number
  cooldownRemainingMs: number
  canComplete: boolean
  canManual: boolean
  events: LockEvent[]
}

const PHASE = {
  open: "未锁定",
  locked: "锁定中",
  emergency_open: "已紧急打开",
}

export function LockPanel() {
  const [view, setView] = useState<LockView | null>(null)
  const [durationMs, setDurationMs] = useState(String(DURATIONS[3].ms))
  const [confirming, setConfirming] = useState(false)
  const [notice, setNotice] = useState("")
  const [busy, setBusy] = useState(false)

  async function send(action: string, extra?: { durationMs: number }) {
    setBusy(true)
    try {
      const response = await fetch("/api/lock", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ action, ...extra }),
      })
      const body = (await response.json()) as { view?: LockView; error?: string }
      if (body.view) setView(body.view)
      setNotice(body.error || "")
      return response.ok
    } finally {
      setBusy(false)
    }
  }

  useEffect(() => {
    let cancelled = false
    const pull = async () => {
      const response = await fetch("/api/lock", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ action: "tick" }),
      })
      const body = (await response.json()) as { view?: LockView }
      if (!cancelled && body.view) setView(body.view)
    }
    void pull()
    const timer = window.setInterval(() => void pull(), 1000)
    return () => {
      cancelled = true
      window.clearInterval(timer)
    }
  }, [])

  useEffect(() => {
    if (!confirming) return
    const timer = window.setTimeout(() => setConfirming(false), 8000)
    return () => window.clearTimeout(timer)
  }, [confirming])

  return (
    <div className="mx-auto flex w-full max-w-3xl flex-col gap-4 px-4 py-6">
      <Card>
        <CardHeader>
          <CardTitle>{view ? PHASE[view.phase] : "正在读取"}</CardTitle>
          <CardDescription>
            这是模拟锁盒。钥匙仍在你手里，没有蓝牙连接。计时只在这个页面开着时往前走；把系统时间往前拨或往后拨，都不会缩短剩余时间。Grok 不能打开它。
          </CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4">
          {view?.phase === "locked" ? (
            <p className="text-3xl font-semibold tabular-nums">{formatDuration(view.remainingMs)}</p>
          ) : (
            <p className="text-sm text-muted-foreground">盒子现在是开的。</p>
          )}
          {view?.phase !== "locked" ? (
            <div className="flex flex-col gap-2">
              <Label htmlFor="duration">锁定多久</Label>
              <select
                id="duration"
                className="h-10 rounded-lg border border-input bg-background px-3 text-sm"
                value={durationMs}
                onChange={(event) => setDurationMs(event.target.value)}
              >
                {DURATIONS.map((item) => (
                  <option key={item.ms} value={item.ms}>
                    {item.label}
                  </option>
                ))}
              </select>
              <Button
                type="button"
                size="lg"
                disabled={busy}
                onClick={() => void send("arm", { durationMs: Number(durationMs) })}
              >
                确认上锁
              </Button>
            </div>
          ) : (
            <div className="flex flex-col gap-2 sm:flex-row sm:flex-wrap">
              <Button type="button" size="lg" disabled={busy || !view.canComplete} onClick={() => void send("complete")}>
                到点开锁
              </Button>
              <Button
                type="button"
                size="lg"
                variant="outline"
                disabled={busy || !view.canManual}
                onClick={() => void send("manual")}
              >
                {view.canManual ? "手动开锁" : `手动开锁 ${formatDuration(view.cooldownRemainingMs)} 后`}
              </Button>
              <Button
                type="button"
                size="lg"
                variant="destructive"
                disabled={busy}
                onClick={() => {
                  if (!confirming) {
                    setConfirming(true)
                    setNotice("再点一次，模拟锁盒会立即打开。")
                    return
                  }
                  setConfirming(false)
                  void send("emergency")
                }}
              >
                {confirming ? "确认立即打开" : "紧急开锁"}
              </Button>
            </div>
          )}
          {notice ? <p className="text-sm">{notice}</p> : null}
        </CardContent>
      </Card>
      <Card>
        <CardHeader>
          <CardTitle>记录</CardTitle>
          <CardDescription>紧急开锁不进入 72 小时冷却。手动开锁用过一次后，72 小时内不能再用。</CardDescription>
        </CardHeader>
        <CardContent>
          {view && view.events.length > 0 ? (
            <ul className="flex flex-col gap-2 text-sm">
              {view.events.map((event) => (
                <li key={`${event.at}-${event.kind}`}>
                  <span className="text-muted-foreground">
                    {new Date(event.at).toLocaleString("zh-CN", { timeZone: "Asia/Shanghai", hour12: false })}
                  </span>{" "}
                  {event.detail}
                </li>
              ))}
            </ul>
          ) : (
            <p className="text-sm text-muted-foreground">还没有记录。</p>
          )}
        </CardContent>
      </Card>
    </div>
  )
}
