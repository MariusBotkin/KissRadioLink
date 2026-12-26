package com.kisslink.plugin.proto;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** Trames AX.25 UI (sans FCS : c'est la radio qui l'ajoute). */
public final class Ax25 {
    /** Destination commune avec BTECH Relay et UV-CORE : les trois plugins se comprennent. */
    public static final String PLUGIN_DEST = "OPENRL";

    public final String dest;
    public final String source;
    public final int ssid;
    public final byte[] info;

    private Ax25(String dest, String source, int ssid, byte[] info) {
        this.dest = dest;
        this.source = source;
        this.ssid = ssid;
        this.info = info;
    }

    /** "F4ABC" ou "F4ABC-7". */
    public String station() {
        return ssid == 0 ? source : source + "-" + ssid;
    }

    public String infoText() {
        return new String(info, StandardCharsets.ISO_8859_1);
    }

    /** Indicatif amateur plausible : 3 a 6 lettres et chiffres, avec au moins un de chaque. */
    public static boolean isValidCallsign(String call) {
        if (call == null || !call.matches("[A-Z0-9]{3,6}")) {
            return false;
        }
        return call.matches(".+[0-9].*") && call.matches(".*[A-Z].*")
                && !"N0CALL".equals(call);
    }

    public static byte[] encode(String source, int ssid, byte[] info) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16 + info.length);
        address(out, PLUGIN_DEST, 0, false);
        address(out, source, ssid, true);
        out.write(0x03);
        out.write(0xF0);
        out.write(info, 0, info.length);
        return out.toByteArray();
    }

    private static void address(ByteArrayOutputStream out, String call, int ssid,
            boolean last) {
        String c = (call.toUpperCase(Locale.US) + "      ").substring(0, 6);
        for (int i = 0; i < 6; i++) {
            out.write((c.charAt(i) << 1) & 0xFE);
        }
        out.write(0x60 | ((ssid & 0x0F) << 1) | (last ? 1 : 0));
    }

    /** null si ce n'est pas une trame UI sans couche 3 bien formee. */
    public static Ax25 decode(byte[] d) {
        if (d == null || d.length < 16) {
            return null;
        }
        int end = 0;
        do {
            end += 7;
            if (end > d.length || end > 70) {
                return null;
            }
        } while ((d[end - 1] & 1) == 0);
        if (end < 14 || end + 2 > d.length) {
            return null;
        }
        if ((d[end] & 0xEF) != 0x03 || (d[end + 1] & 0xFF) != 0xF0) {
            return null;
        }
        String source = call(d, 7);
        if (source.isEmpty()) {
            return null;
        }
        return new Ax25(call(d, 0), source, (d[13] >> 1) & 0x0F,
                Arrays.copyOfRange(d, end + 2, d.length));
    }

    private static String call(byte[] d, int off) {
        StringBuilder sb = new StringBuilder(6);
        for (int i = 0; i < 6; i++) {
            char c = (char) ((d[off + i] & 0xFF) >> 1);
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
