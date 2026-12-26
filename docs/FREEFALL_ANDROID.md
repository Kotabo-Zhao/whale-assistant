# 随行控屏和 Freefall 的 Android 移植

在「对话」或「工具」点「随行控屏」，选择允许的应用。首次使用时按提示启用系统无障碍服务。也可以在对话里输入「在阅读器里找目录」。应用名有歧义时，从列表里选定目标。切到目标应用，点浮动指南针，说或键入「找搜索」。只输入控件名也可以查找位置。重名时先选一项，必要时可以继续向下找。

需要点按时先允许辅助操作，再明确说「点击搜索」，按屏幕提示核对目标。长按指南针或输入「停止」可以退出。语音由设备上的识别服务提供，可能联网。

## 单词练习

在对话里输入「帮我用百词斩背单词」，按提示允许百词斩并点「打开百词斩」。工具页只保留通用的随行控屏入口。点悬浮的「背词」，首页可预览并确认进入「新学」。遇到「记住了／没记住」请自行判断。每轮最多 5 题，长按「背词」可停止。

在百词斩的英文单词配四个中文释义的练习页，输入「背单词」。同意本轮的分享范围并点「开始本轮」后，才会把单词和四项释义交给模型。账户、奖励、测验、听力等不属于该模式。**真账号上的选择可能改变学习进度**，建议先用访客练习。模型可能答错。

## 页面刷新时怎样确认目标

各应用共用同一套点击复核。确认前如果只有旁边的提示或计数变化，助手会重新读屏，核对原应用、窗口、授权、有效期、操作控件和唯一目标。图标和文字同属一个按钮、内容一致时只算一个。两个独立的同名按钮仍需重新选择。自动答题必须核对原题，不能沿用上一题的答案。

快速控屏遇到编号变化时，只有在完整列表的可操作控件顺序和属性一致、点击目标唯一时才会更新编号。不会按旧坐标补点。翻页时钟变化不算进展。托付读取短暂中断后重新读取，填入资料前复核记录和字段，最终提交仍需与原确认页面完全一致。结果不明时先检查当前内容，避免重复操作。

## 源码依据

基于 [Freefall 67d37571](https://github.com/walidboulanouar/freefall/tree/67d375713405aab12cea4bc5eadab121d822af71)，版权与许可见 [MIT 文本](../legal/licenses/freefall-LICENSE.txt)。下表左侧是固定版本的上游实现。右侧文件均在 [Android accessibility 目录](../android/app/src/main/java/io/deepseekharness/mobile/accessibility)。这是 Kotlin 行为移植。手机不运行上游的桌面客户端、Python 控制服务、全程语音监听、桌面鼠标驱动和完整视觉规划器。没有接入 OpenAI Skydive 私有服务。

| 上游源码及机制 | Android 落点 | 差异和约束 |
| --- | --- | --- |
| [instant.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/instant.py) 的整句快捷命令、页幅与重复窗口 | `FreefallProtocol`、`GuideSession` | 本地解析中英文。页幅系数 0.85，滚动刻度按 120 px 换算。15 秒内只对同一窗口同一滚动区域重复已验证的滚动。Android 15 才能请求滚动比例，旧平台可请求完整翻页，不能保证实际像素距离。 |
| [commands.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/commands.py)、[elements.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/elements.py) 和 [server/dispatch.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/server/dispatch.py) 的元素编号及过期检查 | `FreefallElementTable`、`WhaleFastPhoneController`、`GuideNodes` | 旧的极速控屏也按原编号表、包、窗口、屏幕尺寸、节点信息和时效检查目标。随行只接受有限语法，编号在当前视图内有效。读屏不完整、歧义或目标变动时放弃。 |
| [capture/ring.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/capture/ring.py) 的等待新变化、[brain/loop.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/brain/loop.py) 的动作后观察 | `FreefallFrames`、`DeepSeekAccessibilityService`、`GuideSession`、`VocabularyRound` | 只保留八条事件的序列号、时间和窗口号。先记下起点再派发，避免漏掉派发返回前的事件。事件唤醒后重读，有界轮询兜底。翻页比较区域内的目标，普通点击只反馈页面是否变化，练习用实际题目或详情确认进度。 |
| [act/interrupt.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/act/interrupt.py) 的输入归属和用户接管 | `FreefallEcho`、`GuideOverlay`、`GuideSession` | 安卓节点偶尔在事件送达前消失。对无来源事件只允许匹配一次，要求同窗口、发生于本次点击调用内且距离开始不超过 60 ms，进一步匹配目标区域。停下会撤销待确认的动作，迟到的结果不能重启本轮。 |
| [server/session.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/server/session.py) 的本地快路径、[brain/stream_guard.py](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/src/freefall/brain/stream_guard.py) 的重复动作约束 | `GuideScreen`、`GuideSession`、`Vocabulary`、`VocabularyRound` | 随行通过 Android 语义动作点按，不把高亮坐标当成点击指令。相同卡片不会重复作答。百词斩适配由本项目实现，限定 5 题、90 秒、当前窗口。 |

## 怎么核对

使用受信任的上游源码副本。对照脚本会在本机导入上游的 `instant` 和 `commands`，并核对版本及已跟踪源码是否有改动。Android 构建和测试本身不需要这个副本。

```sh
git clone https://github.com/walidboulanouar/freefall.git ../freefall
git -C ../freefall checkout --detach 67d375713405aab12cea4bc5eadab121d822af71
python scripts/verify-freefall-port.py ../freefall
cd android
./gradlew :app:testDebugUnitTest --tests '*Freefall*' --tests '*GuideSessionTest' --tests '*VocabularyRoundTest'
```

1. 脚本把上游实际返回的 19 组动作和 10 组控件命令与 [固定样例](../android/app/src/test/resources/freefall-reference.json) 对照。只有评估上游变化后才应使用 `--write` 更新样例。
2. `FreefallReferenceTest` 用同一批输入执行 Kotlin 逻辑。其余单测覆盖取消、过期、错窗、迟到事件、无进展、重复题目和拒绝危险动作。这 29 组样例只说明这些行为可对照，不能推断完全兼容上游。
3. `PersonalGuideDeviceTest` 在应用自己创建的窗口验证标签嵌套、变更后拒绝、一次点击、滚动、敏感内容与浮窗交互。测试等到窗口稳定才开始，始终只派发一次。
4. 实际应用、云端模型、Android 的本地计时结果见[实测记录](PERSONAL_VALIDATION.md)。

## 时间怎么读

[Freefall 的基准表](https://github.com/walidboulanouar/freefall/blob/67d375713405aab12cea4bc5eadab121d822af71/BENCHMARKS.md#with-measured-model-and-decision-times) 中，桌面按键说话、松开即决策、零转写延迟、模型与安全判断按测量值模拟的 20 次测试，动作耗时 P50/P95 分别为滚动 6/14 ms、搜索 1194/1370 ms、点击 1660/1796 ms。把模型与判断都设为即时返回的另一组点击是 26/30 ms。上游模拟应用也有固定反馈时间。手机的确认后本地点按、界面可读变化和整题用时是三种不同指标，无法由这张表直接换算。
