package com.catfish.battery;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/**
 * Dynamic, zero-authentication probe to detect whether the current vehicle exposes a Geely/Lynk TCAM SSH endpoint
 * on the 198.18.0.0/16 vehicle Ethernet subnet (198.18.32.17:22 returning an OpenSSH banner).
 *
 * Strictly distinguishes TCAM (OpenSSH on 198.18.32.17) from Master SE1000 (Dropbear on 198.18.32.19) and non-TCAM
 * platforms (such as E245 where 198.18.32.17:22 is unreachable, or ordinary Android phones/emulators off 198.18/16).
 */
final class TcamProbe {
    static final String DEFAULT_HOST = "198.18.32.17";
    static final int DEFAULT_PORT = 22;
    /** Local bridge endpoint used on ns1-isolated TCAM vehicles (e.g. Lynk & Co Z20 / E335) via tcam0 veth. */
    static final String NS1_LOCAL_IFACE = "tcam0";
    static final String NS1_BRIDGE_HOST = "10.0.1.2";
    static final int NS1_BRIDGE_PORT = 2222;
    private static final int CONNECT_TIMEOUT_MS = 1_200;
    private static final int READ_TIMEOUT_MS = 1_200;

    private TcamProbe() { }

    static final class Result {
        final boolean detected;
        final String host;
        final int port;
        final String banner;
        final String detail;
        final boolean needsNs1Bridge;

        Result(boolean detected, String host, int port, String banner, String detail) {
            this(detected, host, port, banner, detail, false);
        }

        Result(boolean detected, String host, int port, String banner, String detail, boolean needsNs1Bridge) {
            this.detected = detected;
            this.host = host;
            this.port = port;
            this.banner = banner == null ? "" : banner;
            this.detail = detail == null ? "" : detail;
            this.needsNs1Bridge = needsNs1Bridge;
        }
    }

    /** Returns true when at least one active local IPv4 interface is on 198.18.0.0/16. */
    static boolean hasVehicleSubnet() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address) {
                        byte[] b = addr.getAddress();
                        if ((b[0] & 0xFF) == 198 && (b[1] & 0xFF) == 18) return true;
                    }
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    /**
     * Returns true on vehicles (e.g. Lynk & Co Z20 / E335) whose master_slave_eth_cfg.sh moves eth0.11 into an
     * isolated Linux network namespace (ns1) and exposes a local veth interface named {@code tcam0} (10.0.1.1/30).
     */
    static boolean hasNs1TcamInterface() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                boolean nameMatch = NS1_LOCAL_IFACE.equals(nif.getName());
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address) {
                        byte[] b = addr.getAddress();
                        if (nameMatch || ((b[0] & 0xFF) == 10 && (b[1] & 0xFF) == 0
                                && (b[2] & 0xFF) == 1 && (b[3] & 0xFF) == 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** Matches a Geely/Lynk TCAM OpenSSH banner (excludes Dropbear / arbitrary non-SSH listeners). */
    static boolean isTcamSshBanner(String banner) {
        if (banner == null) return false;
        String trimmed = banner.trim();
        return trimmed.startsWith("SSH-2.0-OpenSSH");
    }

    /**
     * Performs one fast read-only TCP banner probe against the direct TCAM SSH endpoint (198.18.32.17:22), and if
     * unreachable, checks for an ns1-isolated TCAM veth ({@code tcam0} / 10.0.1.1 -> bridge 10.0.1.2:2222).
     */
    static Result probe(String host, int port) {
        String h = host == null || host.trim().isEmpty() ? DEFAULT_HOST : host.trim();
        int p = port > 0 && port <= 65535 ? port : DEFAULT_PORT;
        if (!hasVehicleSubnet()) {
            return new Result(false, h, p, "", "No 198.18/16 vehicle Ethernet", false);
        }
        Result direct = probeDirect(h, p);
        if (direct.detected) return direct;
        if (hasNs1TcamInterface()) {
            Result bridged = probeDirect(NS1_BRIDGE_HOST, NS1_BRIDGE_PORT);
            if (bridged.detected) {
                return new Result(true, NS1_BRIDGE_HOST, NS1_BRIDGE_PORT, bridged.banner, bridged.banner, true);
            }
            return new Result(true, NS1_BRIDGE_HOST, NS1_BRIDGE_PORT, "", "TCAM in isolated ns1 (tcam0)", true);
        }
        return direct;
    }

    /** Direct TCP banner probe without the local-interface filter (also used by unit tests against loopback). */
    static Result probeDirect(String host, int port) {
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            sock.setSoTimeout(READ_TIMEOUT_MS);
            BufferedReader reader = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII));
            String line = reader.readLine();
            String banner = line == null ? "" : line.trim();
            if (isTcamSshBanner(banner)) {
                return new Result(true, host, port, banner, banner);
            }
            return new Result(false, host, port, banner, banner.isEmpty() ? "No SSH banner" : "Unexpected banner: " + banner);
        } catch (Exception e) {
            return new Result(false, host, port, "", e.getClass().getSimpleName());
        }
    }
}
