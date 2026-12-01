# 参与开发与提交指南（CONTRIBUTING）

感谢你关注并准备为 **鲶鱼电池（Catfish Battery）** 贡献代码！本指南说明本地开发、测试要求、安全红线、APK 签名规则以及 Pull Request 提交流程。

---

## 1. 核心原则与红线

在修改代码前，请先阅读：
- [AGENTS.md](AGENTS.md)：面向人类贡献者与 AI 编程助手（Claude Code / Codex / Cursor 等）的项目硬性红线与架构边界；
- [docs/ADDING_A_VEHICLE.md](docs/ADDING_A_VEHICLE.md)：**新增车型必读指南**（车型分级、四层隔离架构、信号适配步骤与反模式清单）；
- [DECISIONS.md](DECISIONS.md)：历史架构与产品决策记录。

请始终遵守以下底线：

1. **保持独立应用**：本仓库是独立的 `com.catfish.battery` 应用（纯 Java，无 Kotlin 依赖），不要引入 Custom Profiles（CF）的其余模块。
2. **保留核心界面骨架**：
   - 保留原版 1180×470 3D 电池包示意图、12 路温度传感器锚点、能量流路径及 **示意图 / 单体** 切换。
   - 保留顶部导航栏，内容区必须完整避让车机顶部状态栏与底部空调栏，严禁遮挡车辆控制。
3. **严格只读，绝不写车**：
   - 严禁向 VHAL、APVP、CarPropertyManager、CAN 或 EVCC 开放 API 发送任何车辆属性写入、控制动作或特权 Shell 请求。
   - 单元测试 [`ReadOnlyPolicyTest.java`](battery/src/test/java/com/catfish/battery/ReadOnlyPolicyTest.java) 会静态扫描源码，任何写接口调用都会导致测试失败。
4. **真实数据原则**：
   - 车辆未上报或无效的指标一律显示 `--` / `不可用`，绝不在生产代码中写入假数据或将模拟器/夹具截图当作实车数据。
5. **保护用户数据**：
   - 更新与测试必须保留既有充电历史与设置；未经用户明确同意，严禁执行卸载、清除数据或重启车机。
6. **中英文同步**：
   - 应用内新增的用户可见英文文案必须在 [`I18nStrings.java`](battery/src/main/java/com/catfish/battery/I18nStrings.java) 中补充对应中文翻译；[`I18nStringsTest.java`](battery/src/test/java/com/catfish/battery/I18nStringsTest.java) 会自动校验遗漏项。
7. **保留来源、现有作者署名与打赏码**：
   - 二次开发或提交 PR 时，必须完整保留项目来源（`Antony-12s/CatfishBattery` 与 `suyunkai/CatfishBattery`）、现有作者署名（`Antony-12s` 与 `@四十六`）以及「设置 › 关于」中的现有打赏码（`SettingsPage.KOFI_URL` 与 `SettingsPage.FORK_ALIPAY_URL`），严禁删除、清空或替换。
8. **禁止提交敏感文件与构建产物**：
   - 严禁提交签名私钥（`*.keystore` / `*.jks` / `*.p12` / `*.key`）、凭据、APK 二进制文件（`*.apk`）以及含车架号/里程/电价等个人信息的实车抓包与截图。

---

## 2. 开发环境与构建

### 环境要求

- **JDK**：JDK 17 或 JDK 21（Gradle `compileOptions` 为 Java 17）
- **Android SDK**：需安装 `platforms;android-33` 与对应 `build-tools`
- **Gradle**：直接使用仓库自带的 `./gradlew`（Gradle 8.14.4）

### 常用命令

```sh
export ANDROID_HOME="$HOME/Library/Android/sdk"   # Linux 常见为 "$HOME/Android/Sdk"
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"

# 1. 运行全部 JVM 单元测试（不依赖 Android 设备）
./gradlew :battery:testDebugUnitTest

# 2. 编译 Release APK 并执行 Android Lint（提交 PR 前必跑）
./gradlew :battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease
```

产物输出位置：`battery/build/outputs/apk/release/catfish_battery_<version>_release.apk`。

### 架构速览

| 模块 | 关键文件 | 职责 |
|---|---|---|
| 数据通道与信号 | `EvccApiProtocol.java`, `EvccApiChannel.java`, `VhalStream.java`, `ApvpBatteryStream.java`, `CanSpiDecoder.java`, `CarSignals.java`, `VehicleBatteryReader.java`, `PackEnergy.java` | 只读采集各通道信号；EVCC 开放 API 模式下按属性优先取 EVCC，缺失时自动回退自有通道 |
| 后台服务与存储 | `BatteryDataHub.java`, `BatteryService.java`, `BatteryLogger.java`, `EnergyLedger.java`, `SohRecorder.java`, `BatterySettings.java` | 10 秒轮询落盘、充电会话统计、SOH 记录与本地配置持久化 |
| 页面与交互 | `BatteryActivity.java`, `StatusPage.java`, `EnergyPage.java`, `ChargingPage.java`, `HistoryPage.java`, `HealthPage.java`, `DataPage.java`, `SettingsPage.java` | 原生 7 标签页 UI、3D 示意图/单体视图、数据导出与设置项 |
| 国际化与格式 | `I18n.java`, `I18nStrings.java`, `UiFormat.java`, `DataSheet.java` | 中英文映射、数值格式化与数据页/CSV 表格生成 |

---

## 3. 关于 APK 签名与发布

请所有贡献者务必了解本项目的签名机制：

1. **为什么不能把正式签名私钥放进 Git 仓库？**
   - 正式签名私钥一旦公开，任何人都可以用同一签名编出恶意 `com.catfish.battery` APK，直接覆盖安装到车主车机并**劫持用户已授予的 EVCC 开放 API 权限与本地充电记录**。
   - 同时，[AGENTS.md](AGENTS.md) 与 `.gitignore` 明确禁止任何私钥进入 Git 仓库。
