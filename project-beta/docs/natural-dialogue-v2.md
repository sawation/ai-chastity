# 自然对话引擎 V2

基线为 `fix/project-beta-siwc` 的 `6945351`，应用版本为 0.1.3。首轮完成审查与本地表达评价。本轮在 `3fa732f` 上继续实现自定义标签和本地表达库。

## 现有结构

Project Beta 是原生 Android 应用，使用 Kotlin 2.0.21、Jetpack Compose、Room 2.8.4 和 SQLite，最低 Android API 26，编译目标 API 35。构建使用 Gradle 8.10.2 和 Java 17。

- `MainActivity.kt` 中的聊天路由调用 `CompanionChatScreen`。`Companion.kt` 负责聊天输入处理、上下文构建和响应解析。模型接入沿用 Grok、ChatGPT 和 Gemini。
- `RurikoStore` 读取内置角色包和现有本地覆盖配置。`RurikoLogic` 加载核心人格、常驻表达规则、静态例句，并按关键词选择情境模块。已有聊天记忆的持久化和候选审核分别由 `ChatMemoryStore`、相关界面及 Room DAO 负责。
- `AppStore` 从 Room 加载聊天历史并续写新消息。界面窗口为最近 40 条，当前对话上下文为最近 12 条。聊天消息具有稳定标识，评价以回答标识为主键。
- 表达评价与回复生成隔离。评价只从聊天文字界面写入独立 DAO，提供商和模型标识在收到文本回复后记录，评价内容不出现在送往模型的上下文里。

## 公开参考项目

表中链接指向本轮现场下载查阅的提交。实现使用 Project Beta 现有技术栈独立编写。

