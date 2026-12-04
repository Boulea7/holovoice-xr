# T30 正式 Release 重建 Runbook（分区 E 准备稿）

- 任务：T30「正式 Release 重建」（P1，M）。本文件是代理完成的**准备部分**；打 tag、创建/更新 GitHub Release、上传资产、处理旧资产与头显签名链升级均为外部写操作或真机操作，按待办第四节第 2、6 条需用户本人明确授权并在场。
- 本轮（分区 E 第一轮）**未打 tag、未创建 Release、未推送任何内容**。T05 已把签名构建接入 CI（`.github/workflows/ci.yml` 的 `android-release-signed` job）并在本地用测试 keystore 验证过签名链路。
- 现状核对（2026-12-04 只读）：
  - 已有 tag `v0.1.0` → `499b482`，`v0.2.0` → `d0f5fec`（CI SDK 修复提交）；PR #1 头 `4b3400c` 与集成基点 `583c0a2` 均在 `v0.2.0` 之后约 8–10 个提交。
  - GitHub Release `v0.2.0`（2026-12-03 发布）资产含 `holovoice-xr-v0.2.0-debug.apk`（约 60 MB，debug 签名、包名带 `.debug` 后缀）与 `holovoice-xr-v0.2.0-release-unsigned.apk`（约 35 MB，未签名），以及三个守护进程 tar.gz、展示视频、横幅图与 `SHA256SUMS.txt`。这些正是 T30 要替换或显著标注的停滞资产。

## 1. 发布前决策与前置（用户本人）

1. **版本号决策**（待办第五节第 6 条）：第一轮合流包含 T01/T02 核心演出融合、T05 签名、T06 真机证据等，建议下一发行为 `v0.3.0` / Android `versionCode = 3`；若只做签名重建与缺陷修复、不包含新体验，则用 `v0.2.1` / `versionCode = 3`（`versionCode` 必须继续递增，不能复用 2）。`v0.2.0` tag 已存在且指向旧基线，**不要移动或复用该 tag**。
2. **生成正式发布 keystore**（不得复用 Android debug 键；私存并备份）：步骤见 [`SIGNING.md`](./SIGNING.md)。
3. **配置 GitHub Secrets**（仓库 `Boulea7/holovoice-xr`，由用户执行；值不得出现在对话/日志/仓库）：

```sh
# 在存放正式 keystore 的 Mac 上执行（示例；口令按提示输入或用密码管理器注入）
base64 -i /private/path/holovoice-release.jks | tr -d '\n' | \
  gh secret set HOLOVOICE_KEYSTORE_BASE64 --repo Boulea7/holovoice-xr
gh secret set HOLOVOICE_KEYSTORE_PASSWORD --repo Boulea7/holovoice-xr
gh secret set HOLOVOICE_KEY_ALIAS --repo Boulea7/holovoice-xr   # 值如 holovoice-release
gh secret set HOLOVOICE_KEY_PASSWORD --repo Boulea7/holovoice-xr
```

4. 确认 PR #1 已由用户人工评审并合并（T29 线程收口与 T06 真机证据完成后）；集成分支全量门禁绿（Go/Python/Web/Android + `make audit` + CI 四个既有 job）。

## 2. 版本号对齐改动（合流后、打 tag 前）

若决策为 `v0.3.0`，需要三处对齐（跨分区文件，由集成者或对应分区下一轮提交；E 拥有 Android 侧）：

| 文件 | 归属 | 改动 |
|---|---|---|
| `android/app/build.gradle.kts` | E | `versionCode = 3`、`versionName = "0.3.0"`（T05 已设为 2 / 0.2.0） |
| `engine/internal/api/server.go`（`const Version`）与 `engine/internal/discovery/mdns.go` 兜底 | B | `0.2.0` → `0.3.0` |
| `README.md` 徽章/正文版本字符串 | D | `v0.2.0` → `v0.3.0`（T28 文档漂移校对同批） |

若发布 `v0.2.1`，Android `versionName = "0.2.1"`、`versionCode = 3`，守护与 README 同步为 `0.2.1`。规则详见 [`SIGNING.md`](./SIGNING.md)「Version rule」。

## 3. 构建签名 Release（二选一）

### 路径 A：CI（推荐，可复现）

- 打 tag 并推送（用户授权后；E 本轮不执行）：

```sh
git -C <hv-worktree> tag -a v0.3.0 -m "HoloVoice XR v0.3.0"
git -C <hv-worktree> push origin v0.3.0
```

  tag 推送会触发完整 CI，其中 `android-release-signed` job 自动：校验四个 secrets → 把 keystore 解码到 `$RUNNER_TEMP` → `:app:assembleRelease` → 运行 `release/scripts/verify-release-apk.sh`（zipalign 16KB、apksigner v2、包名/版本读回，期望值从 `build.gradle.kts` 提取）→ 上传 artifact `holovoice-xr-release-signed`。
- 也可不打 tag，在合并后的 `main` 上手动触发：`gh workflow run ci.yml --repo Boulea7/holovoice-xr --ref main`，然后从 Actions 下载 artifact。

### 路径 B：本地签名构建

按 [`SIGNING.md`](./SIGNING.md) 的「Local signed release build」用正式 keystore 执行，产物为 `android/app/build/outputs/apk/release/app-release.apk`，再运行：

```sh
release/scripts/verify-release-apk.sh \
  android/app/build/outputs/apk/release/app-release.apk 0.3.0 3
keytool -list -v -keystore /private/path/holovoice-release.jks -alias holovoice-release \
  | grep -E "SHA256|Valid"   # 记录正式证书指纹，与 APK 签名读回比对
```

