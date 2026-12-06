# Third-party notices

This file records direct dependencies and the provenance of generated runtime
artifacts. Two build shapes share this tree. A row below is not a claim that
the published Lite APK ships that component.

## Lite APK (what Daily Release ships)

The published Lite artifact is built with `-PwhaleSeparateRuntime=true`.
That APK does **not** package:

- PRoot (`libdsh_proot.so`, `libdsh_proot_loader.so`) or the Operit2 runner and patch
- the Ubuntu `rootfs.bundle`, its Node.js runtime, or `@deepseek-ai/dsh`
- `@deepseek-ai/dsh-web-frontend`
- Ubuntu package copyrights under `assets/legal/ubuntu-packages/` (`collectLightAssets` excludes that directory)
- the GPL-2.0, AGPL-3.0, and LGPL-3.0 texts that accompany those container binaries (`generateLegalAssets` copies them only when `whaleSeparateRuntime` is not set)

Lite still ships the Capacitor/React shell, Kotlin, Chaquopy CPython 3.11, and
the offline Markdown/math components listed under "Offline companion Markdown
and math". `assets/legal/` in a Lite APK contains this notice, the application
`LICENSE`, and the JavaScript dependency license texts that the Lite build
actually copies.

The Kotlin PRoot launch path remains in the tree for the other build shape
(`runtime/RuntimeSandboxRunner.kt`, `RuntimeCommand.prootArgv`,
`RuntimeStore`'s `libdsh_proot*.so` install). Do not delete it merely because
Lite does not call it, and do not describe it as part of the Lite APK.

## Residual non-Lite container path

A build **without** `-PwhaleSeparateRuntime=true` can package the native
runners, rootfs, Ubuntu network-tool binaries, and the GPL/AGPL/LGPL texts
named in the inventory below. Those notices and the corresponding-source
duties apply to that build only. Rows for Capacitor, React, Kotlin, and the
other shell libraries are shared with the Lite APK; the Lite section above is
what decides whether a row ships in Daily Release.

Release builds of either shape must also generate and review a complete
transitive dependency inventory for the exact lockfile and Android artifact
being distributed. The generated `assets/legal/` bundle does not, by itself,
satisfy that review. For a non-Lite container build it also does not, by
itself, satisfy the corresponding-source requirements for the Ubuntu, Node.js,
DeepSeek Harness, PRoot, and Operit runtime materials.

## Component inventory

| Component | Purpose | License |
| --- | --- | --- |
| Capacitor | Android application shell and native bridge | MIT |
| React | Management UI | MIT |
| Lucide | Interface icons | ISC |
| Vite | Web build tooling | MIT |
| TypeScript | Type checking and compilation | Apache-2.0 |
| ESLint | Source linting | MIT |
| Kotlin | Android implementation language and runtime | Apache-2.0 |
| AndroidX | Android application support libraries | Apache-2.0 |
| Apache Commons Compress / IO | Rootfs archive handling | Apache-2.0 |
| SnakeYAML Engine | Bounded parsing of Harness credential-presence metadata | Apache-2.0 |
| OkHttp | Digest-pinned HTTPS downloads | Apache-2.0 |
| Shizuku API / provider | Optional Android shell bridge | Apache-2.0 |
| Ubuntu 24.04 ARM64 packages | Embedded or remotely installed userspace runtime | Package-specific licenses |
| Node.js 24.19.0 and bundled dependencies | JavaScript runtime inside the rootfs | MIT and bundled dependency-specific licenses |
| `@deepseek-ai/dsh` 0.2.1-rc.1 | Agent runtime inside the rootfs | MIT |
| `@deepseek-ai/dsh-web-frontend` 0.2.1-rc.1 | Official Harness frontend adapted for the Android WebView | MIT |
| PRoot v5.1.107.78 runner and loader | Userspace rootfs execution | GPL-2.0-or-later |
| Operit2 Android runtime tooling and patch | Source/build provenance for the packaged PRoot artifacts | AGPL-3.0 |
| Operit Terminal Core | Reference implementation consulted for the terminal integration | LGPL-3.0 |
| `git` (Ubuntu 24.04 ARM64) | Version control for the coding agent inside the rootfs | GPL-2.0 |
| `curl` and `libcurl` (Ubuntu 24.04 ARM64) | HTTPS transfer inside the rootfs | curl license |
| `libexpat1` (Ubuntu 24.04 ARM64) | XML parsing runtime dependency of `git` | MIT |
| `ca-certificates` (Ubuntu 24.04 ARM64) | CA trust store for `git`/`curl` TLS verification | MPL-2.0 |
| `openssh-client` (Ubuntu 24.04 ARM64, optional) | SSH remotes for `git` | BSD-style, per-file |

## Native runtime provenance

Non-Lite container builds package these renamed ARM64 files. The Lite APK does not:

| APK file | Upstream output | SHA-256 of the current release input |
| --- | --- | --- |
| `lib/arm64-v8a/libdsh_proot.so` | `liboperit_proot.so` | `cb40a1ced11cee76569b4008a9e478c87883ce831152be4eb9570763b82e580d` |
| `lib/arm64-v8a/libdsh_proot_loader.so` | `liboperit_loader.so` | `f149774236db1e69b36cc1e4ed3866c7094db2eee52da0d4956aa63a9bb26929` |

Their source/build provenance is the Operit2 repository at
`https://github.com/AAswordman/Operit2`, commit
`dc4c3a9405dc7ed3ef69b2ac9a6ace65374d77cf`, especially
`tools/android-runtime/`. At that revision the tooling pins Termux PRoot
v5.1.107.78 and carries the Operit patch at
`tools/android-runtime/patches/termux-proot-operit-android.patch`. Operit2's
top-level license is GNU AGPL version 3. PRoot source headers permit GNU GPL
version 2 or, at the recipient's option, any later version.

The upstream Operit Terminal Core `LICENSE` file is preserved verbatim as
`operit-terminal-core-LGPL-3.0.txt`. Because that upstream notice abbreviates
the incorporated GNU GPL version 3 text, the APK also carries unabridged FSF
copies as `gnu-LGPL-3.0.txt` and `gnu-GPL-3.0.txt`. Terminal Core was consulted
as a reference; no Terminal Core source or binary is copied into this app, so
these three files are retained for traceability rather than asserted as the
license of the independently implemented terminal bridge.

The native ELF files and generated rootfs are deliberately absent from Git.
Redistributors must preserve copyright and license notices and provide the
complete corresponding source required for the exact binaries they convey,
including the pinned upstream source, Operit patch and any later changes, plus
the scripts and instructions needed to generate, install, and run the object
code. A link to an upstream repository or this commit identifier alone is not
a corresponding-source offer. This provenance statement records the imported
binary hashes; it does not claim that this repository currently performs a
bit-for-bit rebuild of them.

The prepared rootfs must retain Ubuntu package copyright data, the Node.js
license and bundled notices, the DeepSeek Harness license, and the licenses of
all copied npm packages. A remote rootfs is subject to the same obligations as
one embedded in the APK.

## Network tool component provenance

The embedded runtime adds a network tool component group so the agent inside the
guest can clone, diff, and commit: `git` (with its `/usr/lib/git-core`
subcommands), `curl`, `libcurl` and its transitive runtime libraries,
`libexpat1`, `ca-certificates` (including the generated `/etc/ssl/certs` trust
store), and optionally `openssh-client`. The binaries are taken from the
`ubuntu-24.04-arm` build runner, which is the same distribution and architecture
as the image, by `scripts/stage-network-tools.sh`; no `apt` runs inside the
image. Man pages, `/usr/share/doc`, and locales are not copied, and the perl
dependencies of `git` are intentionally excluded, so perl-based helpers such as
`git add -p`, `git send-email`, and `git svn` are unavailable inside the guest.

Because these components are conveyed as Ubuntu binaries, the APK carries the
distribution copyright files collected by `scripts/legal-notices.py` under
`assets/legal/ubuntu-packages/`, together with `inventory.json` listing every
package that contributed a staged file (including `ldd`-resolved transitive
libraries). `git` is GPL-2.0; the unabridged GPL-2.0 text already shipped as
`legal/licenses/proot-GPL-2.0.txt` covers it, and the corresponding-source
obligation is discharged under the same terms stated for the other GPL-2.0
artifacts above and in `docs/RELEASE_CHECKLIST.md`. Stating the upstream URL and
package version alone is not a corresponding-source offer.

## Offline companion Markdown and math

The floating companion uses markdown-it 14.1.0, markdown-it-texmath 1.0.0,
and KaTeX 0.16.22 for offline Markdown and mathematical typesetting. These
projects are distributed under the MIT license; their license texts are included
in `assets/legal/licenses/` in the APK.

## 本机资料解析组件

- 中文语音识别使用 Vosk Android 0.3.75 及 `vosk-model-small-cn-0.22`。模型 ZIP 的 SHA-256 为 `3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba`。Vosk 与该模型使用 Apache License 2.0。[Vosk](https://github.com/alphacep/vosk-api) 和[官方模型表](https://alphacephei.com/vosk/models)。
- Vosk 通过 JNA Android 5.18.1 调用原生识别器。JNA 提供 Apache License 2.0 与 LGPL 2.1 或更高版本的授权选项。[JNA 许可证](https://github.com/java-native-access/jna/blob/5.18.1/LICENSE)。
- 图片文字识别使用随 APK 打包的 ML Kit 中文识别器 16.0.1。[ML Kit 中文 OCR](https://developers.google.com/ml-kit/vision/text-recognition/v2/android)。
- 公开网页提取使用 jsoup 1.18.3，采用 MIT 许可证。[jsoup](https://jsoup.org/license)。

## dsh-see-now 核心

来源：https://github.com/SAOS-3624/dsh-see-now ，提交 af33bbc750e267267a9cb2c35640c81f8ca1f2be。
`screen-watch.js` 为 Android 适配；`scripts/runtime-profile/plugins/dsh-mobile-shizuku/lib/see-now-core` 中的上游文件未修改，单独适用 PolyForm Noncommercial 1.0.0，不纳入本项目 MIT 许可。LICENSE、NOTICE 随源码和 APK 运行环境一并分发；商业使用遵循上游授权要求。

## Bundled Shizuku

Official unmodified Shizuku v13.6.0.r1086.2650830c APK (Apache-2.0), copyright RikkaApps and contributors. APK, license and provenance are included in assets/bundled-apps. Source and releases: https://github.com/RikkaApps/Shizuku/tree/v13.6.0 . Android installation confirmation and Shizuku startup/authorization remain required.

## DeepSeek dsh-superagent domain engine

The domain engine is derived from `src/core` of https://github.com/deepseek-ai/dsh-superagent-prototype at commit `6337fc823ce20251c8de8085948165c81aaa701e`, copyright 2026 DeepSeek Harness Team, licensed under MIT.
