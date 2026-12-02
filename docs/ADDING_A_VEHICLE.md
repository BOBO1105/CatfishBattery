# 新增车型开发指南与架构守则（Adding a Vehicle）

本文档说明如何在**不破坏现有架构、不影响已验证车型（银河 E5 / EX5）**的前提下，为 **鲶鱼电池（Catfish Battery）** 适配新车型。提交涉及新车型的 PR 前，请务必完整阅读并逐项自查。

---

## 1. 先理解现有四层架构（核心边界）

本项目刻意将“车型差异”严格限制在最底两层，确保全部 7 个页面与计算模型保持车型无关：

```text
┌─────────────────────────────────────────────────────────────────────────┐
│ Layer 4：纯模型、持久化与 7 个原生 UI 页面（严禁出现 if (model == XXX)）      │
│ StatusPage / EnergyPage / ChargingPage / HistoryPage / HealthPage /     │
│ DataPage / SettingsPage / PackSchematicView / CellsView / *Model        │
├─────────────────────────────────────────────────────────────────────────┤
│ Layer 3：统一物理量优先级链与单位归一化                                       │
│ CarSignals.java · VehicleBatteryReader.java · PackEnergy.java           │
├─────────────────────────────────────────────────────────────────────────┤
│ Layer 2：多源只读数据通道与协议适配器（车型信号差异的主要落点）                  │
│ EvccApiChannel.java (默认优先) · ApvpSignalConfig/ApvpBatteryStream ·    │
│ VhalStream · CarProps · CanSpiDecoder · BecmSoh/UdsPolicy               │
├─────────────────────────────────────────────────────────────────────────┤
│ Layer 1：车型识别与语义化能力画像（不做静态电池规格查表）                        │
│ VehiclePlatform.java (Build.PRODUCT) · VehicleProfile.java (能力与实测)  │
└─────────────────────────────────────────────────────────────────────────┘
```

### 三条铁律

1. **电池规格靠实测，不靠查表**：串数（`observeCells`）、额定容量 Ah（`observeCapacity`）、温度传感器数量（`observeSensorCount` / `observeSensorNumber`）、可用电量窗口（`observeUsableEnergy`）、表显 SOC 映射窗口（`observeSocWindow`）及标称续航估算（`observeRatedRemain`）一律从车辆实时信号学习，**严禁在代码里写“某车型 = 49.5 kWh / 116 串”之类的硬编码规格表**。
2. **UI 页面严禁按车型分叉**：不要在 `*Page.java`、`PackSchematicView` 或 `CellsView` 里写 `if (VehicleProfile.model() == Model.XXX)`。如新车型确实存在硬件/固件能力差异（例如不支持 BECM UDS、电芯化学体系为三元锂而非磷酸铁锂、默认币种不同），应在 `VehicleProfile` 中抽象为**语义化能力方法**（参考 `VehicleProfile.becmSohReadable()`），由页面按能力自适应。
3. **绝对不能破坏已有车型**：任何新增的信号名、VHAL/APVP ID、CAN DBC 帧位或 EVCC 选择器，**不得覆盖、篡改或降低**银河 E5（`E245`）与 EX5 现有信号的优先级与解码逻辑。

---

## 2. 车型划分标准（请先确认你的车型属于哪一类）

为了防止不同车机的私有协议把主仓搞乱，我们按**适配复杂度与侵入程度**将车型划分为 4 个等级（Tier）：

### Tier 0 — 同平台直接兼容车型（最低侵入）
- **特征**：与现有 `E245` / `EX5` 共享相同的 APVP/VHAL/CAN 信号体系，仅 `Build.MODEL`、电池串数或容量不同（例如银河 E5 440 / 530 / 610 km 不同电池包版本）。
- **改动范围**：通常**零业务代码改动**，仅需在 `VehicleProfile.Model` 与 `detectModel()` 中补充车型识别和单元测试。

