# FS12-A1：CAN 目录差异与原生回退

日期：2026-12-02。开发改动，未发布、未将新 APK 安装到实车。车型仍为 L2；实车只读采样与 APK 验收分开记录。完整诊断、CAN 包、操作采样和生成报告保存在忽略的 `out/`，不提交车辆标识、里程、私有截图或原始报文。

## 为什么同车型属性数量不同

当前车机原厂 `kuiperd` 启动参数指向 `basedata_AC`；EVCC 3.5.38 的选中目录也为该目录，来源为 OEM，文件哈希一致。CAN 状态为 AVAILABLE / CAN_RECEIVING，订阅正常。

| 目录 | 原厂文件 | 版本 | 定义数 / 唯一引用数 | 与导出的对应关系 |
| --- | --- | --- | --- | --- |
| AC | `e02606.json` | 1.0.6 | 5539 / 5538 | 当前导出 5538 项：全部 ID、bus、area、名称一致 |
| E2 | `E02_DBC_25040985.json` | 1.0.0 | 12448 / 12448 | 之前导出 12448 项：全部 ID、bus、area、名称一致 |

两个目录共有 5441 个引用，其中 11 项的位布局、倍率或单位不同；E2 独有 7007 项，AC 独有 97 项。不能用“更大的一张表”直接替换原厂当前目录。旧车的原厂进程和选源依据未取得，不能据此判定旧车选择 E2 是错误的。

AC 的第 5539 条原始定义不是额外可读属性：`bus0 / 0x151 / TripResetSyncMsgAuthenticator` 重复且 start/length 冲突（47/64 与 111/24）。该字段未被 Catfish 使用。审查工具会报告冲突并返回非零退出码，即使与 EVCC 导出的唯一引用集合完全一致，也不会将冲突目录判为全量无异常。

原适配的 55 项 CAN 引用中，50 项两目录均存在且解码定义一致；AC 缺少下列 5 项，本机 APVP 的 2616 项配置也没有它们：

- `HvCabinThermPwrCns`、`HvBattThermPwrCns`；
- `WhlMotSysIdc`、`WhlMotSysUdc`；
- `DischrgPwrExceedFlt`。

EVCC 3.5.38 / 3.5.39 对应代码中的 `CanDbc` 和 `CanSignalStore` 没有差异。此样本的数量变化由选中目录解释，不能归因于 CAN 没连上或单纯版本升级。

## 两项功率信号的实际边界

| 原厂名称 | 总线 / 帧 | Motorola 位定义 | 原厂单位 / 换算 | 应用用途 |
| --- | --- | --- | --- | --- |
| `ClimaPwrCns` | bus1 / 0x1C3 | start 10, length 11, unsigned | W，raw × 1 | 独立“空调功率信号” |
| `HvBattClimaPwr` | bus2 / 0x341 | start 2, length 11, unsigned | W，raw × 100 | 独立“电池温控功率信号” |

车主手动操作空调期间，采得 341 份只读快照；速度为零、原厂挡位枚举为 P。`ClimaPwrCns` 随操作发生下降和回升，`HvBattClimaPwr` 保持零。采样没有独立的按键事件记录，不能把每次功率变化精确等同于某个按键的时间，也不能从相关性推定它涵盖压缩机/PTC 等全部高压负载。

两项以独立 canonical key 接入 EVCC 和原生 CAN；数据页、连接诊断保留原信号名与真实来源。有效的零保留，0x7ff 无效码剔除；不把它们别名映射到 `CABIN_THERM_W` / `BATT_THERM_W`，不参与现有高压负载拆分，也不填补缺失的驱动电机功率。

## 原生 CAN 原先为什么没回退

旧 `hasNativeCanStream()` 明确排除了 L6 / 裸 P145 的 CAPI 混动路径，`PackEnergy.tick()` 在连接 MQTT 之前就跳过读取。切换“自有通道”也不能越过这一能力限制。已存在的 E245 CAN 解码表本身也不含这两个新功率信号。因此这里是“没有进入该原生通道”，而不是某次 MQTT 连接失败。

新代码用 `usesE245CanLayout()` 与 `usesL6CanLayout()` 分离解码器：