## 4. 发布资产与校验和

守护进程二进制用 Makefile 交叉编译并按旧 Release 命名打包：

```sh
make build-engine RELEASE_DIR=/tmp/holovoice-release-v0.3.0
V=v0.3.0
for plat in darwin-arm64 linux-arm64 linux-amd64; do
  bin="/tmp/holovoice-release-v0.3.0/holovoice-daemon-${plat}"
  tar -czf "/tmp/holovoice-release-v0.3.0/holovoice-daemon-${V}-${plat}.tar.gz" \
    -C /tmp/holovoice-release-v0.3.0 "$(basename "$bin")"
done
cp android/app/build/outputs/apk/release/app-release.apk \
   "/tmp/holovoice-release-v0.3.0/holovoice-xr-${V}-release-signed.apk"
cd /tmp/holovoice-release-v0.3.0 && shasum -a 256 \
  holovoice-xr-${V}-release-signed.apk holovoice-daemon-${V}-*.tar.gz \
  > SHA256SUMS.txt
shasum -a 256 -c SHA256SUMS.txt
```

发布说明模板（中英双语；真机证据与素材链接在 T06/T08 完成后填入，不得含设备序列号/地址/人名/令牌）：

```markdown
## HoloVoice XR v0.3.0

### 中文
- 核心：Full Space 人物锚定卡与 galgame 双语演出合流（T01/T02），多人多卡与活跃说话人保留。
- 发布工程：release APK 正式签名、版本统一为 0.3.0 (versionCode 3)、CI 签名构建与产物校验（T05）。
- 稳定性：Go WS 读截止/心跳与半开回收（T04）；真机 30 分钟多窗口验收结论见 PR #1 验证节（T06）。
- 合规：中英隐私政策与商店字段（T07）；视觉资产更新（T08）。
- 安装：PICO Space Pro（arm64-v8a，Android 12+）；release 包名 dev.holovoice.xr，与旧 debug 包（dev.holovoice.xr.debug）可共存但数据不互通。

### English
- Core: merged spatial speaker-anchored cards with the galgame bilingual performance (T01/T02), multi-speaker cards with active-speaker retention.
- Release engineering: signed release APK, aligned version 0.3.0 (versionCode 3), secrets-gated CI signing and artifact verification (T05).
- Resilience: Go WebSocket read deadlines/ping-pong and half-open reclamation (T04); 30-minute multi-window real-device results in PR #1 (T06).
- Compliance: bilingual privacy policy and store listings (T07); refreshed visual assets (T08).

### Checksums
See SHA256SUMS.txt (`shasum -a 256 -c SHA256SUMS.txt`).
```

创建 Release（用户授权后）：

```sh
gh release create v0.3.0 --repo Boulea7/holovoice-xr \
  --title "HoloVoice XR v0.3.0 — spatial bilingual captions, signed release" \
  --notes-file /tmp/holovoice-release-v0.3.0/RELEASE_NOTES.md \
  /tmp/holovoice-release-v0.3.0/holovoice-xr-v0.3.0-release-signed.apk \
  /tmp/holovoice-release-v0.3.0/holovoice-daemon-v0.3.0-*.tar.gz \
  /tmp/holovoice-release-v0.3.0/SHA256SUMS.txt
```

## 5. 旧 v0.2.0 资产处理（用户决策）

- 在旧 Release 正文顶部追加显著的「已被 v0.3.0 取代」说明并链接新 Release；明确标注 `holovoice-xr-v0.2.0-debug.apk` 为 debug 签名（包名带 `.debug`）、`holovoice-xr-v0.2.0-release-unsigned.apk` 为未签名，不建议商店/日常安装。
- 是否删除旧 APK 资产由用户决定（删除属外部写操作）；tag `v0.2.0` 保留作为历史基线。
- 若新 Release 发现阻断问题：不要复用 versionCode；修复后递增（如 4）并发布 `v0.3.1`，必要时把 `v0.3.0` 标记为 prerelease 或删除其资产。

## 6. 发布后真机签名链验证（T30 真机项，真机待验）

1. 头显安装新签名 release APK（用户执行）：`adb install holovoice-xr-v0.3.0-release-signed.apk`（本轮代理不运行 adb）。
2. 读回包名/版本/签名：`adb shell dumpsys package dev.holovoice.xr | grep -E versionName|versionCode` 与签名证书 SHA-256，确认与正式 keystore 指纹一致、非 debug 键。
3. 因签名与包名身份变化，release 与旧 debug 包数据不互通：重新配对、重新授权麦克风/相机、重新推送/下载模型路径按 T23/adb 脚本就绪。
4. 跑 [`DEVICE_ACCEPTANCE_CHECKLIST.md`](./DEVICE_ACCEPTANCE_CHECKLIST.md) 的 AC-00 与核心冒烟（AC-01/02/05/06/07 子集），确认签名链升级后功能正常；结果回写 PR #1 与私有 QA 笔记。
5. 商店侧上传与主体/合规提交属用户本人账户操作（待办第四节第 1、3 条），不在本 runbook 自动化范围。

## 7. 本轮 E 对 T30 的完成边界

- 已完成：签名构建与校验脚本、CI 签名 job、版本对齐规则与 Android 侧版本号、本 runbook 与发布说明模板、旧 Release 资产现状核对。
- 未完成（skipped/remaining）：正式 keystore 与 secrets（用户）、版本号最终决策与跨分区三处 bump 的合流、tag/Release/资产外部写（需授权）、头显签名链升级真机验证（真机待验）。
