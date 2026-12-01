package com.catfish.battery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Every value the app reads from the car or works out, in one table: group, item, value, where it comes from and how
 * it is worked out. The Data page shows it and exports it as CSV. Built from the pages' JSON poll
 * (BatteryDataHub.dataJson), so it shows exactly what the other pages use. Pure: unit tested without Android.
 * Missing values read "—", never a made-up number.
 */
final class DataSheet {
    static final class Row {
        final String group, item, value, source, how;

        Row(String group, String item, String value, String source, String how) {
            this.group = group; this.item = item; this.value = value; this.source = source; this.how = how;
        }
    }

    private final List<Row> rows = new ArrayList<>();
    private String group = "";

    private DataSheet() { }

    private static String t(String en, String zh) { return I18n.zh() ? zh : en; }

    private void group(String en, String zh) { group = t(en, zh); }

    private void row(String en, String zh, String value, String source, String howEn, String howZh) {
        rows.add(new Row(group, t(en, zh), value == null || value.isEmpty() ? UiFormat.MISSING : value, source, t(howEn, howZh)));
    }

    static List<Row> rows(JSONObject data, boolean withCells) { return rows(data, null, withCells); }

    /** With the recorded charges (sessionsJson "sessions"), also the figures from what the driver typed for them. */
    static List<Row> rows(JSONObject data, JSONArray sessions, boolean withCells) {
        DataSheet s = new DataSheet();
        s.sessions = sessions;
        s.build(data == null ? new JSONObject() : data, withCells);
        return s.rows;
    }

    private JSONArray sessions;

    /**
     * Typed paid amounts and charger kWh (owner, 2026-12-01): the only high-confidence money and loss figures. With
     * nothing typed only the count shows; a loss or price is never filled in from estimates.
     */
    private void typed() {
        if (sessions == null) return;
        List<JSONObject> list = ChargeStats.list(sessions);
        int typed = 0;
        for (JSONObject x : list) if (ChargeStats.entered(x)) typed++;
        group("Typed for charges", "充电填写");
        row("Charges with typed values", "已填写的充电", typed + " / " + list.size(), t("You", "你填写的"),
                "Paid amount and the kWh the charger showed, typed after a charge (History)", "充电后在历史页填写的实付金额与充电桩度数");
        for (String type : new String[] { "ac", "dc" }) {
            ChargeStats.Loss l = ChargeStats.averageLoss(list, type);
            if (l == null) continue;
            boolean ac = "ac".equals(type);
            row(ac ? "Charging loss, AC" : "Charging loss, DC", ac ? "充电损耗（交流）" : "充电损耗（直流）", f(l.pct, 1, " %"),
                    t("Typed charger kWh, " + l.charges + (l.charges == 1 ? " charge" : " charges"), "充电桩度数 " + l.charges + " 次"),
                    "1 − Σ kWh into the pack ÷ Σ charger kWh; a typed kWh that does not fit the car is left out",
                    "1 − Σ入电池电量 ÷ Σ充电桩度数；与车辆记录明显不符的填写不参与计算");
        }
        ChargeStats.Price p = ChargeStats.averagePrice(list);
        if (Double.isFinite(p.perMeterKwh)) row("Paid per charger kWh", "实付单价（按充电桩度数）", f(p.perMeterKwh, 2, " /kWh"),
                t("Typed, " + p.meterCharges + (p.meterCharges == 1 ? " charge" : " charges"), "填写 " + p.meterCharges + " 次"),
                "Σ paid ÷ Σ charger kWh", "Σ实付金额 ÷ Σ充电桩度数");
        if (Double.isFinite(p.perPackKwh)) row("Paid per kWh stored", "实付单价（按入电池电量）", f(p.perPackKwh, 2, " /kWh"),
                t("Typed, " + p.paidCharges + (p.paidCharges == 1 ? " charge" : " charges"), "填写 " + p.paidCharges + " 次"),
                "Σ paid ÷ Σ kWh into the pack: losses included", "Σ实付金额 ÷ Σ入电池电量，已含充电损耗");
    }