- L6 的 52 项定义集中在 `L6CanSignals`，逐项核对 CAN bus、frame、start/length、字节序、符号、倍率、偏移及单位；它们在该固件 AC、E2、E4、E7、91 与 B0 目录中均一致（91/B0 文件相同）。不改 E245 常量，不为裸 P145 启用未验证原生布局。
- 精确限定 `FS12-A1` 能力、`Build.PRODUCT = IHU040G`、`Build.ID = UNU03000O01061026143152`。Android 的 `Build.PRODUCT` 来自 `ro.product.name`，不能用本车 `ro.build.product` / DEVICE 的 IHU039G 替代；参见 [AOSP Build 定义](https://android.googlesource.com/platform/frameworks/base/+/c7b1f89/core/java/android/os/Build.java)。其他固件不启动该解码器，连接页提示“此固件尚未验证原生 CAN”。
- 保留 EVCC 优先、逐属性回退；原生线程独立于 EVCC 授权和连接状态。每次只通过既有只读 MQTT CONNECT / SUBSCRIBE / DISCONNECT 取得一份 `canspi` 快照，读取超时 1500 ms，完成后间隔 1 s 重试。不请求 UDS，不发布 MQTT 消息。
- 只接受递增、不早于本机时间 3.5 s 且不超前 1 s 的快照时间戳。一次快照整体替换缓存，按原快照时间计算剩余寿命；缺帧、短帧、无效码或断线立即撤销对应值，超过 3.5 s 的缓存不可读。剩余和可充入能量必须来自同一次新快照，不能跨轮拼接容量。以上保证接收到的快照新鲜；协议不提供单帧更新时间，不能由此证明 CP 内部每一帧都刚更新。
- 关闭 reader 时停止任务并清缓存，关闭后晚到结果不能恢复旧值；切换车型不能读取旧 L6 缓存。连接页分别显示“等待数据”“暂无新数据”“未验证固件”，并展示实际 CAN 来源。

本固件的 OEM DBC 目录对普通应用不可直接遍历，因此使用审核后的独立定义与固件门槛，不声称运行时已动态读取/校验 OEM 文件。固件门槛不是 DBC 内容指纹；若同一 Build 的目录被人为替换，需重新审查。

## 如何避免其他车型重现

新增离线工具 `battery/tools/audit-can-catalog.py`：比较全目录的唯一引用、缺项、新项、同 ID 解码差异、重复冲突；可同时核对两套 EVCC 导出、代码里的 CAN 引用和原生定义。CSV 的 Value / PreviousValue 不进入报告。使用方式见[适配指南](../ADDING_A_VEHICLE.md)。

EVCC 的稳定引用只包含总线、帧与名称，不包含解码位和倍率。适配验收必须同时核实实际 OEM 进程选源、EVCC 选源、目录版本/哈希和全部已使用属性；不能只看车型名、属性总数或界面是否有数字。每种已知目录差异需要独立的来源约束、语义证明与缺项回退；未知含义保持缺失。

## 验证记录

- 仅导出本次暂存源码后独立执行 `testDebugUnitTest`、`assembleRelease`、`lintRelease`，全部通过：449 项 JVM 测试（本次新增 10 项），lint 0 错误、12 项既有警告；只读门禁未修改。此前共享工作区也通过 452 项测试，但其中含主对话的额外 UI 测试，不作为本次独立提交的计数。
- 审查工具 4 项 Python 测试通过。两份 CSV 与对应目录全部匹配，原生 52 项与目标目录完全一致；全目录审查另检出上述未使用的 OEM 重复冲突，报告非零退出码为预期结果，不将其隐去。
- 实车边界：已通过只读订阅采样验证本地 broker 可达、原始报文与两项信号变化；这是 ADB 通路上的采样，不等于新 APK 的应用 UID 网络访问、Binder 回退、生命周期或 UI 已实车验证。
- 本轮没有安装实车 APK、切换 EVCC 目录、修改授权、清数据或重启。没有独立执行固件 VM UI 巡检；共享工作区的界面调整由主对话继续验证。行驶、充电、热管理完整功率口径和休眠重连仍待验收。