### Tier 1 — 通过 EVCC 开放 API 接入的新车型（最推荐！）
- **特征**：车机已运行 EVCC，且电池/车辆数据通过 EVCC 管理的任一数据源暴露（如 `CAPI`、`ADAPT_API`、`SOA`、`GEELY_CAPI`、`GEELY_AIDL`、`ECARX_VHAL`、`YFVE`、`VHAL`、`APVP`、`CAN`），但车机本地未必有 `40004/40005` gRPC 或本地协议与 `E245` 不同。
- **改动范围**：
  1. `VehiclePlatform` + `VehicleProfile` 增加车型与平台识别；
  2. 在 `EvccApiChannel.BINDINGS` 中补充该车型的 EVCC 属性选择器（**必须按来源隔离或按活跃源条件订阅**）；
  3. 必要时在 `EvccApiChannel` / `CarSignals` 中补充单位换算与有效性范围检查；
  4. 补充纯 JVM 单元测试。
- **优势**：不新增脆弱的私有本地协议客户端，复用 EVCC 跨车型适配能力，对现有代码侵入极小、最容易通过 Review。

### Tier 2 — 同生态自有通道差异车型（受控扩展）
- **特征**：需要扩展自有通道（无 EVCC 时的离线/回退链路），例如：
  - APVP 信号表路径或信号名拼写不同（如 `P145` EX5 EM-i、`E22/P22` EX2）；
  - CAN（`canspi`）帧 ID、总线号或 bit 布局不同；
  - 电池化学体系不同（如三元锂 NCM 标称电压 3.65/3.7 V 而非磷酸铁锂 LFP 3.2 V）或单体结构体/模组划分规则不同。
- **改动要求**：
  - **必须按平台/车型显式隔离**（例如在 `CanSpiDecoder` 中按平台建独立信号表，禁止直接修改 `E245` 现有 `0x286/0x298/0x293` 常量）；
  - 必须提供完整的脱敏数据样例写入单元测试，证明新老车型互不干扰。

### Tier 3 — 架构不兼容车型（先提 Issue，禁止直接大改）
- **特征**：
  - 屏幕比例/交互与 2560×1600 横屏不兼容、需要推翻原 3D 示意图或顶部导航；
  - 必须依赖写车、注入或特权 Root 修改车机状态才能获取基础数据。
- **处理方式**：**先提交 GitHub Issue 讨论方案**，不要在未经讨论的 PR 中直接修改通用 UI 或破坏只读策略。

---

## 3. 验证成熟度分级（标注在 README 与 PR 中）

所有车型在文档与 PR 中必须如实标注当前成熟度，严禁夸大：

| 等级 | 标识 | 含义 |
|---|---|---|
| **L3** | 实车已验证（Car-verified） | 已在真车完成覆盖安装，所有核心信号、页面、日夜间模式与日志均经实车核验 |
| **L2** | 模拟器 / 抓包验证（Emulator / Log-verified） | 已在对应固件模拟器或真实离线抓包上通过单元测试与界面检查，尚未真车实测 |
| **L1** | 仅识别（Detected only） | 仅完成 `Build.MODEL` / `Build.PRODUCT` 识别，信号链路尚未在真车验证 |

---

## 4. 新增车型分步开发清单

### 第 1 步：采集只读基线信息（不上传隐私）

在目标车机（驻车状态、只读）确认以下信息，**注意脱敏，切勿把 VIN、个人里程截图或完整日志提交到 Git**：

1. **系统标识**：
   ```sh
   adb shell getprop ro.product.model
   adb shell getprop ro.product.name
   adb shell getprop ro.build.product
   adb shell getprop ro.build.version.sdk
   adb shell wm size
   adb shell am get-current-user
   ```
