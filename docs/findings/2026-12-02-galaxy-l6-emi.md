# 银河 L6 EM-i / FS12-A1 属性适配审查

日期：2026-12-02。版本：**1.9.9；Tier 1 / L2 离线数据核对，改包未安装到 L6 实车**。初次适配提交未发布，后经用户授权与 25 款星舰 7 适配一起纳入 1.9.9。

后续同型号实车发现 AC / E2 目录差异；原生回退与两项独立功率信号的开发补充见[专项审查](2026-12-02-l6-native-can.md)。下文 55 项引用和“不启用原生 CAN”描述的是初始 1.9.9 适配基线。

## 依据与识别范围

- 车主提供的 1.9.7 L6 二次开发 APK、EVCC 诊断导出及车机实拍。诊断表包含 APVP 2616 项、CAPI 488 项、AdaptAPI 336 项、CAN 12448 项。本次覆盖应用订阅和参与计算的全部属性组，同时检查表中的替代来源、同名项、占位值与缺失项；不是只修正截图上的异常数字。
- 参考 APK SHA-256：`3cda849917e5c14672a8a26abd1f10fc02f70f273b9ba107b320ba1bbe06c1a0`。它主要将 EX5 EM-i 的显示名称改为 L6；所查电池读取、APVP、CAN 常量仍沿用原路线。不能据此把所有 P145 / EX5 EM-i 都重命名，或推定其原始 CAN 布局已经适合 FS12。
- 精确识别 `Build.MODEL = FS12-A1`，Android 9 / SDK 28。`Build.PRODUCT` 来自 `ro.product.name = IHU040G`，device 与 `ro.build.product` 为 IHU039G；这些字段不可混同。未在 `VehiclePlatform` 将整个 IHU040G 家族注册为共享原始协议。FS12、FS12-A2 等其他型号不自动套用本适配。
- 诊断会话的 APVP、CAPI、AdaptAPI、CAN 可用，VHAL gRPC 不可用。默认使用 EVCC 开放 API；内置 APVP 只按本机信号表解析名称和 ID，找不到表或信号时留空。未验证的 E245 厂商 VHAL ID、原始 canspi 位布局及 BECM UDS 均不用于本车型。
- 参考包与本仓库正式包签名不同。本轮没有安装、卸载、清数据、重启实车，也未修改实车 EVCC 授权。原始 APK、完整导出、私有截图只在被 Git 忽略的 `out/` 保存，本文及测试只保留最小非识别性样本。

## 来源隔离与有效性

所有 L6 选择器限定来源和 area。导出中的 AdaptAPI 在开放 API 协议里名为 `ADAPT_API`；油量 `TYPE_FUEL_PERCENTAGE` 是 **area 1**，其余采用的属性为 area 0。AdaptAPI 自身 ID 不是 E245 厂商 VHAL ID，因此按来源加名称订阅。

CAN 表存在多个总线上的同名信号，单独订阅 `CAN + HvBattUDc` 等名称会产生歧义。`CapiHybridSignals.CAN_REFERENCES` 保存本次表内确认的 55 个完整引用，例如 `can:bus2:0x18e1cd6c/0`。它是 EVCC 对“总线、原始帧、信号名”生成的稳定属性引用，**不是原始帧号**。全部 55 项已逐条与导出中的总线、ID、名称、area 唯一匹配，其中 53 项有值，驱动电机两项为 `NO_DATA`。

响应还须匹配来源、area、完整引用、友好名称与当前 source generation。无描述符的成功 CAN 值不接收；`NOT_FOUND`、未初始化、失效来源或无效值会撤销旧缓存并允许逐项回退。不同源的温感轮询编号和温度不混配。此处固定属性引用而非车型电池规格；未来目录变动应重新核对，不能退回模糊同名订阅。

## 完整属性组核对

下列数值为不同时间采样的驻车诊断示例，并非同一瞬间的同步测量。缺失和无效值保持未知；不将零速、零负载样本当作非零倍率已验证。

