package com.kisslink.plugin.proto;

import java.io.ByteArrayOutputStream;

/**
 * Position GPS des radios Motorola MOTOTRBO (LRRP, UDP 4001). D'apres le plugin TrboTAK de
 * CloudRF (licence MIT) et sa documentation LRRP.md.
 */
public final class Lrrp {
    public static final int PORT = 4001;

    public static final class Reply {
        public int radioId;
        public boolean hasPosition;
        public double lat;
        public double lon;
        /** NaN si absente. */
        public double alt = Double.NaN;
        /** -1 si absent ; 0x10 : pas de GPS ; 0x200 : pas assez de satellites. */
        public int status = -1;
    }

    private Lrrp() {
    }

    private static ByteArrayOutputStream id(int radioId) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x22);
        b.write(4);
        b.write(0xC0);
        b.write(radioId >> 16);
        b.write(radioId >> 8);
        b.write(radioId);
        return b;
    }

    private static byte[] message(int type, ByteArrayOutputStream body) {
        byte[] b = body.toByteArray();
        byte[] out = new byte[b.length + 2];
        out[0] = (byte) type;
        out[1] = (byte) b.length;
        System.arraycopy(b, 0, out, 2, b.length);
        return out;
    }

    /** Demande une position toutes les seconds secondes, jusqu'a stop(). */
    public static byte[] start(int radioId, int seconds) {
        ByteArrayOutputStream b = id(radioId);
        b.write(0x54); // altitude aussi
        b.write(0x34);
        b.write(0x31);
        if (seconds > 0x3FFF) {
            seconds = 0x3FFF;
        }
        if (seconds > 0x7F) {
            b.write(0x80 | (seconds >> 7));
        }
        b.write(seconds & 0x7F);
        return message(0x09, b);
    }

    /** A envoyer imperativement en partant : sinon la radio continue d'emettre. */
    public static byte[] stop(int radioId) {
        return message(0x0F, id(radioId));
    }

    /** null si la reponse est illisible. */
    public static Reply parse(byte[] d, int len) {
        Reply r = new Reply();
        boolean known = false;
        int[] p = {
                2
        };
        while (p[0] < len) {
            int t = d[p[0]++] & 0xFF;
            if (t == 0x22) {
                int n = p[0] < len ? d[p[0]++] & 0xFF : 0;
                if (n < 3 || p[0] + n > len) {
                    return null;
                }
                int v = 0;
                for (int i = 0; i < n; i++) {
                    v = (v << 8) | (d[p[0]++] & 0xFF);
                }
                r.radioId = v & 0xFFFFFF;
                known = true;
            } else if (t == 0x66 || t == 0x69 || t == 0x51 || t == 0x55) {
                if (p[0] + 8 > len) {
                    break;
                }
                r.lat = int32(d, p[0]) * (90.0 / 2147483648.0);
                r.lon = int32(d, p[0] + 4) * (180.0 / 2147483648.0);
                r.hasPosition = true;
                p[0] += 8;
                if (t == 0x51 || t == 0x55) {
                    real(d, p, len); // rayon
                }
                if (t == 0x69 || t == 0x55) {
                    r.alt = real(d, p, len);
                }
                if (t == 0x55) {
                    real(d, p, len); // precision de l'altitude
                }
            } else if (t == 0x34) {
                p[0] += 5;
            } else if (t == 0x56) {
                p[0] += 1;
            } else if (t == 0x6C || t == 0x70) {
                real(d, p, len);
            } else if (t == 0x38) {
                r.status = 0;
            } else if (t == 0x37) {
                r.status = (int) varint(d, p, len)[0];
            } else {
                break; // element inconnu, donc de longueur inconnue
            }
        }
        return known ? r : null;
    }

    private static int int32(byte[] d, int o) {
        return ((d[o] & 0xFF) << 24) | ((d[o + 1] & 0xFF) << 16) | ((d[o + 2] & 0xFF) << 8)
                | (d[o + 3] & 0xFF);
    }

    /** {valeur, nombre d'octets}. */
    private static long[] varint(byte[] d, int[] p, int len) {
        long v = 0;
        int n = 0;
        while (p[0] < len && n < 5) {
            int b = d[p[0]++] & 0xFF;
            n++;
            v = (v << 7) | (b & 0x7F);
            if (b < 0x80) {
                break;
            }
        }
        return new long[] {
                v, n
        };
    }

    private static double real(byte[] d, int[] p, int len) {
        long whole = varint(d, p, len)[0];
        long[] f = varint(d, p, len);
        return whole + (f[1] == 0 ? 0 : f[0] / Math.pow(128, f[1]));
    }
}
