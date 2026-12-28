# Whale Assistant（鲸鱼助手）

[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![arm64-v8a](https://img.shields.io/badge/ABI-arm64--v8a-3DDC84?logo=arm&logoColor=white)](https://developer.android.com/ndk/guides/abis)
[![Kotlin](https://img.shields.io/badge/Kotlin-Android-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Python 3.11 Embedded](https://img.shields.io/badge/Python-3.11%20Embedded-3776AB?logo=python&logoColor=white)](https://chaquo.com/chaquopy/)
[![Version](https://img.shields.io/badge/Version-1.2.0-0ea5e9)](https://github.com/Kotabo-Zhao/whale-assistant/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

**小鲸是 Android 上的个人助手。** 打开就能输入。试试「半小时后提醒我取件」「把买牛奶加到我的待办清单」或「在阅读器里找目录」。能在本机处理的请求会先显示预览，点一下即可保存或打开，也可以改为对话。

- **对话** 显示最近的安排。提醒、随手记和待办无需先配置模型。连接支持工具调用的模型后，也可以直接说出目标。比如「看看我明天有哪些提醒，把取件那条改到下午三点」。小鲸可以先查原提醒，再改时间，回执可直接打开原记录。
- **整理要点** 在首页为近期安排匹配本地资料，点一下就能结合笔记、已确认的偏好和未完成待办准备简报。打开「查看依据」可以核对原文。记忆更正需要确认时，旧偏好会保留到你确认更新。
- **主动跟进** 开启后，小鲸会根据近期对话和新增资料判断是否有值得提醒的进展。它会参考相关偏好，避开重复问题，遵守免打扰设置。使用远程模型时，必要的相关摘录会发给所选服务。
- **安排** 把提醒和待办放在一起。点通知可以回到原来的那件事，普通提醒还可以推迟 10 分钟。系统通知需要在 Android 中开启。
- **工具** 提供随行控屏、后台任务、记忆资料和文件。后台任务可以随时补充要求或停止。找按钮时只标位置，要点按时再明确指定。详见[使用说明与 Freefall 移植](docs/FREEFALL_ANDROID.md)。
- **我的** 可以连接模型、切换外观，分别管理自动调用工具、记忆与主动提醒。新安装默认使用极简主题，已有选择会保留。
- [页面与返回规则](docs/UI_REBUILD.md) · [技术架构](docs/ARCHITECTURE.md) · [覆盖安装](android/README.md#签名策略覆盖安装一致性) · [鲸鱼娘美术署名与使用限制](community/whale-art/NOTICE.md)

<p align="center"><img src="docs/personal/chat-1.1.png" alt="小鲸首页显示下一项待办" width="228" /> &nbsp; <img src="docs/personal/reminder-1.1.png" alt="在对话输入框核对提醒时间" width="228" /> &nbsp; <img src="docs/personal/todos-1.1.png" alt="在待办列表直接勾选或安排提醒" width="228" /></p>

| 项目 | 说明 |
| :--- | :--- |
| 应用版本 | `1.2.0`（本地版本码 10276，每日构建递增，升级前请核对包名、签名和版本码） |
| 应用包名 | `io.deepseekharness.mobile` |
| 最低系统 | Android 8.0（API 26）及以上，`arm64-v8a` |
| 核心引擎 | Kotlin 原生 SSE 流式引擎 + `WhaleHarnessCore` / `WhaleHarnessGuards` + 内嵌 CPython 3.11（PTC）+ 角色化 3+1 并发 Worker 池 |
| 原生工具 | 129 项进程内原生工具（21 项常驻 + 意图排序按需搜索）+ 自造工具引擎 + 标准 `SKILL.md` + 远程 MCP 客户端（工具 + 资源） |
| 多 Agent 协作 | 5 职阶角色分工（军师 / 学者 / 工匠 / 圣骑 / 冒险者）+ 共享黑板（`whale_worker_board`，兼容 `put/write`、`get/read`）+ 5 角色 × 4 主题专属动画 HUD |
| 界面主题 | `simple`（极简）/ `cute`（洛托姆水系图鉴）/ `phantom`（P5 怪盗红黑波普）/ `pixel`（16-Bit 像素幻想舞台 + 原生 Pixel Light/Dark 主题） |
| 记忆与资料库 | **L1 核心记忆 + L2 知识资料库**分层架构 + `UnifiedRecallEngine` 多词拆解并行检索（SQLite WAL + 写时结构化分类 + L1/L2 双层薄地图 + 可选云端向量 RRF 融合） |
| 语音引擎 | 界面精简为纯语音识别（STT）输入，调用 Android 原生 `SpeechRecognizer`，联网情况由所选识别服务决定；底层语音引擎保留本地 TTS 与可选硅基流动云端升级能力 |
| 覆盖升级 | 使用相同包名、相同签名及递增版本号，[先检查安装兼容性](android/README.md#签名策略覆盖安装一致性) |
| 开源协议 | 代码见 [MIT](LICENSE)，第三方素材另见 [许可说明](THIRD_PARTY_NOTICES.md)，社区立绘限非商业使用 |

## 核心特性

### 1. 随身桌面萌宠「鲸鱼娘」与实时双向同步
- **双指捏合无级缩放（`44dp–160dp`）**：52 套原版鲸鱼娘光流 WebP 动作图集，60 FPS 轻柔呼吸摆动，像素主题下自动切换无损最近邻清晰渲染；头顶配备实时 Token/费用进度胶囊（[`WhaleTokenMeter`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleTokenMeter.kt)）。
- **右边缘拖拽直接收藏**：在其他应用中拖动文字或图片至屏幕右侧发光停靠区，松手自动分析并沉淀进长期记忆库；同时支持无障碍「收藏成功」信号自动入库与系统截屏自动入库（[`WhaleAutoMemoryObserver`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleAutoMemoryObserver.kt)）。
- **桌宠 ↔ App 秒级双向同步**：App 主对话与桌宠悬浮小窗采用统一微边框卡片视觉，通过 [`WhaleSharedChatStore`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleSharedChatStore.kt) 实时同步对话记录与后台任务回传，切窗不断片。

### 2. 多模态对话、16-Bit 像素幻想主题与精简设置
- **多模态输入**：支持文字、系统原生语音识别输入、相册发图（前端 Canvas 压缩）与**视频自动抽取关键帧**发送。
- **全双工中途插话与分段回复**：推理或工具执行期间不锁死输入，可随时插话修正（`RunControl.steer`）或一键中止（`cancel`，同时停掉后台任务）。长任务会先回一句开工确认，中途只在出结果、遇阻或改计划时报一句；快捷回复胶囊只在确有下一步时出现。对外发送、删除、安装和支付会先弹出确认卡。
- **四套界面风格与深度打磨的 16-Bit 像素主题**：`simple`（极简·静奢编辑）、`cute`（鲸鱼娘·宝可梦洛托姆水系图鉴）、`phantom`（怪盗·女神异闻录 5 红黑波普 SNS）、`pixel`（16-Bit 像素幻想风，采用 Final Fantasy × 天野喜孝美术方向），支持主题强调色切换。像素主题内置双层视差像素微缩舞台（[`PixelDioramaStage`](src/components/PixelDioramaStage.tsx)）、~8fps 低功耗星尘氛围层（[`PixelAmbientBackdrop`](src/components/PixelAmbientBackdrop.tsx)）、12 格 ATB 战斗进度条以及 Android 原生独立 `WhaleFamilyPixelLight` / `WhaleFamilyPixelDark` 主题。
- **我的** 分为常用、模型、陪伴和外观。高级设置保留设备控制、运行与数据等选项。

### 3. 角色化多 Agent 协作与动画 RPG 小队状态 HUD
- **5 大专职小队角色 + 共享黑板接力**：[`WhaleNativeWorkerPool`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleNativeWorkerPool.kt) 内置 5 个专职 `AgentRole`——**军师（`planner`）**、**学者（`researcher`）**、**工匠（`operator`）**、**圣骑（`verifier`）** 与 **冒险者（`general`）**。派发后台任务时可按角色与 `handoff_key` 自动分工，执行结果自动写入共享黑板（`whale_worker_board`）供下游队员接力。
- **动画 RPG 小队状态 HUD**：[`AgentPartyHud`](src/components/AgentPartyHud.tsx) + [`agentParty.ts`](src/chat/agentParty.ts) 在对话顶部以像素/卡通小队队列实时可视化所有运行中的后台 Agent，用角色动画帧与状态徽标直观反馈「思考、执行、等待追问、已完成、异常」，展开可查看每位队员的实时进度与黑板交接键。
- **3+1 线程隔离并发 Worker 与静默协调**：3 个常规并发槽 + 1 个用户追问专属抢占槽，配合 [`WhaleSuperagentCore`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleSuperagentCore.kt) 的 7 态确定性 `TicketStage` 调度，支持追问直达运行中 Worker（`deliverFollowup`）、前台慢工具 **25 秒**自动转后台、小队全部完成后自动唤醒主协调 Agent 汇总，以及静默非必要后台状态推送并自动回收已结束任务（避免桌宠待办角标残留）。引擎层通过 `ThreadLocal` 隔离多会话预算与状态，并采用有界慢工具线程池防止并发串态。

### 4. 内嵌 CPython 3.11 + DeepSeek Harness 核心防线
- **内嵌原生 Python 3.11 + 编程式工具调用（PTC）**：通过 Chaquopy（[`WhaleCodeRunner`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleCodeRunner.kt) + [`whale_runner.py`](android/app/src/main/python/whale_runner.py)）无需外部 Linux 环境即可毫秒级运行 Python；支持在脚本中通过 `tools.<工具名>(**kwargs)` 串联最多 16 次原生工具并用 `inspect(...)` 返回精炼结论（内置防递归保护与最高 180 秒超时，线程级 `stdout`/`stderr` 与工作目录隔离）。
- **DeepSeek Harness 核心原语（[`WhaleHarnessCore`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleHarnessCore.kt)）**：
  - **分层死循环检测（`RepeatToolGuard`）**：递归排序 JSON 键规范化参数，连续 `3/5/8` 次分级提醒、`10` 次自动熔断。
  - **大输出落盘与首尾裁剪（`SpillAndPruneManager`）**：超过 6,400 字符的工具输出先无损落盘至 `spill/<id>`（可用 `whale_read_resource` 按页回查），并按 Unicode 码点安全保留首尾；两轮前历史输出自动首尾精简。
  - **视觉预算控制（`ImageOffloadPolicy`）**：多轮控屏/看图自动卸载最旧图片，仅保留最新 4 张画面。
  - **分段并发与协议修复（`ToolBatchScheduler` / `ToolCallRecovery`）**：连续只读工具 4 线程并行、写操作独占屏障；中途取消或异常时自动补齐缺失的 `tool_call_id` 占位结果。
  - **KV 缓存友好压缩、读后写守卫与 P0–P2 Harness 防线（[`WhaleHarnessGuards`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleHarnessGuards.kt)）**：
  - 长任务先做零 LLM 成本的时间衰减微压缩（`WhaleMicrocompactor`），超 56k 字符再触发 KV 友好 `<compacted-summary>`；代码编辑前校验文件 `mtime + size` 防盲改。
  - **防复读与五维失控拦截**：`WhaleReplyLoopGuard` 拦截高重复自言自语；`WhaleRunawayGuard` 综合同类报错、轮询原地打转与重复结果 5 维信号自动刹车。
  - **流式首字前重试、回合代际隔离与插话即断**：`StreamRetryBoundary` 仅在首个内容块输出前安全重试；`WhaleTurnFence` 用单调代际号丢弃过期事件；只读工具在执行中收到用户 `steer` 插话时可立即中断重跑。
  - **深度思考防串扰、证据简报验收与防重做梦锁**：`WhaleReasoningNormalizer` 归一化跨模型思考块；后台 Worker 验收通过 `VerificationGate.assembleEvidenceBrief` 基于实际工具证据链判定；目标图连续阻塞 3 轮触发自动审计；`WhaleDreamLock` 防止夜间记忆整理并发踩踏。

### 5. SoM 双模闭环极速控屏、意图工具搜索与开放扩展
- **SoM（Set-of-Mark）双模闭环控屏 v2**：[`WhaleFastPhoneController`](android/app/src/main/java/io/deepseekharness/mobile/accessibility/WhaleFastPhoneController.kt) 自动剪枝控件树并分配 `#ref` 短编号，支持最多 8 步原子批量操作、`dispatchGesture` 手势回退与剪贴板粘贴兜底；[`WhaleVisionToolHandlers`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleVisionToolHandlers.kt) 与 [`WhaleVisionScreenAnalyzer`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleVisionScreenAnalyzer.kt) 联合实现闭环校验——`#ref` 点击后若控件树无变化则自动回退至归一化视觉坐标点击，并在 Canvas / WebView / 游戏等场景下通过 16×16 像素亮度差分验证画面是否真实变化；严格坚守密码、验证码、支付与系统受保护应用零妥协拦截。
- **意图排序工具搜索（Intent-Ranked Tool Search）**：`whale_tool_catalog` 基于查询意图对 129 项原生工具的名称、描述与参数进行多权重相关性打分排序，按需精准加载长尾工具。
- **开放扩展生态**：内置自造工具引擎（[`WhaleCustomToolEngine`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleCustomToolEngine.kt)，支持 `composite` / HTTPS+SSRF 校验 `http_json` / 隔离 WebView `js` 沙盒）、GitHub/URL 一键安装标准 `SKILL.md`（[`WhaleSkillStore`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleSkillStore.kt)）、Streamable HTTP / JSON-RPC 2.0 远程 MCP 客户端（[`WhaleMcpManager`](android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleMcpManager.kt)，支持会话复用与 `tools/list`、`tools/call`、`resources/list`、`resources/read`）及离线 HTML 功能工坊。

## 自主执行与结果验证

聊天页选择「快捷指令 → 自主执行」，发送 `/execute Harbor 检查电量和应用主题，生成报告`。助手会按计划调用原生工具，验证读数并回读新建的报告。需要切换系统时钟标签时，在项目名后明确加上 `@timer` 或 `@stopwatch`。详见[支持范围、权限与 AYANEO 验收记录](docs/AGENT_EXECUTION.md)。

## 项目推演与长期约束

从聊天页「快捷指令 → 项目推演」开始。用 `/pin Cedar budget=96` 保存可更新的项目约束，再用 `/mission Cedar 预留15，按每套8计算最大购买量并核对余额` 让助手分步分析和复核。中断后可在新会话发送 `/resume Cedar` 继续。完整推演最多调用模型 7 次。详见[用法、数据边界与实机验收](docs/PROJECT_MISSIONS.md)。

## 跨会话引用与独立草稿

在聊天页打开「会话列表 → 引用历史消息」，搜索本机保留的对话，按选择顺序把最多 6 条消息加入当前草稿。切换会话时，未发送文字和附件随原会话保留，退出应用后不保证恢复。详见[使用说明、架构分析与实机验收](docs/CONTEXT_PICKER.md)。

## 系统架构

详细模块说明见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，Android 原生构建与边界说明见 [android/README.md](android/README.md)。

```text
┌──────────────────────────────────────────────────────────────────┐
│  WebView UI 层（React 18 + TypeScript + Vite + Capacitor 7）      │
│  · simple / cute / phantom / pixel 四套风格 · 16-Bit 像素舞台     │
│  · 动画 RPG 多 Agent 小队 HUD · App ↔ 桌宠双向同步 · 4 大设置分组 │
└──────────────────────────▲───────────────────────────────────────┘
                           │ MobileRuntimePlugin（144 个 Bridge 方法）
┌──────────────────────────▼───────────────────────────────────────┐
│  Android 原生内核层（100% Kotlin + 内嵌 Chaquopy CPython 3.11）   │
│  · WhaleNativeAgentEngine + WhaleHarnessCore（SSE/PTC/Spill/熔断）│
│  · WhaleNativeToolRegistry（129 项原生工具 + 意图搜索 + MCP/Skill）│
│  · WhaleCodeRunner + whale_runner.py（线程隔离 Python 3.11 + PTC）│
│  · WhaleNativeWorkerPool + WhaleSuperagentCore（5 角色 + 3+1 并发）│
│  · WhaleAutoMemoryObserver + SQLite 词法/可选云端向量 RRF 检索     │
│  · OverlayBallService（44–160dp 桌宠 + 右边缘拖拽收藏）            │
│  · WhaleFastPhoneController + WhaleVisionToolHandlers（SoM 闭环） │
└──────────────────────────────────────────────────────────────────┘
```

## 安装与构建

### 直接安装（推荐）
前往 [GitHub Releases](https://github.com/Kotabo-Zhao/whale-assistant/releases) 查找已发布的 `whale-assistant-lite-*.apk`。本页描述源码功能，已发布版本可能不同。旧版若用本机调试证书签名，每日构建不能直接覆盖，请沿用原证书构建。不要为解决签名不一致而卸载旧版。

### 云端一键构建（零本地环境）
若本机不想安装 Android SDK / NDK，只需在 GitHub 仓库的 **Actions → Daily Release** 手动触发 `daily-release.yml`（可选自定义 `tag_suffix`），CI 会自动完成前端构建、Lint、Vitest 单元测试、Android 单元测试并发布可安装的 Lite APK。

### 从源码本地构建 Lite 原生版
环境要求：Node.js `22.19.0`（或 `>=24.0.0`）+ `pnpm`（`11.x`）、JDK `21`、Gradle `8.11.1`、Android SDK（API 35）与 NDK `27.1.12297006`（仅开发前端 UI / 单元测试时无需安装 JDK 和 Android SDK）。

```bash
pnpm install --frozen-lockfile
pnpm run build
pnpm run lint
pnpm test
pnpm run android:build:lite
```

`pnpm run android:build:lite` 会自动执行前端编译、`cap sync android` 并构建 Debug APK（输出位于 `android/app/build/outputs/apk/debug/app-debug.apk`）。

## APK 下载与 Star

![APK 累计下载量、APK 每日新增下载量和 Star 数量](docs/images/star-download-history.svg)

图表只统计已发布版本的 APK。每日新增取相邻两个 UTC 抓取日的 APK 计数差。首次记录、缺测后或计数回落时显示「—」或「↓」。下载次数包含重复下载和历史自动下载，无法推算独立用户数。

每日构建的模拟器测试从同一次 Actions 运行中获取安装包，避免给 Release 增加下载次数。

[查看完整快照与原始出处](docs/stats/downloads.csv) · [统计口径与复核方法](docs/STATS.md)

## 开源协议

本项目基于 [MIT License](LICENSE) 开源，第三方依赖许可说明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。欢迎 Star、提 Issue 或提交 PR 一起完善！
