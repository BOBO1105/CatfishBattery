# 吉利银河星愿（E22H / IHU801G）只读信号审查与 EVCC CAPI 实车适配记录

- **日期**：2026-12-03
- **车型名称 / 代号**：银河星愿 / Geome Xingyuan（`E22H`，国内纯电 BEV）
- **平台与系统**：Android 9（API 28），ECARX E02 平台，`ro.product.name = IHU801G`，`ro.product.model = E22H`，ECARX 框架暴露给应用进程的 `android.os.Build.MODEL = E22H___7`（工程代号 + 配置后缀）
- **验证状态**：**驻车交流充电实车验证通过（只读）**；行驶动态工况、直流快充、V2L 对外放电、休眠唤醒重连待后续实车验收。

---

## 1. 硬件与数据通道现状

在实车上做严格只读探测后确认：

1. **无原生 gRPC / CAN 通道**：该车机不存在 `40004`（VHAL gRPC）、`40005`（APVP gRPC）或 `1883`（`canspi` MQTT）服务，且 `VehicleDiagIF` / UDS 诊断路径不适用。
2. **仅 EVCC 开放 API 的 `CAPI` 属性源可用**：车机运行的 EVCC 3.5.40 通过 RootService 连接 Android 9 `CarService` 暴露约 989 项 `CAPI` 属性（无 APVP、无 CAN DBC 映射）。
3. **无逐串单体 / 温感阵列 / BMS SOH / BMS 能量窗口信号**：审查全量 989 项 CAPI 属性与原厂 `CarService`、`AutoEnergy` 实现后确认，车机侧未向安卓域转发单体电压、多点温度传感器、BMS SOH、BMS SOC 窗口、剩余/可充入 Wh 或电池包额定容量；仅提供电池包平均温度（`0x287003A6`）与总电压/总电流/SOC 等包级核心遥测。

---

## 2. 机型识别与隔离边界

- **识别规则（`VehicleProfile.java`）**：匹配 `Build.MODEL` 为 `e22h` 或下划线配置后缀 `e22h_*`（实车观测到 ECARX 框架向 `Build.MODEL` 追加配置后缀如 `E22H___7`、`E22H___5`、`E22H___4`），以及中文/英文车型名 `星愿` / `xingyuan`。
- **隔离原则**：
  - 明确排除连字符后缀变体（如 `E22H-B1`，对标 EX2 / E245 架构），不进入本批 ECARX E02 CAPI 路线。
  - 不按 `Build.PRODUCT = IHU801G` 泛匹配，避免误认其他同车机平台车型。
  - 海外 `EX2`（`E22`）保持独立，不与 `E22H` 混淆。
  - 独立协议路线 `VehicleProfile.Route.E22H`，独立历史目录 `battery-history-e22h`，独立偏好命名空间 `e22h.`。
  - 在 `Route.E22H` 下关闭原生 `VhalStream` / `ApvpBatteryStream` / `PackEnergy` / `SohRecorder` 后台线程，避免无效重连日志。

---

## 3. ECARX Android 9 CAPI `areaId` 行为（实车关键发现）

结合 `CarService`（`VehiclePropModule`）、`AutoEnergy`（`CarEnergyManager`）以及实车 `CatfishEvccApi` 实时抓包，确认 E22H 的 CAPI 属性存在两类 `areaId`：

1. **`areaId = 0`（`VehicleArea.GLOBAL`）**：
   - 标准 Android VHAL 属性（`0x11600308`、`0x11600204`、`0x11600207`、`0x11400401`）以及由 `CarService` `VehiclePropModule` 转换后的标量属性（`0x287002A3` SOC、`0x287003A7` 电压、`0x287003A6` 均温、`0x28700337` 续航模式、`0x287002AD` 平均电耗等）均在 `areaId = 0` 实时推送。
2. **`areaId = 0x08000000`（`134217728`，ECARX `ZONE_ALL`）**：
   - 所有未经 `VehiclePropModule` 转换的原始 `byte[]` 厂商属性（电流、OBC 电压/电流、交流充电功率、充满剩余时间、12 V 电压、DC-DC 状态、插枪 CC/CP/CC2/V2L 信号、能耗显示 7 字节结构等）的实时 `onChangeEvent` 推送均发往 `areaId = 0x08000000`。
   - 对高频动态 `byte[]` 属性（如 `0x287002A1` 电池电流、`0x2870035B` 充电功率、`0x2870035C` 能耗显示），EVCC 在 `areaId = 0` 上保存的是早期静态缓存（实车观测到充电期间 `areaId = 0` 停留在旧值 `2.6 A` / `0.0 kW`，而 `areaId = 0x08000000` 实时推送 `-10.0 A` / `3.3 kW`），因此这类属性**严格仅订阅并采信 `areaId = 0x08000000`**。
   - 对低频状态 `byte[]` 属性（如 `0x28700365` DC-DC、`0x287002A2` DC 功率、`0x2870022F` DC CC2、`0x287002AF` V2L CC 等），若车机启动后尚未触发新事件，EVCC 目录下仅存在 `areaId = 0` 初始值；因此同时订阅 `0x08000000`（主通道）与 `0`（仅在主通道缺失时回退），一旦 `0x08000000` 推送立即以主通道为准。
