package com.kisslink.plugin.proto;

import java.io.ByteArrayOutputStream;

/** Trames KISS : encodage et decodage en flux. Aucune dependance Android. */
public final class Kiss {
    public static final int FEND = 0xC0;
    public static final int FESC = 0xDB;
    public static final int TFEND = 0xDC;
    public static final int TFESC = 0xDD;

    public static final int CMD_DATA = 0;
    public static final int CMD_SET_HARDWARE = 6;

    /** Une trame plus longue que ca est du bruit : on la jette. */
    private static final int MAX_FRAME = 2048;

    private Kiss() {
    }

    public static byte[] frame(int command, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(body.length + 8);
        out.write(FEND);
        out.write(command & 0x0F);
        for (byte raw : body) {
            int b = raw & 0xFF;
            if (b == FEND) {
                out.write(FESC);
                out.write(TFEND);
            } else if (b == FESC) {
                out.write(FESC);
                out.write(TFESC);
            } else {
                out.write(b);
            }
        }
        out.write(FEND);
        return out.toByteArray();
    }

    public interface Sink {
        void onFrame(int command, byte[] body);
    }

    /** Decodeur en flux : accepte des morceaux de n'importe quelle taille. */
    public static final class Decoder {
        private final Sink sink;
        private final ByteArrayOutputStream cur = new ByteArrayOutputStream();
        private boolean inFrame;
        private boolean escaped;
        private boolean bad;

        public Decoder(Sink sink) {
            this.sink = sink;
        }

        public void feed(byte[] data, int length) {
            for (int i = 0; i < length; i++) {
                int b = data[i] & 0xFF;
                if (b == FEND) {
                    if (inFrame && !bad && !escaped && cur.size() > 1) {
                        byte[] f = cur.toByteArray();
                        byte[] body = new byte[f.length - 1];
                        System.arraycopy(f, 1, body, 0, body.length);
                        sink.onFrame(f[0] & 0x0F, body);
                    }
                    cur.reset();
                    inFrame = true;
                    escaped = false;
                    bad = false;
                } else if (inFrame && !bad) {
                    if (escaped) {
                        escaped = false;
                        if (b == TFEND) {
                            cur.write(FEND);
                        } else if (b == TFESC) {
                            cur.write(FESC);
                        } else {
                            bad = true;
                        }
                    } else if (b == FESC) {
                        escaped = true;
                    } else {
                        cur.write(b);
                    }
                    if (cur.size() > MAX_FRAME) {
                        bad = true;
                    }
                }
            }
        }
    }
}
