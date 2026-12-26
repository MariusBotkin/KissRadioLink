package com.kisslink.plugin.proto;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Liaison de diagnostic des firmwares RadioFoundry (docs/spec/debuglink.md), sur le meme cable
 * que le KISS : A5 5A, commande, numero, longueur sur 2 octets, contenu, CRC-16.
 */
public final class DebugLink {
    public static final int GET_VIEW = 0x09;
    public static final int RADIO = 0x0A;
    public static final int APRS = 0x11;
    /** Sections utiles : canal en cours, etat APRS, reglages APRS. */
    public static final int VIEW_CORE = 0;
    public static final int VIEW_DMR = 2;
    public static final int VIEW_DMR_IP = 15;
    public static final int VIEW_APRS = 13;
    public static final int VIEW_APRS_SET = 14;

    private static final int OP_TEST_CALL = 4;
    private static final int OP_SET = 5;
    public static final int F_REGION = 1;
    public static final int F_FREQ_HZ = 2;
    public static final int F_KISS = 13;
    public static final int F_RX = 17;
    public static final int REGION_CUSTOM = 6;

    private static final int MAX_REPLY = 1024;

    private DebugLink() {
    }

    public static byte[] frame(int command, int seq, byte[] payload) {
        byte[] f = new byte[payload.length + 8];
        f[0] = (byte) 0xA5;
        f[1] = 0x5A;
        f[2] = (byte) command;
        f[3] = (byte) seq;
        f[4] = (byte) payload.length;
        f[5] = (byte) (payload.length >> 8);
        System.arraycopy(payload, 0, f, 6, payload.length);
        int crc = crc(f, 2, payload.length + 4);
        f[f.length - 2] = (byte) crc;
        f[f.length - 1] = (byte) (crc >> 8);
        return f;
    }

    public static byte[] set(int field, long value) {
        return new byte[] {
                OP_SET, (byte) field, (byte) value, (byte) (value >> 8), (byte) (value >> 16),
                (byte) (value >> 24)
        };
    }

    // Operations de RADIO : les memes demandes que depuis l'ecran de la radio
    public static byte[] vfo(boolean on) {
        return new byte[] {
                4, (byte) (on ? 1 : 0)
        };
    }

    /** Frequence du VFO, en simplex. */
    public static byte[] frequency(long hz) {
        return new byte[] {
                5, (byte) hz, (byte) (hz >> 8), (byte) (hz >> 16), (byte) (hz >> 24)
        };
    }

    /** mode : 0 FM, 1 DMR, 255 inchange. colorCode : 255 inchange. slot : 0 inchange. */
    public static byte[] mode(int mode, int colorCode, int slot) {
        return new byte[] {
                31, (byte) mode, (byte) colorCode, (byte) slot
        };
    }

    /** FM en 25 kHz. */
    public static byte[] wide() {
        return new byte[] {
                9, 1
        };
    }

    public static byte[] talkgroup(int id) {
        return new byte[] {
                15, (byte) id, (byte) (id >> 8), (byte) (id >> 16), 0
        };
    }

    /** PPP sur le port serie. */
    public static byte[] ppp() {
        return new byte[] {
                28, 1
        };
    }

    /** Indicatif garde en memoire vive par la radio, jusqu'a son extinction. */
    public static byte[] callsign(String call) {
        byte[] c = call.getBytes(StandardCharsets.US_ASCII);
        byte[] p = new byte[c.length + 1];
        p[0] = OP_TEST_CALL;
        System.arraycopy(c, 0, p, 1, c.length);
        return p;
    }

    /** Lignes cle=valeur d'une section ; vide si la radio a refuse. */
    public static Map<String, String> view(byte[] reply) {
        Map<String, String> m = new LinkedHashMap<>();
        if (reply.length < 6 || reply[0] != 0) {
            return m;
        }
        String text = new String(reply, 6, reply.length - 6, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                m.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }
        return m;
    }

    static int crc(byte[] d, int from, int n) {
        int crc = 0xFFFF;
        for (int i = from; i < from + n; i++) {
            crc ^= (d[i] & 0xFF) << 8;
            for (int b = 0; b < 8; b++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
            }
            crc &= 0xFFFF;
        }
        return crc;
    }

    public interface Sink {
        /** command sans le bit de reponse ; payload commence par l'octet d'etat. */
        void onReply(int command, int seq, byte[] payload);
    }

    /** Repere les reponses au milieu du reste (trames KISS). */
    public static final class Parser {
        private final Sink sink;
        private final ByteArrayOutputStream cur = new ByteArrayOutputStream();

        public Parser(Sink sink) {
            this.sink = sink;
        }

        public void feed(byte[] data, int length) {
            for (int i = 0; i < length; i++) {
                push(data[i]);
            }
        }

        private void push(byte b) {
            int n = cur.size();
            if (n == 0 && b != (byte) 0xA5) {
                return;
            }
            if (n == 1 && b != 0x5A) {
                cur.reset();
                if (b == (byte) 0xA5) {
                    cur.write(b);
                }
                return;
            }
            cur.write(b);
            if (n + 1 < 6) {
                return;
            }
            byte[] f = cur.toByteArray();
            int len = (f[4] & 0xFF) | (f[5] & 0xFF) << 8;
            boolean bad = len > MAX_REPLY || (f[2] & 0x80) == 0;
            if (!bad && f.length < len + 8) {
                return;
            }
            cur.reset();
            if (!bad) {
                int crc = (f[len + 6] & 0xFF) | (f[len + 7] & 0xFF) << 8;
                if (crc == crc(f, 2, len + 4)) {
                    byte[] p = new byte[len];
                    System.arraycopy(f, 6, p, 0, len);
                    sink.onReply(f[2] & 0x7F, f[3] & 0xFF, p);
                    return;
                }
            }
            // Fausse alerte : on relit la suite, un vrai debut peut s'y cacher
            for (int i = 1; i < f.length; i++) {
                push(f[i]);
            }
        }
    }
}