3. **EVCC `byte[]` 线缆编码**：
   - 实车观测 EVCC 将 CAPI `byte[]` 以无符号十进制 JSON 数组字符串形式下发（例如 `[36,19]`、`[33]`、`[248,7,0,0,101,3,0]`），字节序为小端（little-endian）。
   - 单元素数组如 `[33]` 必须按十进制解析为 `33`（`3.3 kW`），不可误当成十六进制 `0x33`。

---

## 4. 已审查并接入的 32 项只读 CAPI 信号

| 分类 | 属性 ID | 名称 | areaId 策略 | 编码与换算（依据 `CarService` / `AutoEnergy`） | 实车驻车交流充观测 |
|---|---|---|---|---|---|
| 电量 | `0x287002A3` | `INFO_ID_BMSH_BATTSOC` | `0` | Float `%` | `87.1% → 90.6%`（实时递增） |
| 电量（备） | `0x287001AF` | `INFO_ID_BATTERY_REMAINING_CAPACITY` | `0x08000000` | `u16le / 10.0` `%` | `[136,3] → 90.4%` |
| 电压 | `0x287003A7` | `INFO_ID_BMSH_BATTVOLT` | `0` | Float/Int `V`（0.1 V 精度） | `302.9 → 303.2 V` |
| 电压（备） | `0x287002A0` | `INFO_ID_BMSH_HVBUSVOLT` | `0x08000000` | `u16le` `V` | `[48,1] → 304.0 V` |
| 电流 | `0x287002A1` | `INFO_ID_BMSH_BATTCURR` | `0x08000000` | `u16le / 10.0 - 500.0` `A`（`>= 0x3FFF` 无效；负值 = 充入） | `[36,19] → -10.0 A`（`-3.00 ~ -3.12 kW`） |
| 电流（备） | `0x287001B0` | `INFO_ID_BATTERY_CURR` | `0x08000000` | `u16le / 10.0 - 500.0` `A` | `[36,19] → -10.0 A` |
| 电池均温 | `0x287003A6` | `INFO_ID_BMSH_BATTTEMPAVG` | `0` | Int/Float `°C`（`CarService` 已减 40） | `23.0 → 24.0 °C` |
| 续航 | `0x11600308` | `RANGE_REMAINING` | `0` | Int/Float `km` | `251 → 260 km` |
| 续航（备） | `0x287001AD` | `INFO_ID_PURE_ELECTRIC_MILEAGE` | `0` | Int/Float `km` | `251 km` |
| 续航模式 | `0x28700337` | `INFO_ID_MMI_ODOMETERREQ` | `0` | `0/false → 标称(1)`，`1/true → 动态(2)` | `false → 标称` |
| 总里程 | `0x11600204` | `PERF_ODOMETER` | `0` | Float 原生 `0.1 km`（不做取整） | 原值已核对，数值省略 |
| 总里程（备） | `0x287000A3` | `INFO_ID_IPKINFO_TOTAL_ODO` | `0` | Float 原生 `0.1 km` | 原值已核对，数值省略 |
| 车速 | `0x11600207` | `PERF_VEHICLE_SPEED` | `0` | Float/Int 已为 `km/h`（不做 `× 3.6`） | `0.0 km/h` |
| 车速（备） | `0x28700240` | `INFO_ID_IPKFUEL_VEHICLE_SPEED` | `0` | Float/Int 已为 `km/h`（哨兵 `0xB3FA` 归零） | `0.0 km/h` |
| 挡位 | `0x11400401` | `CURRENT_GEAR` | `0` | Int（`4=P, 2=R, 1=N, 8=D`） | `4 (P)` |
| 挡位（备） | `0x287000EC` | `INFO_ID_VDRIVEINFO_GEAR_POSITION` | `0` | Int | `4 (P)` |
| 12 V 电压 | `0x287000E4` | `INFO_ID_VPOWERINFO_BATTERY_VOL` | `0x08000000` + `0` 回退 | `u16le / 10.0` `V` | `[142,0] → 14.2 V` |
| DC-DC 状态 | `0x28700365` | `INFO_ID_IPU_DCDCACTVD` | `0x08000000` + `0` 回退 | `u8` `0/1` | `[1] → 开启` |
| 交流充电机电压 | `0x287002C7` | `INFO_ID_OBC_UINACT` | `0x08000000` + `0` 回退 | `u16le / 10.0` `V` | `[148,8] → 219.6 V` |
| 交流充电机电流 | `0x2870029D` | `INFO_ID_OBC_IINACT` | `0x08000000` + `0` 回退 | `u16le / 10.0` `A` | `[154,0] → 15.4 A` |
| 交流充电功率 | `0x2870035B` | `INFO_ID_CHRGDISCHRGPWRACT` | `0x08000000` | `u8 / 10.0` `kW`（`0xFF` 无效） | `[33] → 3.3 kW` |
| 充满剩余时间 | `0x287001AE` / `0x2870029E` | `INFO_ID_AC_CHARGING_REMAINING_TIME` / `BMSH_ACCHGTIMEREMAIN` | `0x08000000` + `0` 回退 | `u16le` `min`（`>= 2046` 无效） | `[56,0] → 56 min` |
| 直流充电功率 | `0x287002A2` | `INFO_ID_BMSH_DCCHGPWR` | `0x08000000` + `0` 回退 | `u16le / 2.0` `kW` | `[0,0] → 0.0 kW` |
| 充放电枪状态 | `0x287002A5`/`0x287002A7`/`0x2870022F`/`0x287002AF` | OBC CC/CP、DC CC2、V2L CC | `0x08000000` + `0` 回退 | 按 `AutoEnergy.processChargingPlugState` 合成 AC/DC/V2L 枪态 | `CC=1, CP=3, CC2=0, V2L=0 → AC 已插枪` |
| 充电/包工作状态 | `0x28700114` / `0x287001AC` | `VEH_CHARGE_STS` / `PACK_WORK_STATUS` | `0x08000000` + `0` 回退 | `u8` | `1` / `7` |
| 车机平均电耗 | `0x287002AD` | `INFO_ID_VCU_PWRCNSAVG1` | `0` | Float/Int `kWh/100km` | `10.0 kWh/100km` |
| 能耗显示拆分 | `0x2870035C` | `INFO_ID_ENERGY_CONSUMPTION_DISPLAY` | `0x08000000` | 7 字节：`u16le(b0,b1)/10 - 204` kW 驱动、`b2×0.1` kW 空调、`b3×0.1` kW 其他（仅诊断，不替代高压拆分） | `[248,7,0,0,101,3,0] → 0 / 0 / 0 W` |

