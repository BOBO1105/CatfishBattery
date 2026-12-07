package com.catfish.battery;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Strict read-only UDS whitelist: every allowed request is a 3-byte 0x22 ReadDataByIdentifier verified read-only on
 * E245/EX5 (zero writes, zero IO/routine controls, zero resets, zero hazard DIDs such as 1001:D0B6 or 1D01:40EF).
 * BecmSoh checks every request here right before it goes out; ReadOnlyPolicyTest keeps every other source file from
 * sending UDS or writing vehicle properties.
 */
final class UdsPolicy {
    static final char BECM = 0x1635;
    static final char CDD = 0x1650;
    static final char ZCUDM = 0x1D01;
    static final char XCU = 0x1612;
    static final char BCM = 0x1D81;

    static final byte[] BECM_SOH = did(0x496D);

    static final class ReadItem {
        final char ecu;
        final int did;
        final byte[] request;

        ReadItem(char ecu, int did) {
            this.ecu = ecu;
            this.did = did;
            this.request = did(did);
        }
    }

    /** Exact verified read-only 0x22 diagnostic checkup set, ordered with BECM SOH first. */
    static final List<ReadItem> DIAGNOSTIC_ITEMS = Collections.unmodifiableList(Arrays.asList(
            // BECM (0x1635): core HV battery health, atomic cells/temps, SOC spread, 1 Wh energy, power limits & firmware
            new ReadItem(BECM, 0x496D), // true SOH (0.01 %)
            new ReadItem(BECM, 0x4B2B), // atomic 116/118 cell voltages (1 mV)
            new ReadItem(BECM, 0x4B2C), // atomic 12 pack temperature sensors (0.01 °C)
            new ReadItem(BECM, 0x4B2D), // cell state / balancing slot array
            new ReadItem(BECM, 0x495E), // max cell SOC (u32 / 1e6 %)
            new ReadItem(BECM, 0x495F), // min cell SOC (u32 / 1e6 %)
            new ReadItem(BECM, 0x4960), // avg cell SOC (u32 / 1e6 %)
            new ReadItem(BECM, 0x4A23), // remaining usable discharge energy (1 Wh)
            new ReadItem(BECM, 0x49F6), // available charge room energy (20 Wh)
            new ReadItem(BECM, 0x4803), // HV pack voltage (0.01 V)
            new ReadItem(BECM, 0x497C), // sum of cell voltages (0.01 V)
            new ReadItem(BECM, 0x489C), // charge power limit (0.001 kW)
            new ReadItem(BECM, 0x489E), // discharge power limit (0.001 kW)
            new ReadItem(BECM, 0x4947), // aged estimated pack capacity 1 (0.01 Ah)
            new ReadItem(BECM, 0xEE02), // aged estimated pack capacity 2 (0.01 Ah)
            new ReadItem(BECM, 0x4804), // HV battery coolant inlet temp (u8 - 50 °C)
            new ReadItem(BECM, 0xF430), // OBD-II warm-up cycles since clear
            new ReadItem(BECM, 0xF1AA), // BECM software part number

            // CDD (0x1650): DC-DC 1 W input power & charger/inlet temperatures
            new ReadItem(CDD, 0xEE04),  // DCDC LV output voltage (0.1 V)
            new ReadItem(CDD, 0xEE06),  // DCDC LV output current (0.1 A)
            new ReadItem(CDD, 0xEE09),  // DCDC HV input power (1 W)
            new ReadItem(CDD, 0xEE07),  // DCDC PCB temperature (u8 - 40 °C)
            new ReadItem(CDD, 0xEE1F),  // OBC module temperature (u8 - 40 °C)
            new ReadItem(CDD, 0xEE22),  // AC charge inlet dual temps (b0-40, b1-40 °C)
            new ReadItem(CDD, 0xEE12),  // AC charge CC resistance (1 Ohm)
            new ReadItem(CDD, 0xEE1C),  // OBC available power (1 W)

            // ZCUDM (0x1D01): complete 12 V battery health profile & 5-slot mode transition ring log
            new ReadItem(ZCUDM, 0x4025), // 12 V quiescent static current (u16 - 511 mA)
            new ReadItem(ZCUDM, 0x4090), // 12 V live battery current (u16 / 64 - 512 A)
            new ReadItem(ZCUDM, 0x4029), // 12 V battery temperature (u16 * 0.5 - 128 °C)
            new ReadItem(ZCUDM, 0x4027), // 12 V days in service
            new ReadItem(ZCUDM, 0x40CC), // 12 V estimated capacity (Ah)
            new ReadItem(ZCUDM, 0x40B0), // 12 V relative capacity (u8 * 0.01 Cn)
            new ReadItem(ZCUDM, 0x40CE), // 12 V charge cycle counter (u16 * 0.05 Cn)
            new ReadItem(ZCUDM, 0x4026), // 12 V convenience discharge cycles (u16 * 0.05 Cn)
            new ReadItem(ZCUDM, 0x40CF), // 12 V driving discharge cycles (u16 * 0.05 Cn)
            new ReadItem(ZCUDM, 0x40D0), // 12 V quiescent discharge cycles (u16 / 64 Cn)
            new ReadItem(ZCUDM, 0x4262), // recent 5 vehicle mode transitions ring buffer

            // XCU (0x1612) & BCM (0x1D81): thermal coolant loops & exterior ambient temperature
            new ReadItem(XCU, 0xEE1F),   // HV battery coolant temp high-res (u16 * 0.1 - 60 °C)
            new ReadItem(XCU, 0x4990),   // HV battery coolant outlet/pump temp (u8 - 50 °C)
            new ReadItem(XCU, 0x4A34),   // e-drive / chiller coolant temp (u32 * 0.1 - 40 °C)
            new ReadItem(XCU, 0xEE46),   // HV cooling module external temp (u16 / 100 - 50 °C)
            new ReadItem(BCM, 0xDD05)    // exterior ambient temperature (u16 * 0.1 - 70 °C)
    ));

    private UdsPolicy() { }

    static byte[] did(int id) {
        return new byte[] { 0x22, (byte) ((id >> 8) & 0xFF), (byte) (id & 0xFF) };
    }

    static boolean allowed(char ecu, byte[] request) {
        if (request == null || request.length != 3 || (request[0] & 0xFF) != 0x22) return false;
        for (ReadItem item : DIAGNOSTIC_ITEMS) {
            if (item.ecu == ecu && Arrays.equals(item.request, request)) return true;
        }
        return false;
    }

    static void require(char ecu, byte[] request) throws IOException {
        if (!allowed(ecu, request))
            throw new IOException("UDS request not allowed: ECU " + Integer.toHexString(ecu));
    }
}