| 项目 | 已核对的实现 | 许可证 |
| --- | --- | --- |
| MaiBot | `expression_learner.py` 按批整理来源消息并校验生成结果。表达选择器支持作用域、向量候选和候选不足时的回退。`reply_prompt.py` 单独渲染对话历史及本轮表达倾向。可借鉴学习与选择分离和候选数上限。 [学习](https://github.com/Mai-with-u/MaiBot/blob/8bcdd666dc6e490b41cadf0dd31532882bdea623/src/learners/expression_learner.py) · [选择](https://github.com/Mai-with-u/MaiBot/blob/8bcdd666dc6e490b41cadf0dd31532882bdea623/src/chat/replyer/maisaka_expression_selector.py) · [回复上下文](https://github.com/Mai-with-u/MaiBot/blob/8bcdd666dc6e490b41cadf0dd31532882bdea623/src/chat/replyer/reply_prompt.py) | [GPL-3.0](https://github.com/Mai-with-u/MaiBot/blob/8bcdd666dc6e490b41cadf0dd31532882bdea623/LICENSE) |
| Humanizer-ZH | 中文口语 Skill 用 S1–S3 区分私聊、公开评论和较正式交流，根据语域使用反面检查清单。可以借鉴按语域检测套路句和机械结构。 [中文口语 Skill](https://github.com/wangyuanchuan2022/humanizer-zh/blob/cad7c13d1247dd917dc6cc4a6b20cc1ec275663d/skills/humanizer-zh-chat/SKILL.md) | [MIT](https://github.com/wangyuanchuan2022/humanizer-zh/blob/cad7c13d1247dd917dc6cc4a6b20cc1ec275663d/LICENSE)。README 另列报刊例句权利归属。 |
| AI Friend | `EmotionalState` 分别建模当前状态、背景状态和基线，有惯性、有限事件队列与按真实经过时间衰减。 [情绪模型](https://github.com/OrinVoss/ai-friend/blob/a89aba181d17ac5b637c609e28bdaea7c0f5476b/models/personality.py) | [README 声明 MIT](https://github.com/OrinVoss/ai-friend/blob/a89aba181d17ac5b637c609e28bdaea7c0f5476b/README.md#license)，查阅的提交缺少独立许可证文件。 |
| Lingxi | `temporal/proactive.py` 将已知事项、近期话题、角色日志与重复检测结合使用，并实现未回复退避。`persona/self_context.py` 从角色卡压缩身份与表达调子。 [主题调度](https://github.com/SnowWarri0r/lingxi/blob/f8ccac180aeb86b3acd4410a0b84e25627a4f9cb/src/lingxi/temporal/proactive.py) · [角色背景](https://github.com/SnowWarri0r/lingxi/blob/f8ccac180aeb86b3acd4410a0b84e25627a4f9cb/src/lingxi/persona/self_context.py) | [AGPL-3.0-or-later，README 声明](https://github.com/SnowWarri0r/lingxi/blob/f8ccac180aeb86b3acd4410a0b84e25627a4f9cb/README.en.md#license)。 [许可证文件](https://github.com/SnowWarri0r/lingxi/blob/f8ccac180aeb86b3acd4410a0b84e25627a4f9cb/LICENSE) |
| Shikigami Protocol | 将核心锚点和演化文案分开，在异步生成后重读角色卡，防止覆盖并行编辑。更新写入版本记录，回滚恢复演化部分。 [人格演化](https://github.com/Shikigami-Lab/Shikigami-Protocol/blob/6ab3827472d653509b13b5be048aa90165fcc2e4/src/core/persona_evolution.py) | [AGPL-3.0](https://github.com/Shikigami-Lab/Shikigami-Protocol/blob/6ab3827472d653509b13b5be048aa90165fcc2e4/LICENSE) |
| Frankkie | 检查实际的完整及 Lite SillyTavern JSON 预设，两者有表达质量与对白模块。文档区分叙述和对白，通过不同人物用词及回避、转移话题等形成潜台词。 [预设](https://github.com/TaigaNoeru/Frankkie/blob/ee304b795fc24d0c8109e1fc78116ddd6035b602/presets/Frankkie-Lite.json) · [对白模块](https://github.com/TaigaNoeru/Frankkie/blob/ee304b795fc24d0c8109e1fc78116ddd6035b602/docs/modules.md) | 查阅的提交未找到许可证文件或 README 授权声明。 |

## 迁移与数据

Room 迁移 4 → 5 在 `chat_messages` 末尾增加两个可空文本列，并新建 `expression_feedback` 表。旧记录缺少原始提供商或模型元数据时对应字段留空。Gemini 的回退链未向聊天入口返回最终模型名称，本轮该字段留空。原有 1 → 4 迁移仍会先逐版本运行。迁移在 Room 的事务中执行。升级后回退代码应继续携带兼容的数据库结构，因为旧 APK 无法直接降级读取 v5 数据。

每条评价存原问答、人格 ID、可选的前一轮文字摘录、可用的模型标识、星级、赞踩、两组标签、评语、片段坐标、改写以及创建和修改时间。摘录须用户主动勾选，双方各至多 600 个 UTF-16 代码单元。照片、事件行和不能与用户消息配对的记录没有评价入口。权重、使用次数和启用状态预留给后续管理。撤销在本地删除整条评价，原始聊天行独立保存。评价沿用现有数据库的 Android 备份设置，设备开启系统备份时可能包含评价记录。

正反样本在读取评价后按当前值计算。未经明确高分或点赞，整条原回复不会自动成为正向样本。低分、负向证据或改写会挡住整条原回复，混合评价使用明确选定的正负片段。改写是独立纠正对，评语与标签作为评价数据保存。

## 本轮使用方式

打开「聊天」，在成对的 AI 文字回复下选择「评价表达」。星级、赞踩、标签、文字和改写均为选填。展开标签组可多选。长按只读的原回复以选择文本，点击「标为正面片段」或「标为负面片段」。面板会预览由当前评价形成的样本数。点击「保存评价」后，可从同一条消息的「编辑表达评价」重开，编辑或确认撤销。历史里缺少用户发言的回复、带照片的回复及独立事件没有该按钮。

## 首轮验证

- `testDebugUnitTest` 通过 32 个 JVM 测试，新增 5 个覆盖低分与整段选择、混合片段、改写、边界验证和旧消息识别的用例。原有 SIWC、积分上限和记忆建议测试也通过。
- 在 SQLite 中执行源码的 4 → 5 迁移，核对合成聊天、重要记忆、摘要与待审核建议。迁移后的两张表列定义与 Room 生成的 v5 定义一致。
- `assembleDebug` 成功。签名校验通过，包名为 `com.roulete.chastity.debug`，版本为 0.1.3（versionCode 4）。调试包可与正式版独立安装。

## 本轮表达库

- 聊天页右上方「表达库」提供评价搜索、正面/负面/改写筛选、编辑、停用、权重调整和确认删除。权重范围 0–3，增减步长 0.25。权重为 0 或停用的评价不参与检索和偏好提炼。评价面板与标签页都可新增标签，每种倾向最多 24 个。移除自定义标签会停止提供该标签，历史评价保留原有标签。
- Room 5 → 6 新增自定义标签和偏好审批两张表，保留已有评价、聊天、记忆和待审核建议。应用版本仍为 0.1.3，升级数据库后须保留兼容 v6 的应用代码。删除或重置仅作用于表达库，重置前需确认。JSON 由系统文件选择器读写，单个文件限 4 MiB 和 2,000 条评价。备份包含评价、自定义标签、原问答及已选择保存的前文。导入先验证，再原子合并，现有消息的评价优先。偏好审批留在原设备，可在导入后根据评价重新审核。
- 普通闲聊的偏好建议仅依据固定内置标签归纳，至少需要三条不同的启用评价。界面可查看来源，确认、忽略或撤销决定。支持比例以当前启用且权重大于零的同一人格评价为分母。审批保存决定、依据标识、计数、版本号和时间。
- 「检索诊断」按当前查询与原问题、已选前文及标签进行本地匹配。中文使用相邻字对，其他文字按词切分。结果按匹配程度、权重和时效排序，为正面、负面及改写分开选样。相同文本的正负候选冲突时排除整条正面候选，自带数量、字符预算及去重。试查最多返回 6 个样本和 1,200 个 UTF-16 代码单元，显示可用、命中、候选和返回数，未增加生成用量。评价、改写、导入内容及偏好审批均留在表达库内，当前没有模型调用入口。
- 可在评价编辑器手写理想回复并与原回复对照。自动生成多候选、择一回写仍需独立的普通文字生成入口。现有聊天接入同时承担动作判定，本轮候选生成保持未启用。

## 本轮验证

- `:app:testDebugUnitTest` 通过 36 个 JVM 测试。新增用例覆盖自定义标签、JSON 往返与无效输入、正负与改写检索、停用/权重、预算及审批门槛。
- 使用合成数据执行 5 → 6 迁移。新表的列定义与主键符合 Room 生成的 v6 定义，旧评价、聊天、记忆和待审建议可读。重置 SQL 只清空表达库的三张表。
- `:app:assembleDebug` 成功。沿用上轮的 Android 12 调试安装路径做了限时复验，模拟器启动检查因可用磁盘空间不足而退出，尚未完成安装与界面交互实测。

## 后续阶段

| 阶段 | 状态和验收内容 |
| --- | --- |
| 1 · 审查 | 已核对实际应用入口、数据库路径、现有角色路由和六个参考项目。 |
| 2 · 表达评价 | 已实现本地表达评价、片段、改写、复编、撤销和自定义标签。待补场景与情绪快照、独立候选生成及版本偏好。 |
| 3 · 表达学习库 | 已实现基础统计、样本管理、规则审批、备份与重置、本地检索试查。待补高级趋势、模型与场景统计、偏好编辑及历史版本查询、检索效果评估。 |
| 4 · 对话策略 | 下一轮断点为独立普通文字入口、场景识别、中文表达检查、上下文预算及 V1/V2 对比。在独立入口验收后接入结构化偏好和受限样本。 |
| 5 · 角色状态 | 待实现可衰减的临时情绪、可编辑成长人格、版本记录、冻结和回滚。主动消息保留在本次授权范围之外。 |
| 6 · 验收 | 待补齐完整对话基准、模型切换、表达重复、提示词成本与性能测量，以及真机验证。 |