| 属性组与所用信号 | 证据、单位及本次处理 |
| --- | --- |
| 表显 SOC：`TYPE_EV_BATTERY_PERCENTAGE`、`DispHvBattLvlOfChrg` | AdaptAPI / APVP / CAN 均为 47%。优先 AdaptAPI，其次 APVP、指定 CAN；内置 APVP 同名回退。不再把 BMS SOC 按 3–100% 窗口换成约 45.8%。 |
| 原始 SOC 与窗口：`HvBattSoc`、`HvBattSocLimMin/Max` | 原始 SOC 47.4%，CAN 窗口 3–100%。原始值与表显值分别展示，窗口只记录其本身含义。 |
| 剩余与可充入能量：`HvBattEgyAvlDcha1`、`HvBattEgyAvlChrg1` | 指定 CAN bus2 分别为 8300、9220 Wh；同源且有效时得到可用窗口 17520 Wh。能量不从 SOC、标称容量或截图反推。 |
| 被排除的 CAPI 能量：`EV_BATTERY_LEVEL`、`INFO_EV_BATTERY_CAPACITY` | 两者都是 150000 Wh，与 BMS 窗口不符，属于本会话的占位读数。L6 不采用其作为剩余或总容量；避免参考图中的 150 kWh / 856%。 |
| 健康及额定 Ah：`HvBattEgyCdn`、`HvBattCap` | CAN bus2 为 95%、61 Ah。SOH 直接来自 BMS；Ah 从实时值学习，不写车型到容量的常量表。名义 kWh 沿用串数、Ah 与电芯标称电压的估算，不能与 BMS 可用能量混同。 |
| 包电压、电流：`HvBattUDc`、`HvBattIDc1` | APVP 328 V、约 1.6 A；CAN 约 1.5–1.8 A，源间采样不同步。普通标量 APVP 优先，指定 CAN 回退；功率为 V×A。驻车正电流与输出方向一致，行驶负载、负电流和充电工况仍待实测。 |
| 电芯结构体：`PA_HvBattCellUIInfo_Res` | 实际 payload 有 4 字节前导填充，现有偏移扫描解析器可以识别。单次样本给出第 76–78 串 3281/3282/3282 mV，并报告 100 串。仅这三项有样本，不补齐其余 97 串；连续订阅才可积累全包。 |
| 电芯极值：`CellUMax`、`CellUMin`、`HvBattVoltMaxSerlNr` | APVP 极值约 3.283 / 3.280 V，最大单体编号 1；转换为 mV 时 ×1000。编号与电压遵守范围校验，不用照片中的另一时刻编号替换。 |
| 温感：`HvBattCellTNr`、`HvBattCellTInfoHvBattTSnsrNr`、`HvBattCellTInfoHvBattSnsrT`；可选 `PA_HvBattCellTinfo_Res` | 总数 14，APVP 此次为 S5 / 29°C，CAN 则为 S9 / 29°C。结构体未提供，使用同一个 APVP 源的轮询对；不把两个来源的编号和温度交叉组合。不把 14 硬编码到车型，示意图保留原锚点并以 S 编号标记。 |
| 包温度：`HvBattTMax/Min/Avg` | CAN 29.9 / 29.1 / 29.5°C。与整数温感 29°C 是不同精度和测点，不能据此把包温度截为整数或判错。有效范围 −40～120°C。 |
| 纯电续航：`SENSOR_TYPE_ENDURANCE_MILEAGE_EV`、`DstEstimdToEmptyForDrvgElecIndcdDstToEmpty` | 58 km，AdaptAPI 优先，APVP / 指定 CAN 回退。L6 原生 APVP 的名称有 `IndcdDstToEmpty` 后缀，不能照搬旧 DX11 名称。 |
| 燃油及综合续航：`SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL`、`RANGE_REMAINING` | 分别为 743、801 km，801 = 58 + 743。综合续航单独显示，不用于纯电满电续航或电耗估算。 |
| 油量、保电目标：`TYPE_FUEL_PERCENTAGE`、`HYBRID_FUNC_BATTERY_SOC`、`PrpsnHvBattUsgOfChrgTarSOC` | 油量 44%（AdaptAPI area 1）。两个保电信号均为 30%，单独映射 `hybridHoldSoc`，不能作为插枪充电目标；EVCC 与内置 APVP 回退使用同一含义。 |
| 续航模式及预测：`ShowTypOfDTESet`、`DstEstimdToEmptyForDrvgElecPred`、`DstEstimdToEmptyForTarSoc1` | 模式 1/2 表示标称/动态；`Pred` 缺失，目标续航为 0，留作不可用。表内 `PredTyp2` 的值不因“看起来接近”而替代；其具体口径未确认。 |
| 挡位：`CURRENT_GEAR`、`GEAR_SELECTION` | CAPI 均为 4（P），沿用标准挡位校验。无有效挡位不作驻车诊断许可。L6 本身不启用 BECM UDS。 |
| 速度：`VehSpdLgtA` | 保留既有协议的 m/s→km/h（×3.6）换算，不从 CAPI 零速推断另一倍率。导出中的中文描述写作“车辆纵向加速度”，与既有信号契约不吻合，不能把描述当单位证据；本次只有驻车 0，倍率列入行驶验收。合成 10 m/s 测试只验证代码换算，不证明实车单位。 |
| 里程：`BkpOfDstTrvldHiResl`、`TotDstTrvld`、`BkpOfDstTrvld`、`PERF_ODOMETER` | APVP / CAN 的 0.1 km 值互相一致，CAPI 为整公里。优先高精度读数，不套 E245 原始帧位。测试使用合成里程，不提交车主里程。 |
| 发动机与电机：`EngNSafeEngN`、`IsgUDc/IDc`、`WhlMotSysUdc/Idc` | 发动机 CAN 为 0 rpm，ISG 327.5 V / 0 A；驱动电机两项只有目录、无数据。发电机不能单独代表混动电机总功率；任一支缺失时总电机功率、据此算出的“其他”保持未知，ISG 自身仍可显示。发动机参与的路段继续从纯电统计排除；发动机运行或转速缺失时，未插枪输入只标“充入”，不凭转速单独断定来自发动机或动能回收。 |
| 座舱与电池热管理：`HvCabinThermPwrCns`、`HvBattThermPwrCns` | CAN 此次均为 0 W。只有驻车样本，不足以证明是长期死值，因此不继承星舰 7 / DX11-A1 的隐藏策略；空调、温控工作时的非零读数仍需核对。 |
| DC-DC：`DcDcActvd`、`IDcDcActHiSide`、`IDcDcActLoSideIDcDcActLoSide`、`HvConvPwrAct` | 开启状态 1；高压侧 0.9 A、低压侧 21 A。两端功率约 295 / 281 W，效率约 95%；ZCU 上报 280 W 是单独量化值，不能替换成电流。短名称 `IDcDcActLoSide` 只作为存在时的 APVP 名称兼容项。 |
| 12 V：`VehBattUSysU`、`BattSocRaw` | 约 13.4 V、100%，保留；不套用星舰 7 的 12 V SOC 死零策略。另一个 `BattURaw` 约 13.5 V 来自不同测点，不混作 DC-DC 输出电压。 |
| 低压容量、未知功率：`BattCpEstimdRaw`、`TotDrvPwrAct` | 前者 32 属低压电池估计，不能除以 HV 61 Ah 算 SOH；后者只有零值且尺度未证实。L6 不订阅或用于计算这两个字段。 |
| 继电器：`HvSysRlyStsHvSysRlySts`（短名称 `HvSysRlySts` 仅兼容） | 当前 1 / Closed。原始枚举保留，不凭非零值推断所有运行状态。 |
| OBC：`OnBdChrgrSt`、`OnBdChrgrUAct/IAct`、`OnBdChrgrHndlSts1` | 当前 10 / Shutdown、0 V / 0 A、手柄 1 / ConnectedWithoutPower。状态 0–12；手柄 1–3 才属于 AC 连接，8 初始化、9 故障、10 未完全连接，11–13 保留值不接收。插枪本身不等于正在充电。 |
| DC 充电：`DCChrgSt`、`DCChaPwrAct`、`DCChrgnHndlSts` | 当前 Idle / 0 kW / Disconnected。状态表包括 0–13（12 Supercharging、13 SuperchargingEnd），不能仅允许 0–9，也不能把所有非零状态都视作充电。功率采用既有 kW 契约，非零充电场景待测。 |
| 充电门：`ChrgLidAcSts`、`ChrgLidDCorAcDcSts` | 当前 2 / Closed，门状态独立于插枪、电流及是否充电。 |
| 单次能量、剩余时间：`TotSingleChrgEgy`、`HvBattChrgnTiEstimd` | 9.3 kWh 是当前/上次充电累计，并非电池剩余能量；充电状态之外不拿它证明正在充电。2047（0x7ff）为无效 ETA，与 AdaptAPI −1 一致，过滤而非显示约 34 小时。只接收 0–2046 的整数分钟。`RemnTiOfDrvChrg` 不作为插枪 ETA。 |
| 不采用的充电候选：AdaptAPI 充电电压/电流/功率/时间、`BookChrgnTarValFb` | AdaptAPI 残留 211.25 V、30.5 A、6 kW、93 min，与实时 OBC Shutdown / 0、电池向外供电不符，不作为实时充电来源。预约目标 100% 是预约口径，未证明等同即时插枪充电目标；留空比错用保电 30% 更可靠。 |
| V2L 与提示：`DchaUAct/IAct`、`DischrgPwrExceedWarn/Flt`、`HvBattFullChrgCaution` | 当前输出和提示均为零。按 V×A 显示 V2L，电压 0–300 V、电流 0–100 A；不因一个告警零值推定其他功能可用。实际放电及告警工况未测试。 |

