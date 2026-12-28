# 鲸鱼助手 APK 下载与 Star 统计

[数据表](stats/downloads.csv) · [趋势图](images/star-download-history.svg) · [自动更新](../.github/workflows/stats-chart.yml)

## 如何读数

首页展示 **APK 累计下载量、APK 每日新增下载量、Star 数量**。图表覆盖最近 60 个 UTC 日历日，数据表保留全部历史。若只有一个 APK 抓取日，图中先显示累计值和 Star 历史。取得第二个 APK 抓取日后，图中显示 APK 趋势，Star 趋势缩至顶部。

每个 UTC 日期保留一行。当天多次成功抓取时更新计数，数值没有变化则保留原抓取时间。跨日即使数值不变也记录新的一行。同一天的两次抓取不能算作日增量。

| CSV 字段 | 含义 |
| --- | --- |
| date_utc | UTC 抓取日期。 |
| apk_downloads | 对已发布的非草稿 Release（含预发布）中名称以 `.apk` 结尾的附件汇总 download_count，忽略大小写。 |
| apk_daily_delta | 相邻两个 UTC 日期的 APK 计数差。首次观测、任一端没有 APK 数据、日期不连续或计数回落时留空。0 表示计数不变。 |
| apk_net_change | 本次与上次快照的 APK 有符号差值，两端均需有 APK 数据。跨日缺测不分摊，计数回落保留负值。 |
| stars | 抓取时仓库的 Star 数量。 |
| interval_days | 相邻两次观测相隔的日历天数。 |
| downloads / daily_delta / net_change | 旧版全附件累计、每日增量和区间净变化，保留用于核对，包含校验文件、测试报告和截图等。 |
| captured_at_utc | API 抓取完成时间。历史 SVG 没有精确时刻。 |
| source | 旧图链接固定到提交 SHA。API 链接指向动态数据，历史读数以 Git 中对应版本的 CSV 为准。 |

## 自动下载与统计边界

[每日构建](../.github/workflows/daily-release.yml)将同一份 APK 和 SHA256SUMS.txt 交给 Actions 临时保存 1 天。模拟器任务从同一次运行取回文件并校验后再安装，跳过模拟器时不上传临时产物。正式 Release 的发布和测试报告上传保持原有流程。临时产物过期后若需重新测试，请重跑整个构建。

旧版测试从 Release 下载 APK。GitHub 返回的附件计数无法区分过去的测试、重复下载和其他自动化请求，因此不从累计值中估扣任何次数。下载次数无法代表安装量或独立用户数。计数受删除和覆盖附件影响，日增量只反映两次抓取之间的净变化，间隔未必正好 24 小时。

## 历史依据

从 [2026-12-07](https://github.com/Kotabo-Zhao/whale-assistant/commit/edb9e2df7a480581dd69fe5a844844bd23490ae7) 到 [2026-12-27](https://github.com/Kotabo-Zhao/whale-assistant/commit/5ea8079ebec27572566037195d52ea9c1c7a8cb0) 共 21 个连续抓取日，仅有全附件计数和 Star。最早一条全附件累计 116，之前的曲线横坐标来自发布日期，不用作快照。12 月 7 日提交的旧侧标题属于 dphmoblie/deepseek-harness-android，已排除。12 月 26 日为 449，次日 484，差值 35。

[2026-12-28 的快照](https://github.com/Kotabo-Zhao/whale-assistant/commit/2793d1b7126cc375022525b3bfa62dbdd37d559a)记录了 268 次 APK 下载。该日期首次单列 APK，不能用前一天的全附件计数计算 APK 新增。旧版表可直接读取，在线更新时自动追加两列 APK 差值。

恢复时读取 Git 中改过旧图的提交，检查标题中的完整仓库名，并将 aria-label 与图上可见日期和数字互相核对。同日多份旧图按 Git 拓扑从旧到新取最后一份。保留已归档记录，若同一日期旧图数值冲突则停止。恢复只覆盖旧 SVG 格式可证明的日期。新版 CSV 如被误删，先用 Git 恢复最近一份完整的表。

## 在仓库根目录运行

按项目 Node 版本要求运行，无须安装 npm 依赖。补丁已含历史，日常工作流只读表和 API。

```sh
node --test scripts/star-download-chart.test.mjs
# 仅重绘，不访问网络或更改表
node scripts/star-download-chart.mjs --offline
# 完整 Git 克隆中对照每份历史 SVG 并检查当前图，仅读
node scripts/star-download-chart.mjs --verify
# 如需单独提取旧图到临时目录，使用完整克隆
node scripts/star-download-chart.mjs --recover --history tmp/legacy.csv --out tmp/legacy.svg
# 在线更新使用 GITHUB_TOKEN 或 gh auth token
node scripts/star-download-chart.mjs
```

线上入口也可使用 `pnpm run chart:stats`。通过 `--repo owner/name` 统计其他仓库时请同时指定独立的 `--history` 和 `--out`。脚本拒绝混用不同仓库的表。CSV 缺列、增量不一致、API 报错或分页 ID 重复都会中止更新。

定时计划为每天 03:17 UTC（北京时间 11:17），实际执行可能延后。发布事件、默认分支 main 的每日构建成功及手动触发也会刷新。自动发版使用 GITHUB_TOKEN，单独监听 release 可能收不到事件，因此还监听 workflow_run。任务只执行本仓库默认分支的脚本，只提交 CSV 和 SVG。若分支保护拒绝写入或推送有冲突，请检查 Actions 日志并在解决后重跑，不强推也不回填漏掉的日期。

参考 [GitHub Release 附件字段](https://docs.github.com/en/rest/releases/assets) 和 [工作流触发规则](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/trigger-a-workflow)。