    private void build(JSONObject d, boolean withCells) {
        JSONObject sig = d.optJSONObject("signals"), flow = d.optJSONObject("flow"), v = d.optJSONObject("vehicle"),
                bms = d.optJSONObject("bms"), win = d.optJSONObject("socWindow"), use = d.optJSONObject("energyUse"),
                soh = d.optJSONObject("soh"), totals = d.optJSONObject("totals");
        double volts = n(d, "battVoltageV"), amps = n(d, "battCurrentA"), lv = n(d, "lvBatteryV");
        double hiA = n(d, "dcdcHiA"), loA = n(d, "dcdcLoA");
        double nominalKwh = n(v, "kwh"), usable = Double.isFinite(n(bms, "leftWh")) ? n(bms, "leftWh") + n(bms, "roomWh") : n(v, "usableWh");

        group("Vehicle", "车辆");
        row("Model", "车型", v == null ? "" : v.optString("modelName"), "Build.MODEL",
                "From the head unit's build; pinned in Settings if wrong", "取自车机系统型号；识别错误时可在设置中指定");
        String ch = d.optString("dataChannel", "evcc");
        row("Data channel", "数据通道", "native".equals(ch) ? t("Built-in channels", "自有通道") : t("EVCC Open API (auto fallback)", "EVCC 开放 API（自动回退）"),
                t("Settings", "设置"), "Switchable in Settings > Data connection", "可在 设置 › 数据连接 中切换");
        double gear = sigV(sig, "GEAR");
        row("Gear", "挡位", Double.isFinite(gear) ? gearName((int) gear) : "", src(sig, "GEAR"), "VehicleGear: P = 4, R = 2, N = 1, D = 8", "车辆挡位枚举：P=4，R=2，N=1，D=8");
        row("Speed", "车速", f(sigV(sig, "SPEED"), 1, " km/h"), src(sig, "SPEED"), "The signal is m/s; x 3.6", "信号单位为 m/s，乘以 3.6 换算为 km/h");
        boolean fineOdo = src(sig, "ODOMETER").contains("Hi") || src(sig, "ODOMETER").contains("TotDst");
        row("Odometer", "总里程", f(sigV(sig, "ODOMETER"), fineOdo ? 1 : 0, " km"), src(sig, "ODOMETER"),
                "0.1 km from CAN TotDstTrvld / BkpOfDstTrvldHiResl when the car forwards them, else the 1 km value",
                "车辆转发 CAN TotDstTrvld / BkpOfDstTrvldHiResl 时精度 0.1 km，否则用 1 km 精度的值");

        group("Charge level", "电量");
        double bmsSoc = sigV(sig, "SOC_BMS"), shown = sigV(sig, "SOC_DISPLAY");
        row("Displayed SOC", "表显 SOC", f(shown, 1, " %"), src(sig, "SOC_DISPLAY"),
                "(BMS SOC − window min) ÷ (window max − window min) × 100; matches the cluster when rounded",
                "（BMS SOC − 窗口下限）÷（窗口上限 − 窗口下限）× 100，四舍五入后与仪表一致");
        row("BMS SOC", "BMS SOC", f(bmsSoc, 2, " %"), src(sig, "SOC_BMS"), "The battery's own SOC over its whole window",
                "电池管理系统自己的 SOC，按整个电量窗口计算");
        row("Car SOC", "车机 SOC", f(n(d, "socCar"), 0, " %"), "VHAL TYPE_EV_BATTERY_PERCENTAGE", "Whole numbers, as on the cluster", "整数，与仪表显示一致");
        row("SOC window", "SOC 窗口", join(" – ", f(n(win, "min"), 1, " %"), f(n(win, "max"), 1, " %")),
                "CAN 0x293 HvBattSocLimMin / Max", "The part of the BMS SOC the car may use; the cluster's 0–100 % maps onto it",
                "车辆可以使用的 BMS SOC 范围；表显 0–100 % 对应这一段");

        group("Battery pack", "电池包");
        row("Cells in series", "串数", f(n(v, "seenCells"), 0, ""), "PA_HvBattCellUIInfo_Res frame 0", "Reported by the BMS", "BMS 上报");
        row("Capacity", "容量", f(n(v, "ah"), 1, " Ah"), "HvBattCap", "Reported by the BMS (rated, not aged)", "BMS 上报的额定容量，不含衰减");
        boolean nmc = VehicleProfile.nmcPack();
        row("Nominal energy", "标称电量", f(nominalKwh, 2, " kWh"), "",
                nmc ? "Cells × capacity × 3.65 V (NMC: a cell was seen above 3.75 V)" : "Cells × capacity × 3.2 V (LFP; no cell above 3.75 V seen)",
                nmc ? "串数 × 容量 × 3.65 V（三元锂：曾出现高于 3.75 V 的单体）" : "串数 × 容量 × 3.2 V（磷酸铁锂：未出现高于 3.75 V 的单体）");
        row("Pack voltage", "电池包电压", f(volts, 1, " V"), "HvBattUDc", "Measured", "实测");
        row("Pack current", "电池包电流", f(amps, 1, " A"), "HvBattIDc1", "Positive = out of the pack", "正值为放电");
        row("Pack power", "电池包功率", f(volts * amps / 1000, 2, " kW"), "", "Voltage × current", "电压 × 电流");
        double hi = n(d, "cellMaxV"), lo = n(d, "cellMinV");
        row("Highest cell", "最高单体", f(hi * 1000, 0, " mV"), "CellUMax", "BMS's own maximum", "BMS 上报的最高单体电压");
        row("Lowest cell", "最低单体", f(lo * 1000, 0, " mV"), "CellUMin", "BMS's own minimum", "BMS 上报的最低单体电压");
        row("Cell spread", "单体压差", f((hi - lo) * 1000, 0, " mV"), "", "Highest − lowest", "最高 − 最低");
        row("Temperature max / min / avg", "温度 最高 / 最低 / 平均",
                join(" / ", f(n(d, "battTempMaxC"), 1, " °C"), f(n(d, "battTempMinC"), 1, " °C"), f(n(d, "battTempAvgC"), 1, " °C")),
                "HvBattTMax / TMin / TAvg", "Reported by the BMS", "BMS 上报");
        row("Temperature sensors", "温度传感器", f(n(v, "sensors"), 0, ""), "HvBattCellTNr", "Reported by the BMS", "BMS 上报");
        double sohPct = Double.isFinite(n(bms, "sohPct")) ? n(bms, "sohPct") : n(soh, "pct");
        row("State of health", "健康度 SOH", f(sohPct, 1, " %"), Double.isFinite(n(bms, "sohPct")) ? "CAN 0x293 HvBattEgyCdn" : "BECM DID 496D / CAN",
                "Reported by the BMS, 0.5 % steps over CAN", "BMS 上报；CAN 上的精度为 0.5 %");

        group("Energy", "能量");
        double left = n(d, "energyWh"), est = n(d, "energyEstWh");
        row("Energy left", "剩余电量", Double.isFinite(left) ? f(left / 1000, 2, " kWh") : Double.isFinite(est) ? "≈ " + f(est / 1000, 2, " kWh") : "",
                src(sig, "ENERGY_LEFT"), "The BMS's energy still available; else window × SOC (≈)",
                "BMS 计算的当前可放出电量；读不到时用 可用总电量 × SOC 估算（≈）");
        row("Room to full", "可充入电量", f(n(bms, "roomWh") / 1000, 2, " kWh"), "CAN 0x298 HvBattEgyAvlChrg1", "Energy the pack can still take", "还能充进去的电量");
        row("Usable energy", "可用总电量", f(usable / 1000, 2, " kWh"), "CAN 0x286 + 0x298", "Energy left + room to full: the BMS's whole window today, with ageing and temperature",
                "剩余电量 + 可充入电量：BMS 当前的整个可用窗口，已计入衰减和温度");
        row("Usable vs nominal", "可用 / 标称", f(usable / 10 / nominalKwh, 1, " %"), "",
                "Usable energy ÷ nominal: ageing (SOH), the BMS's reserve and cold all take a share",
                "可用总电量 ÷ 标称电量：衰减（SOH）、BMS 保留电量和低温都会让它变小");
        row("Energy per 1 % SOC", "每 1 % SOC 电量", f(usable / 100, 0, " Wh"), "", "Usable energy ÷ 100", "可用总电量 ÷ 100");
        row("BMS reading age", "BMS 数据时间", f(n(bms, "ageMs") / 1000, 0, " s"), "canspi (MQTT, subscribe only)", "Read once a minute; the frames are not forwarded in every car state",
                "每分钟读取一次；部分车辆状态下这些帧不转发");

        group("Range", "续航");
        double mode = sigV(sig, "RANGE_MODE");
        String rangeSrc = d.optString("rangeSource", "");
        row("Car range", "车机续航", f(n(d, "rangeKm"), 0, " km"), rangeSrc.isEmpty() ? "VHAL RANGE_REMAINING" : rangeSrc, "As the car shows it, under its display mode", "车机显示的续航，跟随车机的显示模式");
        row("Range display mode", "续航显示模式", mode == 1 ? t("Rated", "标称") : mode == 2 ? t("Dynamic", "动态") : "", src(sig, "RANGE_MODE"), "1 = rated, 2 = dynamic", "1 = 标称，2 = 动态");
        row("Rated-condition range", "标准工况续航", f(sigV(sig, "RANGE_RATED"), 0, " km"), src(sig, "RANGE_RATED"), "Remaining range under rated conditions, in either mode", "按标准工况算的剩余续航，两种模式下都有");
        row("Range at charge target", "目标 SOC 续航", f(sigV(sig, "FULL_RANGE"), 0, " km"), src(sig, "FULL_RANGE"), "Range once charged to the target SOC", "充到目标 SOC 后的续航");
        row("Rated range", "标称续航", f(n(v, "ratedKm"), 0, " km"), "", "Fitted from rated-condition range vs SOC, read at 100 %", "用标准工况续航与 SOC 拟合直线，取 100 % 处的值");
        double whPerKm = n(use, "whPerKm");
        row("Measured driving use", "实测行驶电耗", f(whPerKm / 10, 1, " kWh/100km"), "App (trip ledger)",
                "Pack energy out − regen, over the last " + (int) EnergyModel.REAL_KM + " km driven", "电池输出 − 动能回收，按最近 200 km 行驶计算");
        double realLeft = Double.isFinite(left) ? left : est;
        row("Real range", "真实续航", n(use, "km") >= EnergyModel.REAL_MIN_KM ? f(realLeft / whPerKm, 0, " km") : "", "",
                "Energy left ÷ measured driving use (needs 50 km)", "剩余电量 ÷ 实测行驶电耗（需累计 50 km）");

        group("DC-DC and 12 V", "DC-DC 与 12 V");
        Object on = d.opt("dcdcOn");
        row("DC-DC", "DC-DC 状态", on instanceof Boolean ? ((Boolean) on ? t("On", "开启") : t("Off", "关闭")) : "", "DcDcActvd", "Converter running", "转换器是否工作");
        row("HV side current", "高压侧电流", f(hiA, 1, " A"), "IDcDcActHiSide", "Measured by the converter", "DC-DC 实测");
        row("HV side power", "高压侧功率", f(volts * hiA, 0, " W"), "", "Pack voltage × HV side current: what the converter takes", "电池包电压 × 高压侧电流：DC-DC 从高压取的功率");
        row("12 V side current", "低压侧电流", f(loA, 1, " A"), "IDcDcActLoSide", "Measured by the converter", "DC-DC 实测");
        row("12 V voltage", "12 V 电压", f(lv, 1, " V"), "VehBattUSysU", "System voltage (the converter's output while it runs)", "12 V 系统电压（DC-DC 工作时即其输出电压）");
        row("12 V side power", "低压侧功率", f(lv * loA, 0, " W"), "", "12 V voltage × 12 V side current: what the 12 V loads and battery get",
                "12 V 电压 × 低压侧电流：12 V 用电器和蓄电池实际得到的功率");
        row("Converter efficiency", "转换效率", f(lv * loA / (volts * hiA) * 100, 0, " %"), "", "12 V side ÷ HV side (rough at low load)", "低压侧 ÷ 高压侧（负载小时误差较大）");
        row("Converter power (ZCU)", "DC-DC 功率（ZCU）", f(n(d, "dcdcW"), 0, " W"), "HvConvPwrAct", "The zone controller's figure, 20 W steps", "区域控制器给出的值，精度 20 W");
        row("12 V battery SOC", "12 V 蓄电池 SOC", f(n(d, "socRaw"), 1, " %"), "BattSocRaw (ZCU battery sensor)",
                "From the 12 V battery sensor; sits near 100 % while the DC-DC keeps it charged", "来自 12 V 蓄电池传感器；DC-DC 持续补电时通常接近 100 %");

        group("Loads", "负载");
        double motor = n(d, "isgVoltageV") * n(d, "isgCurrentA");
        row("Motor", "电机", f(motor, 0, " W"), "IsgUDc × IsgIDc", "Inverter voltage × current", "电机控制器电压 × 电流");
        row("Cabin climate", "座舱空调", f(n(d, "cabinThermW"), 0, " W"), "HvCabinThermPwrCns", "Reported", "车辆上报");
        row("Battery thermal", "电池热管理", f(n(d, "battThermW"), 0, " W"), "HvBattThermPwrCns", "Reported", "车辆上报");

        group("Charging", "充电");
        row("Energy of the last charge", "本次 / 上次充入", f(n(flow, "chargeKwh"), 1, " kWh"), "TotSingleChrgEgy", "Reported by the BMS", "BMS 上报");
        row("Charge time left", "充满剩余时间", f(n(flow, "chargeEtaMin"), 0, " min"), "HvBattChrgnTiEstimd", "Reported; 2047 = not charging", "车辆上报；2047 表示未在充电");
        row("Charge target", "充电目标 SOC", f(n(flow, "targetSoc"), 0, " %"), "PrpsnHvBattUsgOfChrgTarSOC", "Reported", "车辆上报");
        row("DC charge power", "直流充电功率", f(n(d, "dcChargeKw"), 1, " kW"), "DCChaPwrAct", "Reported", "车辆上报");
        row("AC charger", "交流充电机", join(" · ", f(n(flow, "obcV"), 0, " V"), f(n(flow, "obcA"), 1, " A")), "OnBdChrgrUAct / IAct", "Reported", "车辆上报");

        typed();

        group("Totals since reset", "清零后累计");
        row("Used", "用电", f(n(totals, "usedWh") / 1000, 2, " kWh"), "App", "Pack power out, integrated every 10 s", "电池输出功率，每 10 秒积分");
        row("Charged", "充电", f(n(totals, "chargedWh") / 1000, 2, " kWh"), "App", "Pack power in while plugged in", "插枪时电池输入功率积分");
        row("Regen", "动能回收", f(n(totals, "regenWh") / 1000, 2, " kWh"), "App", "Pack power in while driving", "行驶中电池输入功率积分");

        if (!withCells) return;
        group("Cell voltages", "单体电压");
        JSONArray cells = d.optJSONArray("cells");
        for (int i = 0; cells != null && i < cells.length(); i++) {
            JSONObject c = cells.optJSONObject(i);
            if (c == null) continue;
            row("Cell " + c.optInt("cell"), "单体 " + c.optInt("cell"), f(n(c, "millivolts"), 0, " mV"), "PA_HvBattCellUIInfo_Res", "Reported by the BMS", "BMS 上报");
        }
        group("Temperature sensors", "温度传感器");
        JSONArray temps = d.optJSONArray("cellTemps");
        for (int i = 0; temps != null && i < temps.length(); i++) {
            JSONObject c = temps.optJSONObject(i);
            if (c == null) continue;
            row("Sensor " + c.optInt("sensor"), "传感器 " + c.optInt("sensor"), f(n(c, "tempC"), 0, " °C"), "HvBattCellTInfo", "Reported by the BMS", "BMS 上报");
        }
    }