2. **可用数据通道与信号清单**：
   - 若车机装有 EVCC：在 EVCC 中查看已开启的属性源（`VHAL` / `APVP` / `CAPI` / `ADAPT_API` / `SOA` / `GEELY_CAPI` / `GEELY_AIDL` / `ECARX_VHAL` / `YFVE` / `CAN`）以及对应电池/车速/挡位/里程/续航属性的名称、数据类型、单位与驻车/行驶实测值。
   - 若计划支持自有通道：确认 `localhost:40004`（VHAL）、`localhost:40005`（APVP）、`/vendor/etc/transfers/libapvp/` 配置表及 `127.0.0.1:1883`（`canspi`）是否只读可达。
   - **同车型也要核对实际目录**：记录原厂进程使用的目录、EVCC 选源路径/来源、DBC 版本及 SHA-256；对比应用使用的全部信号及整张属性表。CAN 稳定 ID 不含倍率或位布局，同 ID 不代表解码含义未变，属性数量少也不自动代表连接故障。
   - 使用 `python3 battery/tools/audit-can-catalog.py old-gee.json current-gee.json --before-properties old-CAN.csv --after-properties current-CAN.csv --output out/can-audit/report.json` 对比缺项、变更和重复冲突。可选 `--references-java <file>` 审查文件中所有字面量 `refs.put`（包括该文件所有车型），`--native-java <file>` 审查独立 `Entry` 解码表。导出身份不匹配、冲突或原生定义不匹配返回 1；目录的正常增删仅报告，不把它自动当作故障。原始文件与报告留在忽略目录。
3. **重点核对单位与陷阱**（每一项都必须实测确认，不能猜！）：
   - **车速**：是 `m/s` 还是 `km/h`？（例如 E245 `PERF_VEHICLE_SPEED` 虽标称 km/h，实测为 `m/s` 需 `× 3.6`。）
   - **挡位枚举**：是否符合 Android `VehicleGear`（`P=4, R=2, N=1, D=8`）？若不同需在通道适配层映射回标准枚举，**不要改动 `CarSignals.GEAR_PARK` 语义**。
   - **电流方向**：放电为正还是充电为正？本应用约定**放电为正（`+A`）、充电/回收为负（`-A`）**。
   - **电量单位**：是 `Wh` 还是 `kWh`？`CarSignals.Q.ENERGY_LEFT` / `Q.USABLE` 统一使用 `Wh`。
   - **“死零”信号陷阱**：某些车机的 APVP/VHAL 会把未实现信号固定报为 `0`（如 E245 APVP 的 `HvBattEgyAvlDcha1 = 0`、VHAL 的 `EV_BATTERY_LEVEL = 0`）。必须加有效性校验，防止把死零当成 `0.00 kWh` 显示或阻断回退链！
   - **SOC 来源区分**：区分 BMS 真实 SOC（如 `HvBattSoc`）与仪表表显 SOC（如 `TYPE_EV_BATTERY_PERCENTAGE` / BMS 窗口映射）。

### 第 2 步：在 Layer 1 注册平台与车型

1. **[`VehiclePlatform.java`](../battery/src/main/java/com/catfish/battery/VehiclePlatform.java)**：
   - 仅从 `Build.PRODUCT` 匹配独立平台代号（正则边界 `(?<![a-z0-9])...(?![a-z0-9])`，防止子串误匹配）。
   - **不要**把 APVP 配置目录名或 `Build.MODEL` 写进 `VehiclePlatform`。
2. **[`VehicleProfile.java`](../battery/src/main/java/com/catfish/battery/VehicleProfile.java)**：
   - 在 `enum Model` 新增枚举项（含中文名、英文名、平台代号）。
   - 在 `detectModel(buildModel, buildProduct, vhalInfoModel)` 中按**先精确、后通用**的顺序添加匹配规则；确保不影响现有 `GALAXY_E5` / `EX5` / `EX5_EMI` / `EX2` 判定（尤其注意同平台衍生型号的区分）。
   - 如新车型有明确能力差异（如是否支持 BECM UDS、默认市场币种、电芯标称电压等），封装为独立能力方法（例如 `becmSohReadable()`、`cellNominalVoltage()`），不要泄露到页面层。
   - **严禁**添加静态“车型 -> 串数/容量/续航”查表。
3. **补充单测**：在 [`VehiclePlatformTest.java`](../battery/src/test/java/com/catfish/battery/VehiclePlatformTest.java) 与 [`VehicleProfileTest.java`](../battery/src/test/java/com/catfish/battery/VehicleProfileTest.java) 中补充正/反例测试。

