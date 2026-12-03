# 鲶鱼电池 · 领克 Z20 适配说明

基于 `suyunkai/CatfishBattery`（上游 `Antony-12s/CatfishBattery`，Apache-2.0）的 Z20 适配分支。

## 车型与目标

- **领克 Z20**：`Build.MODEL=se1000_e335_slave`，`Build.PRODUCT=se1000_e335_slave_car`，Android 11，纯电（BEV）。
- 数据来源：2026-11-25 EVCC 诊断包（内容版本 #5），VHAL 929 条 / APVP 3989 条属性。

## 适配分级（按上游 ADDING_A_VEHICLE.md）

- **接入层级**：Tier 1 —— 通过 EVCC 开放 API 接入（复用 DX11 / 领克 08 的 SiEngine VHAL 信号表）。
- **验证等级**：**L1 仅识别 + L2 数据核对** —— 已用真实诊断属性表核对信号映射并编译通过单测，**尚未真车安装验证**，不得标称 L3。

## 关键依据：Z20 与 DX11 的 VHAL 信号重合

24/34 个 DX11 信号 ID 在 Z20 上可用且状态为「可用」，核心信号全部命中：

| 用途 | 属性 | ID | Z20 诊断值 |
|---|---|---|---|
| 表显 SOC | TYPE_EV_BATTERY_PERCENTAGE | 559969079 | 58.00 |
| 纯电续航 | SENSOR_TYPE_ENDURANCE_MILEAGE_EV | 559969024 | 232.00 |
| 电池容量 | INFO_EV_BATTERY_CAPACITY | 291504390 | 65255.98 Wh |
| 电压/电流 | HvBattUDc / HvBattIDc1 | 308282769 / 308282764 | 434.75 V / 0.4 A |
| 里程 | PERF_ODOMETER | 291504644 | 46337.00 km |
| 充电状态/接口 | CHARGE_FUNC_CHARGING_DISCHARGING_STATE / PLUG_STATE | 557872045 / 557871791 | — |
| 能耗分布 | TRIP_ED_*_ENERGY_FLOW | 559969560~563 | 80/5/0/15 % |
| 胎压/胎温 | TIRE_PRESSURE / TIRE_TEMPERATURE | 392168201 / 660632695 | — |

**Z20 不具备**（诊断表 0 命中）：单体电压 `HvBattCell*`、温感 `HvBattTNr`、SOH、BMS 可用能量 `HvBattEgyAvlDcha1`、12V SOC。按上游「诚实缺值原则」隐藏相关页面/数值，不伪造。

## 代码改动（4 个文件）

1. `VehiclePlatform.java`：新增 `LYNK_Z20`，平台码正则加 `e335`。
2. `VehicleProfile.java`：
   - `Model` 枚举加 `LYNK_Z20`；
   - `identify()` 按 `Build.MODEL` / `Build.PRODUCT` 识别 e335；
   - `routeFor()` 让 Z20 走 `Route.DX11`（复用 SiEngine VHAL 信号表）；
   - 新增 `isZ20()`；`hasCombustionEngine()` 对 Z20 返回 false（纯电，不套混动逻辑）。
3. `VehiclePlatformTest.java`：平台识别与 label 单测。
4. `VehicleProfileTest.java`：识别 / route / 纯电能力画像 / BMS 缺值 / 与其他领克车型区分的单测。

**未改动**：EVCC 选择器（默认 BINDINGS + DX11_KEYS 已覆盖 Z20 全部可用信号）、续航取值（DX11 的 RANGE 本就用 SENSOR_TYPE_ENDURANCE_MILEAGE_EV=559969024，非错误的 RANGE_REMAINING）、全部 UI 页面（严格遵守「UI 不按车型分叉」铁律）。

## 编译与测试

在腾讯云轻量服务器（CentOS7，JDK17 + Android SDK35 + Gradle8.7，位于 `/opt/build`）执行：

```bash
/opt/build/gradle-8.14.4/bin/gradle :battery:testDebugUnitTest :battery:assembleDebug --no-daemon
```

**结果（2026-12-03）：BUILD SUCCESSFUL，463 个单测全部通过（含新增 3 个 Z20 测试），APK 已生成。**
- 产物：`catfish_battery_z20_debug.apk`（8,316,753 字节）
- sha256：`7f5d6336cf0f08324ffb42018e388898f1133f188eae7e9bc8abcad46c181464`
- 注：项目要求 Gradle ≥ 8.11.1（wrapper 8.14.4）；服务器另装了 8.14.4 并用阿里云 Maven 镜像加速。

## 已知限制 / 待真车验证

- 尚未实车安装：SOC、续航、容量、能耗等是否真能读到，需装到 Z20 后验证。
- `INFO_EV_BATTERY_CAPACITY=65255.98`  interpreted 为 Wh（65.3 kWh），需真车确认与标称电池一致。
- 无 canspi broker：与 DX11 相同，CAN 深度信号不可得，健康页/单体页保持隐藏。
- 上游为个人维护的新 fork（建仓 2026-11-30），升级时需重新套用本 patch。

## 合规边界

严格只读：不向车机发任何 VHAL/APVP/CAN/EVCC 写入指令。本适配仅增加车型识别与能力画像，不触碰写入逻辑。