    /** RFC 4180 CSV with a header row; UTF-8 (the caller adds a BOM so spreadsheet apps read the Chinese). */
    static String csv(List<Row> rows, String stamp) {
        StringBuilder b = new StringBuilder();
        b.append(cell(t("Exported", "导出时间"))).append(',').append(cell(stamp)).append('\n');
        b.append(String.join(",", cell(t("Group", "分组")), cell(t("Item", "项目")), cell(t("Value", "数值")),
                cell(t("Source", "来源")), cell(t("How it is worked out", "计算方式")))).append('\n');
        for (Row r : rows) b.append(String.join(",", cell(r.group), cell(r.item), cell(r.value), cell(r.source), cell(r.how))).append('\n');
        return b.toString();
    }

    private static String cell(String s) {
        String v = s == null ? "" : s;
        return v.contains(",") || v.contains("\"") || v.contains("\n") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    static String gearName(int gear) {
        switch (gear) {
            case 4: return "P";
            case 2: return "R";
            case 1: return "N";
            case 8: return "D";
            default: return String.valueOf(gear);
        }
    }

    private static double sigV(JSONObject sig, String key) {
        JSONObject q = sig == null ? null : sig.optJSONObject(key);
        return n(q, "v");
    }

    private static String src(JSONObject sig, String key) {
        JSONObject q = sig == null ? null : sig.optJSONObject(key);
        return q == null ? "" : q.optString("src", "");
    }

    private static double n(JSONObject o, String key) {
        Object v = o == null ? null : o.opt(key);
        return v instanceof Number ? ((Number) v).doubleValue() : Double.NaN;
    }

    /** The parts joined, a missing part as "—"; "" when every part is missing. */
    private static String join(String sep, String... parts) {
        boolean any = false;
        for (String p : parts) any |= !p.isEmpty();
        if (!any) return "";
        StringBuilder b = new StringBuilder();
        for (String p : parts) { if (b.length() > 0) b.append(sep); b.append(p.isEmpty() ? UiFormat.MISSING : p); }
        return b.toString();
    }

    /** A number with a unit, "" when not finite. */
    private static String f(double v, int decimals, String unit) {
        return Double.isFinite(v) ? String.format(Locale.US, "%." + decimals + "f", v) + unit : "";
    }
}
