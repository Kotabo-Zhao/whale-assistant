# Third-party notices

This file records direct dependencies of the Whale Assistant APK. The repository
builds that one product. Release builds must also review a complete transitive
dependency inventory for the exact lockfile and Android artifact being
distributed. The generated `assets/legal/` bundle (this notice, the application
`LICENSE`, and the JavaScript dependency license texts copied by
`generateLegalAssets`) does not, by itself, satisfy that review.

The published APK does not include a PRoot runner, an Ubuntu rootfs, Node.js,
`@deepseek-ai/dsh`, the official Harness web frontend, an offline BGE ONNX
model, or an offline Vosk model.

## Optional personal edition illustrations

The four images in [community/whale-art](community/whale-art/NOTICE.md) follow
[CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). Original
character by 上善无形, DeepSeek maid redesign by ZipZipPipe, cutouts by
Small-tailqwq, additional expression by JAdpp. Two icons were resized and
encoded as WebP under the same license. Full credits and source links ship
in `assets/public/whale-art/NOTICE.md`. The code license does not cover this
artwork. The screenshots in `docs/personal/` containing the character follow the same illustration license. Set `WHALE_COMMUNITY_ART=0` before building the web bundle to omit
this pack, then sync Android. Review other assets separately before distribution.

## Optional offline TinyASR speech recognition

[TinyASR upstream revision ded454f](https://github.com/dkaraush/tinyasr/tree/ded454fb883c967cbb970a866170ada4b7f85fc9) is vendored unmodified under Apache-2.0. Chinese INT4 weights and Silero VAD are downloaded on explicit selection from the same pinned revision and verified before installation. TinyASR license: [Apache-2.0](legal/licenses/tinyasr-LICENSE.txt); Silero VAD: [MIT](legal/licenses/silero-vad-LICENSE.txt). The model pack is not bundled in the APK. Whale-owned code remains MIT.

## Software

| Component | Purpose | License |
| --- | --- | --- |
| [Freefall](https://github.com/walidboulanouar/freefall/tree/67d375713405aab12cea4bc5eadab121d822af71) | Kotlin port of shortcut parsing, element references, event observation and input attribution. [Source mapping](docs/FREEFALL_ANDROID.md) | [MIT, Copyright (c) 2026 Freefall contributors](legal/licenses/freefall-LICENSE.txt) |
| Capacitor | Android application shell and native bridge | MIT |
| React | Management UI | MIT |
| Lucide | Interface icons | ISC |
| Vite | Web build tooling | MIT |
| TypeScript | Type checking and compilation | Apache-2.0 |
| ESLint | Source linting | MIT |
| Kotlin | Android implementation language and runtime | Apache-2.0 |
| AndroidX | Android application support libraries | Apache-2.0 |
| Apache Commons Compress / IO | Mailbox archive import/export and local archive extraction | Apache-2.0 |
| SnakeYAML Engine | Bounded parsing of credential metadata | Apache-2.0 |
| OkHttp | HTTPS downloads | Apache-2.0 |
| Shizuku API / provider | Optional Android shell bridge | Apache-2.0 |

## Offline companion Markdown and math

The floating companion uses markdown-it 14.1.0, markdown-it-texmath 1.0.0,
and KaTeX 0.16.22 for offline Markdown and mathematical typesetting. These
projects are distributed under the MIT license; their license texts are included
in `assets/legal/licenses/` in the APK.

## 本机资料解析组件

- 图片文字识别使用随 APK 打包的 ML Kit 中文识别器 16.0.1。[ML Kit 中文 OCR](https://developers.google.com/ml-kit/vision/text-recognition/v2/android)。
- 公开网页提取使用 jsoup 1.18.3，采用 MIT 许可证。[jsoup](https://jsoup.org/license)。
- 语音输入默认使用 Android 原生 `SpeechRecognizer`。云端转写是可选升级，本仓库不打包离线 Vosk 模型。

## Bundled Shizuku

Official unmodified Shizuku v13.6.0.r1086.2650830c APK (Apache-2.0), copyright RikkaApps and contributors. APK, license and provenance are included in assets/bundled-apps. Source and releases: https://github.com/RikkaApps/Shizuku/tree/v13.6.0 . Android installation confirmation and Shizuku startup/authorization remain required.

## DeepSeek dsh-superagent domain engine

The domain engine is derived from `src/core` of https://github.com/deepseek-ai/dsh-superagent-prototype at commit `6337fc823ce20251c8de8085948165c81aaa701e`, copyright 2026 DeepSeek Harness Team, licensed under MIT.
