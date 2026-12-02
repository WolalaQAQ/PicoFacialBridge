# 发布 PicoFacialBridge

[English](RELEASING.md) | **简体中文** · [README](../README_zh.md)

PicoFacialBridge 通过 GitHub Releases 分发正式签名的侧载 Release APK（`debuggable = false`），不上架 Google Play。官方 Release 构建使用保存在 GitHub Actions Secrets 中的固定持久化签名密钥，用户后续跨版本更新时可直接覆盖安装并保留偏好设置。

---

## 签名 Secrets 配置（维护者一次性配置）

打标签发布前，请在仓库的 **Settings → Secrets and variables → Actions** 中配置以下 Secrets：

| Secret | 用途 |
|---|---|
| `BRIDGE_KEYSTORE_BASE64` | Base64 编码的持久化 Release keystore（`.jks` / PKCS12） |
| `BRIDGE_KEYSTORE_PASSWORD` | keystore 密码（本地未单独指定 `BRIDGE_KEY_PASSWORD` 时同时用作密钥密码） |
| `BRIDGE_KEY_ALIAS` | keystore 内的密钥别名（默认 `bridge`） |

切勿将私有 keystore 或密码提交到代码仓库。未配置这些 Secrets 的普通分支推送与 Pull Request 仍会自动运行全部主机测试、lint 和 debug 构建检查。

---

## 发布前检查清单

在打 tag 之前，请先完成以下三项准备：

1. 在 `bridge/build.gradle` 中更新 `versionName` 并递增 `versionCode`。
2. 在 `CHANGELOG.md` 和 `CHANGELOG_zh.md` 中分别添加对应的 `## [<版本>]` 章节。
3. 提交并推送全部代码更改（包含 [`.github/workflows/android.yml`](../.github/workflows/android.yml)）。

> [!IMPORTANT]
> 标签必须严格等于 `v` + `versionName`（例如 `v0.8.0`），中英文更新日志都必须包含非空的 `## [<版本>]` 章节，且上述签名 Secrets 已配置。任一条件不满足时，工作流会在创建 Release 前自动中止。

---

## 打标签并自动发布

在发布提交上创建并推送附注标签：

```powershell
git tag -a v0.8.0 -m "PicoFacialBridge v0.8.0"
git push origin v0.8.0
```

- 常规标签（如 `v0.8.0`）会发布为正式 Release。
- 带连字符后缀的标签（如 `v0.8.0-rc.1`）会自动标记为 **Pre-release**。

### CI 发布前自动校验步骤

**Android CI and Release**（`.github/workflows/android.yml`）按顺序执行两个任务：

1. **`build`（`ubuntu-24.04`，JDK 17，Android SDK 35 / build-tools 35.0.0 / NDK 26.1.10909125 / CMake 3.22.1）：**
   - 运行 `bash tests/run-host-tests.sh`
   - 运行静态契约检查（`test_ui_dashboard.py`、`test_inspector_frames.py`、`test_rootless_boundary.py`）
   - 运行 `tests/check-translations.ps1`
   - 将持久化签名 keystore 解码到 `$RUNNER_TEMP`（构建结束后在 `always()` 步骤中立即删除）
   - 执行 `./gradlew :bridge:assembleDebug :bridge:assembleDebugAndroidTest :bridge:lintDebug :bridge:assembleRelease :bridge:lintRelease`
   - 运行 `tests/test_apk_distribution.py`、`apksigner verify`、`zipalign -c 4` 以及 `aapt dump badging`，核对 Release APK 为非 debuggable 且 `versionName` 与发布标签一致
2. **`publish`（使用 `GITHUB_TOKEN` 的 `contents: write` 权限）：**
   - 从 `CHANGELOG.md` 与 `CHANGELOG_zh.md` 提取对应版本说明写入 Release Notes
   - 生成 `SHA256SUMS.txt`，先创建草稿 Release 并上传全部附件，附件就绪后再转为公开

### 发布的 Release 附件

| 附件 | 说明 |
|---|---|
| `PicoFacialBridge-v<版本>-arm64-v8a-release.apk` | 适用于 PICO 4 Pro（`arm64-v8a`）的正式签名 Release 侧载 APK |
| `SHA256SUMS.txt` | APK 与许可声明文件的 SHA-256 校验和 |
| `LICENSE` | MIT 许可证全文 |
| `THIRD_PARTY_NOTICES.md` | 保留的上游项目版权声明 |

普通分支推送和 Pull Request 也会生成两份保留 14 天的 Actions 构建产物：`android-build`（有签名 Secrets 时包含 `PicoFacialBridge-release.apk`，否则包含 `PicoFacialBridge-debug.apk`，并附带 `PicoFacialBridge-debug-androidTest.apk`、`LICENSE` 与 `THIRD_PARTY_NOTICES.md`）以及 `android-lint`。其中 `androidTest` APK 仅供开发测试，不是用户安装包。

---

## 重试或手动触发发布

需要重试失败任务，或为已有标签刷新附件时：

1. 打开 **Actions → Android CI and Release → Run workflow**（要求工作流已存在于默认分支）。
2. 在 `tag` 输入框填写已有标签（例如 `v0.8.0`）；留空则仅运行 CI 检查而不发布。

手动触发时，工作流始终检出并构建指定标签，而非当前所选分支。如果对应 Release 已存在，工作流会覆盖同名附件（`--clobber`）并保留原有说明，因此该 Release 需保持可修改状态（未锁定 / 非 immutable）。

仓库或组织设置需允许运行 Actions，并允许 `publish` 任务获取 `contents: write` 权限。

---

## 本地构建

按照 [README_zh.md](../README_zh.md#从源码构建) 配好 JDK 17 与固定版本的 Android SDK 依赖后执行：

```powershell
# 本地开发与真机 UI 测试（debug 构建）
.\gradlew.bat :bridge:assembleDebug
adb install -r .\bridge\build\outputs\apk\debug\bridge-debug.apk

# 本地正式签名 Release 构建
$env:BRIDGE_KEYSTORE_FILE = "path\to\release.jks"
$env:BRIDGE_KEYSTORE_PASSWORD = "<password>"
$env:BRIDGE_KEY_ALIAS = "bridge"
.\gradlew.bat :bridge:assembleRelease
adb install -r .\bridge\build\outputs\apk\release\bridge-release.apk
```