---

## 5. 验证结果与未覆盖边界

### 5.1 已通过验证
- **本地构建 / 单测 / Lint**：
  - `./gradlew :battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease` 全部通过（465 项 JVM 单元测试，含新增 `E22hCapiSignalsTest` 与 `VehicleProfileTest` E22H 用例，`ReadOnlyPolicyTest` 与 `I18nStringsTest` 全通过）。
- **实车驻车交流充电验证**（`adb install -r` 覆盖安装正式签名 `1.9.11`，完整保留用户历史、设置与 EVCC 授权，无卸载/清数据/重启）：
  - 顶部识别为 `银河星愿` 与绿色 `• 实时`，自动隐藏不支持的「单体」「健康」页签，并收起示意图底部无数据的空卡片。
  - 示意图、数据页、`battery-history-e22h/battery-log.csv` 实时数值均与车机 EVCC 状态栏核对一致（`90.5%`–`90.6%`、`303.2 V × -9.9~-10.5 A = -3.00~-3.2 kW` 充入、AC 充电机 `3.4 kW`、预计剩余 `55–56 分钟`、`260 km` 标称续航、0.1 km 精度总里程（原始数值不提交）、`24.0 °C` 电池包均温、`DC-DC 开启`、`14.1–14.2 V` 12 V 电压）。
  - 设置页「车辆与语言」显示 `自动 · 银河星愿`（不再显示永久等待的 BMS 行），「数据连接」显示 `EVCC · 已连接`，无原生 40004/40005 断开重连噪音。

### 5.2 待后续实车验证（诚实标注）
- 行驶工况：非零车速（`km/h`）、D/R/N 挡切换、正值放电电流与动能回收负电流、0.1 km 总里程增量、行驶实测每 `1% SOC` 电量学习与电耗统计。
- 直流快充工况：`0x2870022F`（DC CC2）与 `0x287002A2`（DC 功率 `u16le / 2`）以及快充剩余时间。
- V2L 对外放电工况：`0x287002AF`（V2L CC = 2）与 `0x2870035B` 放电功率。
- 续航切换至「动态」模式时 `0x28700337` 由 `false` 切为 `true` 的实车行为，以及车机休眠唤醒后的 EVCC Binder 重连稳定性。
