package com.catfish.battery;

import android.os.RemoteException;
import com.catfish.battery.EvccApiProtocol.PropertyRecord;
import com.catfish.battery.EvccApiProtocol.Status;
import com.catfish.battery.EvccApiProtocol.PropertyDescriptor;
import com.catfish.battery.EvccApiProtocol.PropertySelector;
import com.catfish.battery.EvccApiProtocol.Source;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** EVCC has already decoded the CAN signal. Never interpret frame offsets or a DBC scale here. */
final class Lynk08CanOdometer {
    private static final Pattern KM = Pattern.compile("(?<![a-z])(?:km|kilomet(?:er|re)s?)(?![a-z])|公里|千米");
    private static final Pattern METRES = Pattern.compile("(?<![a-z])(?:m|met(?:er|re)s?)(?![a-z])|(?<!千)米");
    private static final Pattern RAW_OR_RATE = Pattern.compile(
            "(?:km|m|公里|千米|米)\\s*/|/\\s*(?:bit|lsb)|\\b(?:raw|ticks?|counts?|counter|factor|scale|mph|miles?|mi|cm|mm|ft|yards?)\\b|原始|计数|比例因子|每位|毫米|厘米|微米|百米|半公里|英里|海里");
    private static final Pattern PARTIAL = Pattern.compile(
            "trip|backup|bkp|range|distance to|remaining|since|reset|annual|monthly|daily|electric|fuel|engine|service|maintenance|fault|warning|wheel|tyre|tire|axle|trailer|battery|motor|autonomous|小计|行程|备份|剩余|续航|保养|重置|清零|本次|单次|纯电|燃油|故障|报警|车轮|轮胎|电机|发动机|辅助驾驶|自动驾驶|拖车");
    private static final Pattern TOTAL = Pattern.compile(
            "\\bodometer\\b|\\b(?:total|lifetime|cumulative)\\s+(?:vehicle\\s+)?(?:mileage|distance)\\b"
                    + "|总里程|总行[驶駛]里程|累[计計](?:行[驶駛])?里程|行[驶駛]总里程");
    private static final Pattern NUMERIC = Pattern.compile("(?:U?INT(?:8|16|32|64)?|FLOAT(?:32|64)?|DOUBLE|LONG|NUMBER|NUMERIC)", Pattern.CASE_INSENSITIVE);

    private static final Pattern STEP = Pattern.compile(
            "(?:precision|resolution|step|increments?|精度|分辨率|步长|粒度)\\s*[:=：为]?\\s*"
                    + "([0-9]+(?:\\.[0-9]+)?)\\s*(km|m|公里|千米|米)?"
                    + "|([0-9]+(?:\\.[0-9]+)?)\\s*(km|m|公里|千米|米)\\s*(?:steps?|increments?|resolution|精度|粒度)");
    private static final Pattern WHOLE_KM = Pattern.compile("whole\\s+(?:km|kilo)|integer\\s+(?:km|kilo)|整公里|整千米");
    private static final Pattern FRACTION_COUNT = Pattern.compile("[0-9]+\\.[0-9]+\\s*(?:km|m|公里|千米|米)(?![a-z])");

    interface Directory {
        EvccApiProtocol.DirectoryPage query(String query, String next, String snapshot) throws RemoteException;
    }

    final long id;
    final String name, group;
    final long generation;
    final String unit;
    final PropertySelector selector;

    private Lynk08CanOdometer(PropertyDescriptor d, String unit) {
        this.id = d.canonicalId;
        this.name = d.name;
        this.group = d.group;
        this.generation = d.sourceGeneration;
        this.unit = unit;
        this.selector = new PropertySelector(id, "", Source.CAN, 0, null);
    }

    static boolean validUnit(String unit) { return "km".equals(unit) || "m".equals(unit); }

    static PropertySelector manualSelector(String text) {
        if (text == null || text.isEmpty() || text.length() > 160 || !text.equals(text.trim())
                || text.chars().anyMatch(Character::isISOControl)) return null;
        if (text.matches("[+-][0-9]+")) return null;
        if (text.matches("(?i)0x.*") || text.matches("[0-9]+")) {
            try {
                boolean hex = text.regionMatches(true, 0, "0x", 0, 2);
                long id = Long.parseLong(hex ? text.substring(2) : text, hex ? 16 : 10);
                return id > 0 ? new PropertySelector(id, "", Source.CAN, 0, null) : null;
            } catch (NumberFormatException e) { return null; }
        }
        return new PropertySelector(null, text, Source.CAN, 0, null);
    }

