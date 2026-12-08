package com.catfish.battery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;

/** The app is read-only: one UDS request (on any platform), and no vehicle-property write anywhere in the sources. */
public class ReadOnlyPolicyTest {
    private static final byte[] SOH = {0x22, 0x49, 0x6D};

    @Test public void onlyTheBecmSohRead() throws IOException {
        assertTrue(UdsPolicy.allowed((char) 0x1635, SOH));
        UdsPolicy.require((char) 0x1635, SOH);
    }

    @Test public void everythingElseIsRefused() {
        assertFalse(UdsPolicy.allowed((char) 0x1001, SOH));
        assertFalse(UdsPolicy.allowed((char) 0x1001, new byte[]{0x22, (byte) 0xD0, (byte) 0xB6})); // hazard DID
        assertFalse(UdsPolicy.allowed((char) 0x1D01, new byte[]{0x22, 0x40, (byte) 0xEF}));         // hazard DID
        assertFalse(UdsPolicy.allowed((char) 0x1635, new byte[]{0x22, 0x49, 0x6E}));
        assertFalse(UdsPolicy.allowed((char) 0x1635, new byte[]{0x2E, 0x49, 0x6D, 0x00}));
        assertFalse(UdsPolicy.allowed((char) 0x1635, new byte[]{0x2F, 0x49, 0x6D, 0x03}));
        assertFalse(UdsPolicy.allowed((char) 0x1635, new byte[]{0x31, 0x01, 0x02, 0x03}));
        assertFalse(UdsPolicy.allowed((char) 0x1635, new byte[]{0x22, 0x49, 0x6D, 0x00}));
        assertFalse(UdsPolicy.allowed((char) 0x1635, null));
        assertThrows(IOException.class, () -> UdsPolicy.require((char) 0x1635, new byte[]{0x14, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF}));
    }

    @Test public void everyWhitelistedDiagnosticItemIsStrictlyThreeByteReadDataByIdentifier() throws IOException {
        assertTrue(UdsPolicy.DIAGNOSTIC_ITEMS.size() >= 30);
        for (UdsPolicy.ReadItem item : UdsPolicy.DIAGNOSTIC_ITEMS) {
            assertEquals("must be 3-byte 0x22 request", 3, item.request.length);
            assertEquals("must be UDS 0x22 ReadDataByIdentifier", 0x22, item.request[0] & 0xFF);
            assertTrue(UdsPolicy.allowed(item.ecu, item.request));
            UdsPolicy.require(item.ecu, item.request);
            // Same DID with write service 0x2E must always be refused
            assertFalse(UdsPolicy.allowed(item.ecu, new byte[]{0x2E, item.request[1], item.request[2]}));
        }
    }

    private static final Pattern VEHICLE_WRITE = Pattern.compile(
            "set(Int|Boolean|Float)?Property\\b|setProperty\\b|SetProperty|writeSignal|setSignal"
                    + "|writePropert(y|ies)\\b|writeVariable\\b|deleteVariable\\b|executeAction\\b|executeShell\\b");

    @Test public void noSourceWritesVehicleProperties() throws IOException {
        List<String> hits = sources().stream()
                .filter(p -> VEHICLE_WRITE.matcher(read(p)).find())
                .map(Path::toString).collect(Collectors.toList());
        assertEquals("vehicle-property writes found", java.util.Collections.emptyList(), hits);
    }

    @Test public void udsIsSentOnlyByBecmSohAndOnlyThroughThePolicy() throws IOException {
        List<String> senders = sources().stream()
                .filter(p -> read(p).contains("sendUdsPayload") || read(p).contains("takeDiagWay"))
                .map(p -> p.getFileName().toString()).collect(Collectors.toList());
        assertEquals(java.util.Collections.singletonList("BecmSoh.java"), senders);
        String becm = read(Paths.get("src/main/java/com/catfish/battery/BecmSoh.java"));
        assertTrue(becm.indexOf("UdsPolicy.require(") < becm.indexOf("\"sendUdsPayload\""));
    }

    @Test public void evccShellIsLockedToSingleFixedTcamBridgeCommand() throws IOException {
        List<String> callers = sources().stream()
                .filter(p -> read(p).contains("TX_EXECUTE_SHELL"))
                .map(p -> p.getFileName().toString()).collect(Collectors.toList());
        assertEquals(java.util.Collections.singletonList("EvccApiProtocol.java"), callers);
        String proto = read(Paths.get("src/main/java/com/catfish/battery/EvccApiProtocol.java"));
        assertTrue(proto.contains("CMD_OPEN_TCAM_NS1_BRIDGE"));
        assertTrue(proto.contains("data.writeString(CMD_OPEN_TCAM_NS1_BRIDGE);"));
    }

    private static List<Path> sources() throws IOException {
        try (Stream<Path> files = Files.walk(Paths.get("src/main/java"))) {
            return files.filter(p -> p.toString().endsWith(".java")).collect(Collectors.toList());
        }
    }

    private static String read(Path p) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