### 第 3 步：在 Layer 2 接入信号通道

#### 路径 A：通过 EVCC 开放 API 接入（推荐）
修改 [`EvccApiChannel.java`](../battery/src/main/java/com/catfish/battery/EvccApiChannel.java)：
1. 在 `BINDINGS` 中为对应内部 key 添加新选择器（遵循 EVCC 协议规范：**每个 `PropertySelector` 只填 `id` 或 `name` 之一，不要同时填两者**，避免跨固件 ID 漂移导致匹配失败）。
2. **避免订阅膨胀与跨源污染**：
   - EVCC 单会话订阅上限为 `256` 项（`EvccApiProtocol.MAX_PROPERTY_SUBSCRIPTIONS`）。
   - 若某组信号仅属于特定数据源（如 `GEELY_CAPI` / `GEELY_AIDL` / `SOA` / `ADAPT_API` / `CAN`），必须像现有 `canSelectors` / `geelySelectors` 一样，在 `buildSelectors(states)` 中**仅当对应源活跃时才加入订阅列表**，并在 `reading()` 中保持明确的优先级顺序。
3. **数组与结构体解码**：
   - 若新车型单体电压或温度结构体格式与 `PA_HvBattCellUIInfo_Res` / `PA_HvBattCellTinfo_Res` 不同，应编写独立的纯函数解码器（可纯 JVM 单测），并按信号名/结构特征精确分派，绝不改动原有 `VehicleBatteryReader.decodeCells` 的 6 字节协议解析。
4. **补充单测**：在 [`EvccApiChannelTest.java`](../battery/src/test/java/com/catfish/battery/EvccApiChannelTest.java) 中覆盖新信号的解析、优先级与回退逻辑。

#### 路径 B：扩展自有通道（仅 Tier 2 需要时）
- **APVP**：
  - 优先通过 [`ApvpSignalConfig.java`](../battery/src/main/java/com/catfish/battery/ApvpSignalConfig.java) 动态从车机 JSON 配置表按名称查 ID；不要假设固件 ID 固定不变。
  - 新增信号到 [`ApvpBatteryStream.java`](../battery/src/main/java/com/catfish/battery/ApvpBatteryStream.java) 时，检查 `ApvpSignalConfigTest` 确保现有固件配置（`244520`、`263924`、`264133`）全部不受影响。
- **CAN（`canspi`）**：
  - [`CanSpiDecoder.java`](../battery/src/main/java/com/catfish/battery/CanSpiDecoder.java) 现有的 `Signal` 常量服务于 `E245`/`EX5`；如新车型帧 ID 或 bit 定义不同，必须定义独立的平台信号组并按平台/车型路由，**严禁直接修改现有常量**。
  - 保持纯只读 MQTT 订阅（严禁 publish）。
  - 未验证的原生布局不得仅凭车型名或“EVCC 缺属性”启用；按已验证目录/固件限定范围。逐项回退不依赖 EVCC 是否整体在线，缺帧、断线、失效/过期读数必须回到未知；记录实际来源，禁止用近似名称填补未经证明等价的物理量。覆盖独立连接、失效清值、切换车型与关闭后晚到结果的测试。FS12-A1 实例见[目录差异与回退审查](findings/2026-12-02-l6-native-can.md)。
- **BECM UDS**：
  - [`UdsPolicy.java`](../battery/src/main/java/com/catfish/battery/UdsPolicy.java) 是全仓安全门禁。默认只允许读 `0x1635` 的 `22 49 6D` 且必须经挂 P 挡守卫（`ParkGuardTest`）。若新车型不支持该中间件，直接在 `VehicleProfile.becmSohReadable()` 返回 `false`；如确需新增只读 DID，请先开 Issue 安全评审。

### 第 4 步：在 Layer 3 接入统一物理量链