    static Lynk08CanOdometer match(PropertyDescriptor d, PropertySelector manual, String explicitUnit) {
        if (d == null || !Source.CAN.equals(d.source) || d.areaId != 0 || d.canonicalId <= 0
                || d.name.isEmpty() || d.dataType == null
                || !NUMERIC.matcher(d.dataType).matches() || d.access == null || !d.access.toUpperCase(Locale.ROOT).startsWith("R")
                || d.name.chars().anyMatch(ch -> Character.isISOControl(ch) || ch == '"' || ch == '\\')) return null;
        String label = (d.name + " " + (d.description == null ? "" : d.description))
                .replaceAll("([a-z])([A-Z])", "$1 $2").replace('_', ' ').toLowerCase(Locale.ROOT);
        if (PARTIAL.matcher(label).find() || RAW_OR_RATE.matcher(label).find() || WHOLE_KM.matcher(label).find()) return null;
        Matcher steps = STEP.matcher(label);
        String physical = steps.replaceAll(" ");
        if (FRACTION_COUNT.matcher(physical).find()) return null;
        boolean km = KM.matcher(physical).find(), metres = METRES.matcher(physical).find();
        if (km && metres) return null;
        String stated = km ? "km" : metres ? "m" : "";
        if (manual != null) {
            boolean exact = manual.id != null ? manual.id == d.canonicalId : manual.name.equals(d.name);
            if (!exact || !validUnit(explicitUnit) || (!stated.isEmpty() && !stated.equals(explicitUnit))) return null;
            stated = explicitUnit;
        } else if (!TOTAL.matcher(label).find() || stated.isEmpty()) return null;
        if ("km".equals(stated) && d.dataType.toUpperCase(Locale.ROOT).matches("(?:U?INT.*|LONG)")) return null;
        steps.reset();
        while (steps.find()) {
            boolean prefix = steps.group(1) != null;
            double step = Double.parseDouble(steps.group(prefix ? 1 : 3));
            String stepUnit = steps.group(prefix ? 2 : 4);
            boolean m = stepUnit == null ? "m".equals(stated) : "m".equals(stepUnit) || "米".equals(stepUnit);
            if (step > (m ? 100 : 0.1)) return null;
        }
        return new Lynk08CanOdometer(d, stated);
    }

    boolean same(Lynk08CanOdometer other) {
        return other != null && id == other.id && name.equals(other.name) && unit.equals(other.unit)
                && java.util.Objects.equals(group, other.group) && generation == other.generation;
    }

    double kilometres(double value, String valueType) {
        if ("km".equals(unit) && EvccApiProtocol.ValueType.LONG.equals(valueType)) return Double.NaN;
        double km = "m".equals(unit) ? value / 1000d : value;
        return Double.isFinite(km) && km >= 0 && km <= 2_000_000 ? km : Double.NaN;
    }
    static Lynk08CanOdometer discover(Directory directory) throws RemoteException {
        Lynk08CanOdometer found = null;
        for (String query : new String[] {"odometer", "里程", "total distance", "total mileage"}) {
            String next = "", snapshot = "";
            for (int i = 0; i < 3; i++) {
                EvccApiProtocol.DirectoryPage page = directory.query(query, next, snapshot);
                if (page == null || !Status.OK.equals(page.status)) return null;
                if (i > 0 && !snapshot.equals(page.snapshot)) return null;
                for (PropertyRecord record : page.items) {
                    if (record == null || (!record.resolvedSource.isEmpty() && !Source.CAN.equals(record.resolvedSource))) continue;
                    Lynk08CanOdometer candidate = Lynk08CanOdometer.match(record.descriptor, null, "");
                    if (candidate == null) continue;
                    if (found != null && !found.same(candidate)) return null;
                    found = candidate;
                }
                if (page.next.isEmpty()) break;
                if (i == 2 || page.snapshot.isEmpty() || next.equals(page.next)) return null;
                next = page.next;
                snapshot = page.snapshot;
            }
        }
        return found;
    }

}
