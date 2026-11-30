# MP工作台 发布更新源

普通 Mika 构建继续查询 `wangzan101/Mika`。MP工作台可查询其配置的公开 GitHub 仓库，但只接受 `mp-v` 开头的 Release 标签；未配置仓库或仓库没有 MP Release 时，更新检查不会把 Mika Release 当成 MP工作台更新。

```sh
./gradlew :app:assembleWorkspace -PmpReleaseRepository=https://github.com/upengfei/Mika -PmpVersionCode=40
```

配置值只接受 `https://github.com/OWNER/REPOSITORY`。MP工作台从该仓库的 GitHub Releases 列表选择最新的 `mp-v*` 发布。发布附件需要包含 APK；安装时仍校验下载地址的仓库路径、APK 包名、版本和签名。后续版本必须使用与已安装 MP工作台相同的签名密钥。

`workspace` build type 目前继承本地 debug 签名，适合开发和设备验收。正式分发前，GitHub Actions 必须使用与已安装 MP工作台相同的签名密钥生成后续 APK。若换签名，Android 会拒绝覆盖安装，用户只能卸载旧版后重装并丢失本机数据。

## Fork 配置

仓库：`https://github.com/upengfei/Mika`。源码镜像保留在 `main`，MP工作台改动放在 `mp-workspace`。将 `mp-workspace` 设为 fork 的默认分支，GitHub 才会按计划触发该分支里的定时工作流；`main` 仍只保存 Mika 上游镜像。首次启用前，在 fork 的 Settings → Secrets and variables → Actions 添加 `MP_SIGNING_KEYSTORE_BASE64`、`MP_SIGNING_STORE_PASSWORD`、`MP_SIGNING_KEY_ALIAS` 和 `MP_SIGNING_KEY_PASSWORD`。这些值必须来自当前手机已安装 MP工作台所用的签名密钥；签名密钥另存加密离线备份，不要提交到 Git。

**MP workspace upstream candidate** 每六小时发现一个 Mika 稳定标签，并可手动指定标签。它在临时检出中尝试合并，运行单测、构建工作区候选 APK，并通过模拟器检查测试首页。通过后上传候选 APK，在 Actions 摘要记录使用的 MP 提交、上游标签与提交号。出现冲突时摘要列出冲突文件。合并候选需通过测试工作台主流程验收后，才进入 `mp-workspace`。

**MP workspace signed release** 从 `mp-workspace` 手动触发，检查触发时提交仍是分支最新提交，再构建已验收的 MP 版本。发布说明记录 `mp-mika-baseline.txt` 中的 Mika 基线和本次 MP 集成提交。维护者在集成新的完整 Mika 基线时更新该文件。当前基线为 `v0.1.45`，已移植 `v0.1.52` 的无障碍手势与截图超时修复。

发布前会运行 `:core:test`、`:app:testDebugUnitTest`，用既有签名构建 workspace APK，并在 Android 模拟器验证测试首页的项目、用例和报告入口；全部通过后才推送分支并创建带 `mp-v` 前缀的 Release。`mp-version-code.txt` 为 MP 包单独递增版本码，即使 Mika 上游提交没有改版本号，也能覆盖安装。普通 Mika 构建和更新 API 不变。