修改 [`CarSignals.java`](../battery/src/main/java/com/catfish/battery/CarSignals.java) / [`VehicleBatteryReader.java`](../battery/src/main/java/com/catfish/battery/VehicleBatteryReader.java)：
- 确保所有新信号都换算为应用标准单位（`%`, `Wh`, `km`, `km/h`, `V`, `A`, `°C`, `mV`）。
- 显式过滤越界值、未初始化值与已知死零值；缺失时统一返回 `Double.NaN` / `null`。
- 检查「设置 › 数据连接」中的 `EvccApiChannel.buildPropertyRows(...)` 与「数据」页 [`DataSheet.java`](../battery/src/main/java/com/catfish/battery/DataSheet.java)，确保新来源能如实展示信号源名称与数值。

### 第 5 步：多语言、只读策略与全量验证

1. 若新增了任何用户可见英文字符串，必须在 [`I18nStrings.java`](../battery/src/main/java/com/catfish/battery/I18nStrings.java) 补全中文翻译。
2. 运行全量校验：
   ```sh
   ./gradlew :battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease
   ```
   确认 `ReadOnlyPolicyTest`、`I18nStringsTest`、`VehicleProfileTest`、`VehiclePlatformTest`、`EvccApiChannelTest`、`PackAdaptsTest` 及全部历史测试 100% 通过，`lintRelease` 0 错误。
3. 更新 [`README.md`](../README.md) 中的支持车型与成熟度表格（准确标注 L1 / L2 / L3，绝不虚标）。

---

## 5. 常见踩坑与反模式（PR Review 必拒项）

| 反模式（禁止） | 正确做法 |
|---|---|
| 在 `StatusPage` / `HealthPage` / `DataPage` 中写 `if (model == Model.NEW_CAR)` | 在 `VehicleProfile` 抽象语义能力方法，或把差异消化在 Layer 2/3 |
| 硬编码 `if (model == NEW_CAR) return 60.2; // kWh` | 从车辆实时观测串数、容量、可用电量窗口；缺失就显示 `--` |
| 直接修改 `CanSpiDecoder` / `ApvpBatteryStream` 里 E245 的帧 ID 或 bit 偏移 | 按平台/车型隔离信号表，保证 E245/EX5 现有单测零破坏 |
| 把 `EvccPropertySelector` 同时传 `id` 和 `name` | 只传其一（跨固件 ID 变化时只传 `name`，标准 AOSP VHAL 才传 `id`） |
| 接受未验证的 `0` 作为有效剩余电量 / 续航 / SOH | 结合范围下限与成对校验（如 `left + room >= 1000`），避免把死零当真值 |
| 为了适配新车型删除 3D 示意图、改动顶部导航或绕过 `ReadOnlyPolicyTest` | 严格遵守 [AGENTS.md](../AGENTS.md) 全部产品与安全红线 |
| 删除或替换现有作者署名（`Antony-12s` / `@四十六`）、仓库来源或「设置 › 关于」中的打赏码 | 二次开发必须完整保留现有来源、作者署名与打赏码（`KOFI_URL` / `FORK_ALIPAY_URL`） |
| 在 PR 中附带实车原始抓包文件、含 VIN 截图或 `.apk` / `.keystore` | 仅提取最小脱敏测试样例写入 `*Test.java` |

---

## 6. 新增车型 PR 提交核对清单

提交新增车型 PR 时，请在描述中附上以下信息：

- [ ] **车型分级**：明确标注属于 Tier 0 / Tier 1 / Tier 2，以及当前验证成熟度（L1 / L2 / L3）。
- [ ] **识别依据**：列出脱敏后的 `Build.MODEL`、`Build.PRODUCT`（以及可选的 `INFO_MODEL`）。
- [ ] **信号对照表**：列出新车型实际接通的通道（EVCC 源或自有通道）、关键信号名称、单位换算及缺失项说明。
- [ ] **隔离与回归保证**：说明未改动现有 E245 / EX5 行为的原因，以及新增的 JVM 单元测试清单。
- [ ] **验证结果**：分别列出本地构建/单测/Lint 结果、模拟器/UI 检查结果与实车验证结果（未实车验证请如实写明）。
