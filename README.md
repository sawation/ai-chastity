# 钥匙盒

这是一份本地试验，用来确认 Grok Premium 的每周额度能不能被独立软件用掉，并跑一个还不连接蓝牙的模拟锁盒。它不修改 `sawation/luna-control`。

## 能做什么

- 用 Grok 账号登录，发送一句固定测试：「Reply with exactly: pong」。登录令牌只留在本机 `data/sessions`，页面上看不到。
- 试验成功后，到 [grok.com/dashboard](https://grok.com/dashboard) 的 Usage 看每周额度有没有减少。被拒绝的请求不会扣这本账。
- 模拟锁盒可以设定 2 分钟到 14 天。到点之前打不开。紧急开锁立即生效，不询问 Grok。手动开锁 72 小时一次。把系统时间往前或往后拨，都不会缩短剩余时间。

Grok 在这一版里不能决定锁定时长，也不能开锁。

## 本地运行

需要 Node.js 22。

```sh
npm install
npm test
npm run dev
```

开发服务地址是 http://127.0.0.1:3847 。
