import Link from "next/link"

export function SiteHeader() {
  return (
    <header className="border-b border-border">
      <div className="mx-auto flex w-full max-w-3xl flex-col gap-3 px-4 py-4 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <p className="text-xs text-muted-foreground">本地试验，不连接 GitHub 仓库</p>
          <p className="text-base font-semibold">钥匙盒</p>
        </div>
        <nav className="flex gap-4 text-sm">
          <Link className="underline-offset-4 hover:underline" href="/">
            订阅试验
          </Link>
          <Link className="underline-offset-4 hover:underline" href="/lock">
            模拟锁盒
          </Link>
        </nav>
      </div>
    </header>
  )
}