2. **开发者如何本地调试与提交代码？**
   - **提交 PR 只需要提交源代码与单元测试**，不需要正式签名私钥，也不要在 PR 中附带编译好的 APK。
   - 本地开发时，Gradle 默认使用你本机的 `~/.android/debug.keystore` 签名，可在模拟器或测试机上自由编译、安装与调试。
   - 注意：因为每台开发机的 debug keystore 指纹不同，你本地编出的 APK **不能直接 `adb install -r` 覆盖**使用正式版签名的车机安装；如需在自己车上临时自测，请使用专用测试环境或模拟器，切勿通过卸载正式版来覆盖安装（以免丢失历史数据）。
3. **正式版本如何保持统一原始签名（GitHub Actions Secrets 自动化发布）？**
   - 本分支面向车主的正式 Release APK 统一通过 [`.github/workflows/release.yml`](.github/workflows/release.yml) 由 GitHub Actions 自动编译、测试、Lint 并签名发布至 [GitHub Releases](https://github.com/suyunkai/CatfishBattery/releases)。
   - 维护者在仓库 **Settings › Secrets and variables › Actions** 中配置以下加密 Secrets（私钥永不入库）：
     - `SIGNING_KEYSTORE_BASE64`：原始发布 keystore 的 Base64 编码
     - `SIGNING_KEYSTORE_PASSWORD`：keystore 密码
     - `SIGNING_KEY_ALIAS`：密钥别名
     - `SIGNING_KEY_PASSWORD`：密钥密码
   - `battery/build.gradle` 会优先读取环境变量 `CATFISH_KEYSTORE_PATH` / `CATFISH_KEYSTORE_PASSWORD` / `CATFISH_KEY_ALIAS` / `CATFISH_KEY_PASSWORD`；本地开发未设置时自动回退到本机 `~/.android/debug.keystore`，无需任何额外配置即可直接编译。
   - 发布流水线在上传前会自动用 `apksigner` 校验产物的证书 SHA-256 指纹必须等于正式发布签名：
     ```text
     9ba0cfc4cc9c1dba3fb9a7d42b02513ebddba6757daeae7667fa70e64ddae7d2
     ```
   - 所有车主只需从 Releases 下载官方 APK 并执行 `adb install -r`，即可在保留历史、设置和 EVCC 授权的前提下持续无损升级。
4. **每个 PR 都会自动运行 CI 检查**：
   - [`.github/workflows/ci.yml`](.github/workflows/ci.yml) 在每次 PR 和 `main` 推送时自动执行 `./gradlew :battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease`。

---

## 4. 新增车型特别说明

如果你希望为新车型适配鲶鱼电池，**请务必先完整阅读 [docs/ADDING_A_VEHICLE.md](docs/ADDING_A_VEHICLE.md)**：

- 先确认你的车型属于 **Tier 0（同平台直接兼容）**、**Tier 1（推荐：通过 EVCC 开放 API 接入）**、**Tier 2（自有通道差异，需按平台隔离）** 还是 **Tier 3（架构不兼容，须先开 Issue 讨论）**。
- 严格遵循四层架构隔离：**禁止**在任何 UI 页面写 `if (model == XXX)`，**禁止**硬编码电池容量/串数查表，**禁止**覆盖或破坏现有银河 E5（`E245`）/ EX5 的 CAN DBC、APVP 或 VHAL 定义。
- 在 PR 中如实标注当前验证成熟度（`L1 仅识别` / `L2 模拟器或抓包` / `L3 实车已验证`）。

---

## 5. 提交 PR 前检查清单

在发起 Pull Request 之前，请逐项确认：

- [ ] 完整运行 `./gradlew :battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease`，所有单测通过且 `lintRelease` 0 错误。
- [ ] 如新增逻辑、协议解析或修复 Bug，已补充对应的 JVM 单元测试（`battery/src/test/java/com/catfish/battery/`）。
- [ ] 如新增用户可见文本，已在 `I18nStrings.java` 补充中文翻译并通过 `I18nStringsTest`。
- [ ] 如修改页面布局或绘制逻辑，已参考 [battery/tools/README.md](battery/tools/README.md) 完成日/夜间模式与 2560×1600 尺寸检查。
- [ ] 确认 `git status` 中不含任何 `.apk`、`.keystore`、`.jks`、`out/` 抓包或个人车机隐私数据。
- [ ] 保持更改聚焦，遵循现有提交风格（例如 `Catfish Battery x.y.z: ...` 或清晰的功能/修复描述）。

### PR 描述模板建议

请在 PR 描述中明确区分验证层级，不要混淆构建、模拟器与实车结论：

- **改动说明**：解决什么问题、改动了哪些模块。
- **构建与单测**：附上 `:battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease` 结果与通过用例数。
- **模拟器 / UI 验证**：如有界面改动，说明测试设备/分辨率与日夜间模式检查结果（若使用模拟器或夹具数据，请明确标注）。
- **实车验证**：是否已在实车验证（标注车型、固件版本及是否涉及 EVCC 开放 API）；未实车验证请如实写“未实车验证”。

---

## 6. 协议与二次开发要求

向本仓库提交贡献即表示你同意你的代码按 [Apache License 2.0](LICENSE) 协议开源。请勿删除或篡改仓库根目录的 [LICENSE](LICENSE)、[NOTICE](NOTICE)、[NOTICE.md](NOTICE.md)，并在任何二次开发或衍生分发中完整保留原始来源链接、现有作者署名（`Antony-12s`、`@四十六`）以及「设置 › 关于」中的现有打赏码（`KOFI_URL`、`FORK_ALIPAY_URL`）。
