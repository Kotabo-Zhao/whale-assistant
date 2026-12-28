# 鲸鱼助手下载与星标统计

[数据表](stats/downloads.csv) · [趋势图](images/star-download-history.svg) · [自动更新](../.github/workflows/stats-chart.yml)

## 如何读数

日期沿用旧脚本的 UTC 口径。一天保留一行，数值变化时采用当日最新一次成功抓取的值。相同数值重复运行保留原抓取时间，跨日即使数值不变也新增一行。图显示截至最后一条快照的最近 60 个日历日，表保留全部历史。

| CSV 字段 | 含义 |
| --- | --- |
| date_utc | 抓取日，取自旧图文字或 API 抓取完成时间。 |
| downloads | 抓取时所有已发布且非草稿 Release 的可见附件 download_count 总和，包含预发布版、APK、校验文件和报告。 |
| daily_delta | 仅当上次抓取日为前一 UTC 日且计数未回落时，记录两次累计值之差。0 表示计数相同。 |
| interval_days / net_change | 距上次抓取的日历天数、累计值的有符号差。缺测后只记录区间变化，不分摊。 |
| stars | 抓取时的星标总数。顶部小图显示各抓取日的星标，允许回落。 |
| apk_downloads | 新版额外汇总文件名以 .apk 结尾的附件次数，已包含于 downloads。旧图没有该分项。 |
| captured_at_utc | 新版记录 UTC 时间。旧图没有精确时刻，保留空白。 |
| source | 旧图链接固定到提交 SHA。新版链接指向动态 API，原始观测值以当时提交的 CSV 为准。 |

首日没有基线。若删除或覆盖附件，计数可能下降，日增量留空并标 ↓。即使总数上升，也可能同时有旧附件被移除，因此只能解释为净变化。增量覆盖两次抓取之间的时间，未必正好 24 小时。GitHub 不能用这些汇总值还原单次下载时间、独立下载人数或账号。[发布工作流](../.github/workflows/daily-release.yml) 还会下载 APK 进行模拟器测试，不能把 APK 次数当作安装人数。

## 历史依据

从 [2026-12-07](https://github.com/Kotabo-Zhao/whale-assistant/commit/edb9e2df7a480581dd69fe5a844844bd23490ae7) 到 [2026-12-27](https://github.com/Kotabo-Zhao/whale-assistant/commit/5ea8079ebec27572566037195d52ea9c1c7a8cb0) 共 21 个连续抓取日。最早一条累计 116，之前的曲线横坐标来自发布日期，不用作快照。12 月 7 日提交的旧侧标题属于 dphmoblie/deepseek-harness-android，已排除。12 月 26 日为 449，次日 484，差值 35。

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
