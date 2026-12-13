# Bridge 19 · 普通任务完成与本机分类

## 独立沙盒升级顺序

在已有构建 18 沙盒中先替换 task-drafts.mjs、task-drafts-mcp.mjs，沿用原双认证、设备、D1 绑定与全部迁移。不需要新 SQL 或新工具。只在隔离测试副本运行 node --test *.test.mjs。验证旧版领取与回执、同毫秒重领、缺项拒绝、丢回执响应后的脱敏重试，再启用新版手机。未更新的旧 Worker 会拒绝带新字段的请求，手机不会降级重试。

- 原 claim 在具备完成能力和本地收件箱时增加 completion_protocol=2。Worker 在同一数据库批内先读取该设备未过期且已领取的完成请求 ID，再执行原领取和查询。只给声明此协议的完成请求返回布尔值 recovered_claim。旧客户端仍得到原字段。
- 仅在用户明确申报完成后提交带 task_ref 与 expected_task_revision 的请求。单项不指定目标仍须本人选择。批量为 1 至 8 个不同引用。逐项业务失败与其它合格项目分别处理，存储故障整批回滚。批次外层 applied 表示已处理，实际结果看 batch_report.batch。单项看 completion_report。completed 表示本次是否完成并结算。失败的 earned_points 为 0，revision 为可见的实际版本，受保护或不存在的目标为 null。成功含 ledger_id。拒绝和整批过期只回传操作状态。
- 失败原因包括 review_required（当前业务日未审核通过）、reward_invalid（难度奖励不匹配）、already_completed（已完成或已领）、cycle_changed（跨日旧请求或时钟异常）、stale_revision（版本或状态变化）、task_unavailable（不可用）。名称 title 只在持续的自动任务读取授权可核实且版本一致时按需附上。只有一次读取、每次确认、暂停或已撤销时均不附带。持久回执不存名称。对重试只兼容名称省略差异，拒绝两个不同名称或不同奖励，首次记录不变。
- 已等待确认的旧请求不会因升级自动批准。无依据的旧领取标为待核对，不再结算。自动发送已有成功回执前核对原操作、子回执、设备、时间和原生积分流水。未取得证据时请勿用新操作重复请求。只凭远端 processing 或超时无法断言手机是否已结算。

## Android 事实与范围

BridgeBusiness.automaticEvidence 原先对所有完成目标使用每日、每版本、每授权的本地证据，并以 all 阻断整批。现在版本明确的完成申报沿用原生审核状态与奖励档，BridgeSoftwareSettlementWriter 和 BridgeBatch 使用同一 toggleTask 和事务。验收说明是自由文本，模型中没有从该文字自动判断完成与否的字段。客户端不分析文字、不代为核准草稿、不生成任何验收证据。草稿审核仍单独核实。

BridgePermissionPanel 原先打开即重置为每次确认和仅本次，且历史请求 Revoked 与新授权并列。重新保存会更换授权标识，旧收件记录可失效。现在当前态与编辑草稿分开，历史请求不决定当前状态。直到撤销只说明期限。自动执行还要求完成授权选择范围内自动、同步有效、配对未失效、没有暂停且请求不早于授权。系统调度不保证实时。

原生任务页旧入口直接写 bridgeCategory，且受共享资格限制。构建 19 的本机分类覆盖全部任务来源，不参与共享资格、审核、版本、完成或上传。TaskLabelStore 在 noBackupFilesDir 原子替换一份分类与引用，按任务主键和业务日期区分每日实例，一次性实例不按日重置。旧库没有区分手工分类和创建默认值，首次读取保留显式一次性分类，周期任务沿用原业务分类作初始模板。当前实例优先，模板其次，之后为原有默认或自动识别。设为未分类会覆盖继承，恢复继承会移除实例覆盖。删除自定义分类将所有对应引用改为未分类，保留任务。清除应用数据或卸载会丢失本机分类。

Room 保持版本 20。每日任务在前台首次恢复前沿用软件版原生跨日规则作投影，不新建共享行，过日未达标的任务不会被当成已审核。首次打开应用保留当天已入账的普通任务。验证入口见 BridgeV3aReleaseWireTest、BridgeAccessTest、BridgeSoftwareSettlementTest、TaskLabelsTest 和 tools/verify_bridge_draft_migration.py。测试使用合成数据，不能替代真机、MIUI 和线上站点验收。
