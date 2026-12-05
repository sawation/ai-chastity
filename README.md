# 钥匙盒

这是一份本地试验，用来确认 Grok Premium 的每周额度能不能被独立软件用掉，并跑一个还不连接蓝牙的模拟锁盒。它不修改 `sawation/luna-control`。

## 能做什么

- 用 Grok 账号登录，发送一句固定测试：「Reply with exactly: pong」。登录令牌只留在本机 `data/sessions`，页面上看不到。
- 试验成功后，到 [grok.com/dashboard](https://grok.com/dashboard) 的 Usage 看每周额度有没有减少。被拒绝的请求不会扣这本账。
- 模拟锁盒可以设定 2 分钟到 14 天。到点之前打不开。紧急开锁立即生效，不询问 Grok。手动开锁 72 小时一次。把系统时间往前或往后拨，都不会缩短剩余时间。

Grok 在这一版里不能决定锁定时长，也不能开锁。

## 安卓安装包

`luna-control-arm64.apk` 是 Luna Control `4.0.0-dev.1`（versionCode 2002）的 arm64 正式包，对应提交 `cc7f26ae`，包含离线 N1 整卷。包名 `app.lunacontrol.luna_control`，只含 `arm64-v8a`，给小米 11 用。SHA256：

`9de69813ecf4e0f33585667f8d256faf33bae0bf6ba9ab29864166c38da58330`

工程里的正式包使用调试证书签名，这份也是。手机上如果已经装着以前的 Luna Control，直接覆盖会因签名不同被系统拒绝。先在应用里导出备份，再卸载旧包，然后安装这个文件。卸载会清掉手机上的本地记录。

`public/project-beta.apk` 是 ProjectBeta / betalocker `0.1.0` 的调试包，包名 `com.roulete.chastity.debug`。它和正式包可以同时安装。界面是简体中文。琉璃子 V4 是默认角色：核心人格每次都在，其他技能按话题加载。设置里可以改提示词和技能，导入导出，恢复默认，并配置处罚、奖励、规矩和 NovelAI。SHA256：

`08870a8f70c12f3c18d89549eeb9f235e4f1ef04ea0bbd560a5b1e914070c8ce`

## 本地运行

需要 Node.js 22。

```sh
npm install
npm test
npm run dev
```

开发服务地址是 http://127.0.0.1:3847 。