除有证据的区别外，不增加额外车型属性推测：例如数据页现有小计能耗、座舱温度等字段在本次路线没有经核实的绑定，就继续保持未提供。UI 使用统一快照与能力接口，未新增页面里的车型分支。

## 验证与边界

- `GalaxyL6EmiTest` 覆盖准确型号、非目标车型隔离、来源/area/代际隔离、CAN 完整引用及错误响应撤销、能量占位排除、SOC、油电续航、保电目标、无效 ETA、速度换算、里程、单体填充、温感轮询、原生 APVP 表解析、枚举、负载缺失和页面投影。合成边界测试均注明，不冒充实车工况。
- 必需构建检查：`:battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease`，并构建 release UI 测试包。最终结果记录于同次提交的 `DECISIONS.md`。
- P145 固件 VM：Android 9 / SDK 28，1920×1080、系统 DPI 160；应用区域 `[0,72]–[1920,968]`，应用 DPI 107。日间、夜间各 19 项自动巡检通过，38 张截图已核看，涵盖 7 页、示意图/单体、设置分区和原生弹窗。顶部导航与状态栏、底部空调栏未重叠。原日夜设置已恢复。
- P145 是相近固件的布局兼容测试，**不是 FS12-A1 虚拟机，也不是 L6 车辆信号验证**。VM 自身的示例读数不用于证明本表映射。该 VM 无输入法，本次不能声称验证了软键盘场景。未更改原 1180×470 包体几何、锚点或能量路径。
- 最终 APK 覆盖安装后另做普通启动回查，页面正常、后台记录服务处于前台。VM 崩溃缓冲有本轮启动之前的前台服务超时旧记录，当前进程未复现；未据此扩大为实车启动可靠性结论。
- 未安装 L6 实车，未验证新映射的实时 Binder 订阅、连续全包单体/温感积累、休眠重连及跨源切换。行驶速度/里程增量、正负电流、发动机介入、AC/DC 插枪充电、V2L、空调/温控非零值及计量精度均保留为实车验收项。单次快照不能消除这些不确定性。

## 代码入口

- `VehicleProfile`：准确识别、语义能力和内置通道约束。
- `CapiHybridSignals` / `EvccApiChannel`：限定来源与总线的映射、枚举和无效值校验。
- `ApvpBatteryStream` / `VehicleBatteryReader` / `CarSignals`：动态表解析、原生回退及标准单位。
- `PackEnergy` / `SohRecorder`：只用已确认的 EVCC 解码 CAN，不执行 E245 原始帧读取或 L6 UDS。
- `SchematicReadings` / `SchematicData` / `DataSheet`：混动负载完整性、充入类型与真实来源展示。
