# 鲶鱼电池（Catfish Battery）

面向吉利纯电车机（银河 E5 / `E245`、EX5 等）的独立只读电池监控应用：实时电池包状态、3D 单体与温度示意图、电耗统计、充电曲线、充电历史与费用核算、电池健康（SOH）、全量信号透明查看，以及支持 **EVCC 开放 API（自动回退）** 与 **自有通道** 的双数据通道管理。界面默认中文，可在设置中随时切换中/英文。

![状态页](docs/screenshots/status.png)

> **Fork 说明**：本仓库（[`suyunkai/CatfishBattery`](https://github.com/suyunkai/CatfishBattery)）基于上游 [`Antony-12s/CatfishBattery`](https://github.com/Antony-12s/CatfishBattery)（Apache License 2.0）进行独立维护与功能增强（由 `@四十六` 维护），重点强化了银河 E5（`E245`）实车适配、中文体验、BMS CAN 电量/SOH 与 **EVCC 开放 API 双通道自动回退**。所有上游版权声明与 [NOTICE](NOTICE) 均完整保留。

| 项目 | 说明 |
|---|---|
| **包名** | `com.catfish.battery` |
| **当前版本** | `1.9.0`（`versionCode` 27） |
| **系统要求** | Android 11+（`minSdk 30`），针对 2560×1600 车机横屏布局适配（自动避让顶部状态栏与底部空调栏） |
| **车辆访问策略** | **严格只读**，不向车机发送任何 VHAL / APVP / EVCC 写入或控制指令 |
| **支持与验证车型** | **银河 E5（`E245`，116 / 118 / 134 串电池包）**：已在 `E245` 2.5.0 实车与 E245 N5 模拟器完成 `1.9.0` 验证（含 EVCC 开放 API 与自有 CAN 回退）。**EX5（`e245`）**：上游已实车验证至 `1.6.6`。**EX5 EM-i（`p145`） / EX2（`e22/p22`）**：已支持自动识别，暂未实车验证 |
| **语言** | 中文（默认） / English，可在「设置 › 车辆与语言」切换 |
| **正式发布签名（本分支）** | `9ba0cfc4…e7d2`（完整 SHA-256 见下方[签名与校验](#签名与校验)） |

应用会自动识别车型与电池包规格：通过 `Build.MODEL` 识别车型（`E245` = 银河 E5，`Geely EX5` = EX5），通过 BMS 单体帧数与 `HvBattCap` 实时读取串数和额定容量；若识别有误可在「设置 › 车辆与语言」中手动指定。

---

## 功能总览

应用顶部包含 **7 个主标签页**：

1. **状态（Status）**
   - 保留原版 1180×470 3D 电池包示意图、12 路温度传感器锚点与能量流路径，支持一键切换 **示意图 / 单体矩阵** 视图（显示全部 116 / 118 / 134 串电压、最高/最低单体与压差）。
   - 展示实时高压电压、电流、功率、负载分解（电机、座舱空调、电池热管理、其他）、DC-DC 转换效率与 12 V 蓄电池状态、标称/可用/剩余容量条、续航卡片（标称 / 动态 / 真实估算）以及 24 小时 SOC 趋势。
2. **电耗（Energy use）**
   - 按里程与时间维度统计行驶电耗、综合电耗（含驻车）、驻车耗电与行程记录。
3. **充电（Charging）**
   - ![充电页](docs/screenshots/charging.png)
   - 查看 1 小时 / 6 小时 / 24 小时 / 7 天 / 30 天内的 SOC 与功率曲线、充电区间高亮，以及近期充电记录（起止 SOC、充入电量与峰值功率）。
4. **历史（History）**
   - ![历史页](docs/screenshots/history.png)
   - 按月份汇总每次充电记录，支持关联充电桩电价、充电后手动填写**实付金额与充电桩度数**（用于统计真实充电损耗与实付单价），并与月度预算对比。
5. **健康（Health）**
   - 追踪 BMS 报告的 SOH 与可用总电量趋势；支持通过 CAN `0x293 HvBattEgyCdn` 读取，以及在驻车（严格校验 P 挡）时通过只读诊断通道读取 BECM SOH（DID `0x496D`）。
6. **数据（Data）**
   - 将车辆上报的全部实时数值、当前数据通道、每项数据的来源信号及计算方式以表格形式完全公开，缺失值如实显示 `--`，绝不编造读数；支持导出当前数据（CSV）与全部历史（JSON）。
7. **设置（Settings）**
   - ![设置页](docs/screenshots/settings.png)
   - **车辆与语言**：车型识别、电池包 BMS 摘要、中英文切换。
   - **数据连接（1.9.0 新增）**：在 **EVCC 开放 API（自动回退）**（默认）与 **自有通道** 之间即时切换；查看 EVCC 连接状态、协议版本、权限预设、活跃属性源，一键跳转 EVCC 授权或手动重连；实时监控自有通道状态（VHAL / APVP / CAN）与全部 28 项核心属性的**属性链接状态**（`EVCC · <源>`、`回退 · 自有通道`、`自有通道`、`不可用` 及当前实时值与信号来源）。
   - **地区、偏好、充电桩与电价**：内置多地区及中国公共充电参考电价，支持峰谷分时电价、交直流默认桩、充放电损耗、月预算与充电提醒。
   - **累计与清零 / 关于**：手动二次确认清零或按月/每 N 月自动清零累计（绝不删除充电历史与设置）；关于页展示版本、构建时间、Commit 与签名指纹。

> 注：上方配图保留自上游版本（已裁去车机状态栏）；后续如需更新截图，请确保不含个人隐私或车架号等敏感信息。

---

## 数据通道与工作原理

为兼顾不同车机固件与多源属性链路，应用自 `1.9.0` 起内置**双数据通道架构**（全链路严格只读）：

1. **EVCC 开放 API（自动回退）（默认）**
   - 通过纯 Java 只读 Binder 协议连接车机已安装的 `com.kooo.evcc`（`com.kooo.evcc.evccapi.BIND`），批量订阅电池与车辆属性，自动复用 EVCC 已打通的各类数据源（如 VHAL、APVP、CAPI、AdaptAPI、SOA、Geely CAPI/AIDL、ECARX_VHAL、YFVE、CAN 等）。
   - **逐项自动回退**：若 EVCC 未安装、未开启开放 API、未授权、断连、某个属性源未开启，或某项属性在 EVCC 中缺失/未初始化/越界，应用会**针对该属性自动无缝回退到自有通道**，其余属性继续走 EVCC（例如在实车上 EVCC 未开 CAN 时，25 项走 EVCC、剩余电量/可充入电量/SOH 3 项自动回退至自有 CAN，28 项全量在线）。
   - 首次使用请在「设置 › 数据连接」点击 **前往 EVCC 授权**，为 `鲶鱼电池 (com.catfish.battery)` 勾选 **只读（`READ_ONLY`）** 权限并保存，返回应用后自动完成连接。
2. **自有通道**
   - 直接读取车机本地只读接口：VHAL gRPC（`localhost:40004`）、APVP gRPC（`localhost:40005`）、Android `CarPropertyManager` 及本地 CAN MQTT（`canspi`，`127.0.0.1:1883`）。
   - 切换为自有通道后，EVCC 开放 API 立即断开以节省资源。

后台前台服务每 10 秒记录一次电池与充电状态并支持开机自启；应用完全独立于 Custom Profiles（CF），不修改任何车辆配置。

---

## 安装与升级

请从本仓库的 [Releases](https://github.com/suyunkai/CatfishBattery/releases) 下载对应版本的 APK 与 `SHA256SUMS`（APK 仅作为 Release 资产发布，不提交到 Git 源码树）。

请在**驻车状态**下通过 `adb install -r` 覆盖安装到当前活跃的 Android 用户（如银河 E5 / EX5 常见的 `user 11`）：

```sh
# 查看当前活跃用户编号（常见为 10 或 11）
adb shell am get-current-user

# 覆盖安装（保留既有充电历史、设置与 EVCC 授权）
adb install -r --user 11 catfish_battery_1.9.0_release.apk
```

> **重要提醒**：**切勿通过卸载或清除应用数据来解决签名不一致问题**，否则会永久删除本地保存的充电历史与电价配置。

部分早期固件（如 Firmware 1.3）在 `verifier_verify_adb_installs` 为 `1` 时会拒绝 ADB 安装（`INSTALL_FAILED_VERIFICATION_FAILURE`），可在安装前临时设为 `0` 并在同一脚本中恢复原值。

---

## 构建、测试与签名

### 本地构建

环境要求：JDK 17+（已验证 JDK 17 / 21）、Android SDK（含 Platform 33）及访问 Gradle 依赖的网络。仓库已自带 Gradle Wrapper（8.14.4）。

```sh
export ANDROID_HOME="$HOME/Library/Android/sdk"   # Linux 常见为 "$HOME/Android/Sdk"
export JAVA_HOME="$(/usr/libexec/java_home -v 17)" # Linux 指向本地 JDK 17/21 路径

./gradlew :battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease
```

构建产物：`battery/build/outputs/apk/release/catfish_battery_<version>_release.apk`。
UI 布局与模拟器检查工具说明见 [battery/tools/README.md](battery/tools/README.md)。

### 签名与校验

- **本分支（`suyunkai/CatfishBattery`）正式 Release 签名证书 SHA-256**：
  ```text
  9ba0cfc4cc9c1dba3fb9a7d42b02513ebddba6757daeae7667fa70e64ddae7d2
  ```
  在应用内「设置 › 关于 › Signer」中显示为 `9ba0cfc4…e7d2`（独立 4096-bit 正式发布密钥）。
- **与旧版/上游签名区别**：
  - 上游 `Antony-12s/CatfishBattery` 的发布签名为 `77ed0ffb…7e46`；本分支早期内部测试包使用过开发机调试签名 `a667e7ae…3870`。
  - 首次从上游或早期调试签名迁移到本分支正式签名（`9ba0cfc4…e7d2`）时，请先在「设置 › 累计与清零 › 导出全部历史」备份数据后再卸载重装一次；之后所有正式版均可直接 `adb install -r` 无损覆盖升级。
- **私钥安全与 CI 自动签名发布**：签名私钥**绝不提交至 Git 仓库**。本仓库通过 [`.github/workflows/release.yml`](.github/workflows/release.yml) 结合 GitHub Repository Secrets 自动使用正式签名 `9ba0cfc4…e7d2` 打包并校验指纹后发布至 Releases；外部开发者本地开发无需正式私钥，直接使用默认 debug keystore 编译测试并提交源码 PR 即可（详见 [CONTRIBUTING.md](CONTRIBUTING.md#3-关于-apk-签名与发布)）。

---

## 车型支持矩阵

| 车型 | 平台代号 | 分级 | 验证状态 | 说明 |
|---|---|---|---|---|
| **银河 E5** | `E245` | Tier 0 / Tier 1 | **L3 实车已验证** | `E245` 2.5.0 实车与 E245 N5 模拟器已验证 `1.9.0`（EVCC 开放 API + 自有 CAN 自动回退，116/118/134 串自动识别） |
| **吉利 EX5** | `E245` | Tier 0 | **L3 实车已验证（至 1.6.6）** | 与银河 E5 同平台，上游已实车验证至 `1.6.6` |
| **吉利 EX5 EM-i** | `P145` | Tier 2 | **L1 仅识别** | 已支持 `Build.PRODUCT` / `Build.MODEL` 识别与固件 APVP 表解析单测，待实车验证 |
| **吉利 EX2** | `E22` / `P22` | Tier 2 | **L1 仅识别** | 已支持平台/车型识别，待实车验证 |

> 想要适配新车型？请先阅读 [**新增车型开发指南（docs/ADDING_A_VEHICLE.md）**](docs/ADDING_A_VEHICLE.md)，按四层架构规范与车型分级接入（优先通过 **EVCC 开放 API** 接入，零侵入主仓 UI）。

---

## 验证记录（1.9.0）

构建通过、模拟器验证与实车验证分别记录：

- **构建 / 单元测试 / Lint**：`./gradlew :battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease` 通过 — **322 项单元测试全部通过（0 失败）**，`lintRelease` 0 错误。
- **模拟器端到端验证（E245 N5 VM，EVCC 3.5.30）**：验证日/夜间模式、默认 EVCC 开放 API 与自有通道切换、未授权回退、EVCC 授权跳转、`READ_ONLY` 握手订阅（58 项）、状态页 3D 示意图及数据页。
- **实车验证（银河 E5 `E245` 2.5.0，user 11，EVCC 3.5.30）**：`adb install -r` 无损升级验证通过（既有设置与 24h 历史保留）；EVCC `READ_ONLY` 握手后 25 项走 EVCC（含 116/116 单体、12/12 温度、车机 SOC、里程、续航），3 项 CAN 指标（剩余电量、可充入电量、SOH）自动回退至自有 `canspi`，28/28 全部在线且 logcat 无异常。

---

## 参与开发与贡献

欢迎提交 Issue 与 Pull Request！开始前请阅读：

- [**AGENTS.md**](AGENTS.md)：给 AI 编程助手（Claude Code / Codex / Cursor 等）与贡献者的项目红线、架构边界与验证纪律；
- [**docs/ADDING_A_VEHICLE.md**](docs/ADDING_A_VEHICLE.md)：新增车型分级标准、四层隔离规范、信号适配步骤与反模式清单；
- [**CONTRIBUTING.md**](CONTRIBUTING.md)：本地开发环境、CI 签名发布流程与 PR 提交检查清单。

---

## 项目结构

| 路径 | 说明 |
|---|---|
| `battery/src/main/java/com/catfish/battery/` | 应用源码：VHAL / APVP / CAN / EVCC 通道读取、后台记录、7 个原生页面与绘图组件 |
| `battery/src/test/java/com/catfish/battery/` | JVM 单元测试（含只读策略检查 `ReadOnlyPolicyTest`、多语言检查 `I18nStringsTest` 等） |
| `battery/tools/` | 页面导出、布局检查、模拟器 QA、只读 CAN / BECM 诊断脚本 |
| `.github/workflows/` | GitHub Actions CI（单测/构建/Lint）与加密 Secrets 自动签名 Release 流水线 |
| `docs/ADDING_A_VEHICLE.md` | 新增车型开发指南与架构守则 |
| `docs/screenshots/` | README 展示截图 |
| [CONTRIBUTING.md](CONTRIBUTING.md) | 开发者指南、代码规范、签名策略与 PR 提交流程 |
| [AGENTS.md](AGENTS.md) | 面向贡献者与 AI Agent 的仓库核心红线与约束 |
| [DECISIONS.md](DECISIONS.md) | 产品范围与架构设计决策记录 |
| [LICENSE](LICENSE) | Apache License 2.0 |
| [NOTICE](NOTICE) | 版权归属、上游原作者致谢与第三方依赖声明 |
| [NOTICE.md](NOTICE.md) | 源码溯源记录 |

---

## 开源协议与二次开发署名要求

本项目遵循 [Apache License 2.0](LICENSE) 开源协议。

- 原作者版权：Copyright 2026 Antony-12s（[`Antony-12s/CatfishBattery`](https://github.com/Antony-12s/CatfishBattery)）
- 本分支维护者：`@四十六`（[`suyunkai/CatfishBattery`](https://github.com/suyunkai/CatfishBattery)）

基于本仓库进行**二次开发、再分发或发布衍生版本**时，请务必遵守以下要求：

1. **保留来源与协议文件**：完整保留 [LICENSE](LICENSE)、[NOTICE](NOTICE)、[NOTICE.md](NOTICE.md) 以及上游 [`Antony-12s/CatfishBattery`](https://github.com/Antony-12s/CatfishBattery) 与本仓库 [`suyunkai/CatfishBattery`](https://github.com/suyunkai/CatfishBattery) 的项目来源链接。
2. **保留现有作者署名**：保留原作者 `Antony-12s` 与本分支维护者 `@四十六` 的署名（包括「设置 › 关于」中的展示项）。
3. **保留现有打赏码**：保留「设置 › 关于」中现有作者的打赏二维码（`SettingsPage.KOFI_URL` 与 `SettingsPage.FORK_ALIPAY_URL`），不得删除、隐藏或替换（如需增加二次开发者的赞助码，仅可在完整保留原有打赏码的前提下追加展示）。
