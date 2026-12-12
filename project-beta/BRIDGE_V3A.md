# Bridge 第三阶段 A · 独立数据库验收

打开调试版「设置 → Bridge 模拟同步 → V3A 离线 Room 自检」。不需要配对。这个入口创建随机命名的临时 Room 数据库，写入两条合成的学习／运动任务，直接调用现有任务结算规则和 DAO。测试成功或失败后都会清理临时数据库。现有模拟同步模式与旧工具合同独立运行。

## 现有业务边界

| 对象 | 源码路径与结论 |
| --- | --- |
| 倒计时 | `MainActivity.kt` 的 `CountdownCard` 读取 `AppState.lockedUntilMillis`，证明流程也会冻结或调整同一时间。与锁盒确认、钥匙和设备控制相连。项目没有可独立接入的纯软件挑战倒计时。 |
| 正式余额 | `AppState.betaTokens` 持久化到 Room 的 `app_meta.betaTokens`。`ShopScreen` 使用同一余额兑换时间变化，开奖和游戏入口也使用同一余额。调增、调减和任务奖分不能视为隔离的积分写入。 |
| 点数流水 | `AppStore.save` 从历史重建 `token_transactions`，保留最近 120 个可识别点数变动。旧表没有前后余额、外部操作 ID 与长期回执语义。 |
| 普通任务 | `DailyTask` / `MissionEntity` 持有标题、奖励、完成、奖励申领日期、校验、难度与来源。没有独立的任务说明、截止与一次性类别字段。首页和任务页调用同一 `toggleTask`。现有审核状态也参与跨日规则，未完成的已校验任务会增加锁定时间。 |
| 刷新与持久化 | `RouleteApp` 初始化时将 `AppStore.load` 结果放入 Compose 状态。首页、任务页与统计读取该状态，`LaunchedEffect(state)` 保存。保存会在事务中重写任务、历史及点数投影；当前没有独立的实时监听入口可以安全接收外部业务写入。房间库单个字段能写入也不表示 UI 会刷新或保护其不被旧快照覆盖。 |

正式倒计时、正式余额和正式任务没有 Bridge 查询或写入入口。前两者，以及正式的任务完成奖分或审核流程，需要真正独立于上述功能的业务边界。此版不复制出一套正式任务或积分系统。

## 离线合同与证据

- `BridgeV3aOfflineCheck.kt` 使用真实 `BetalockerDatabase`、`BetalockerDao`、`MissionEntity` 和原钱包／流水映射。执行前验证数据库文件路径，代码不打开 `BetalockerDatabase.get` 或正式存储。
- `TaskCompletion.kt` 是从旧页面提取的同一任务结算逻辑。默认仍用手机本地业务日期；测试可以提供固定日期和时间。临时库里的任务完成、+5、历史映射与待发回执在同一个 Room 事务内。跨日测试直接验证每日奖励规则，未调用与锁定关联的全局日结。
- `BridgeV3aFixture.kt` 仅接受 `bridge-v3a-fixture`，且任务必须来自固定合成目录。操作 ID 和幂等键共同绑定输入，写入需要合成的本地确认、有效期、预期版本。App 自检模拟本机确认，不鉴定实际运动或学习。临时操作在处理前可取消，已结算后只可查询原结果。24 小时上限仅用于该测试，不修改旧沙盒参数。
- `bridge-v3a-fixture-mcp.json` 是未注册、只读的离线输入输出合同，供后续评审和合成测试。本版的 App 自检直接调用本地函数，现有站点路由及 Worker 沿用原合同。 [MCP 工具配置](https://apps.extensions.modelcontextprotocol.io/api/interfaces/server-helpers.ToolConfig.html)
- JVM 测试在临时 SQLite 文件上覆盖回执丢失后重开、不同 ID 的同日去重、跨本地午夜、权限关闭、TTL、取消和事务回滚。Room Android 接线已编译，需真机点击上述入口验证。点数读取和任务读取在此入口只验证合成数据。没有测试正式账号、实体设备或用户数据库。
