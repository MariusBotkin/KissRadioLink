package com.kisslink.plugin.proto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Contenu du champ info : type (1), longueur (2), donnees. Format repris de BTECH Relay et
 * de son derive UV-CORE (licence MIT) pour rester compatible sur l'air.
 */
public final class Packet {
    public static final int COT = 1;
    public static final int CHAT = 2;
    public static final int GPS = 3;
    public static final int PING = 4;
    public static final int COT_FRAGMENT = 6;
    // Types propres a KISS Radio Link : les autres plugins les ignorent
    public static final int REPAIR = 0x22;
    public static final int DIRECT = 0x23;
    public static final int DIRECT_ACK = 0x24;
    public static final int POINT = 0x25;

    /** Texte de chat par trame, en octets UTF-8. */
    public static final int MAX_CHAT_BYTES = 160;

    public final int type;
    public final byte[] payload;

    public Packet(int type, byte[] payload) {
        this.type = type;
        this.payload = payload;
    }

    public byte[] encode() {
        return ByteBuffer.allocate(3 + payload.length).put((byte) type)
                .putShort((short) payload.length).put(payload).array();
    }

    public static Packet decode(byte[] d) {
        if (d == null || d.length < 3) {
            return null;
        }
        int len = ((d[1] & 0xFF) << 8) | (d[2] & 0xFF);
        if (len > d.length - 3) {
            return null;
        }
        return new Packet(d[0] & 0xFF, Arrays.copyOfRange(d, 3, 3 + len));
    }

    // --- Position ---

    public static final class Position {
        public double lat;
        public double lon;
        public double alt;
        public double speed;
        public double course;
        /** -1 si inconnue. */
        public int battery = -1;
        public String name = "";
        public String team;
    }

    public static Packet position(String callsign, Position p) {
        byte[] ext = ("|" + clip(p.name, 24) + "\0" + clip(p.team, 16))
                .getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(22 + ext.length);
        b.put(fixed(callsign));
        b.putInt((int) Math.round(p.lat * 1e7));
        b.putInt((int) Math.round(p.lon * 1e7));
        b.putShort((short) clamp(p.alt, -32768, 32767));
        b.putShort((short) clamp(p.speed * 100, 0, 65535));
        b.putShort((short) clamp(p.course * 100, 0, 36000));
        b.put((byte) (p.battery >= 0 ? 0x05 : 0x01));
        b.put((byte) clamp(p.battery, 0, 100));
        b.put(ext);
        return new Packet(GPS, b.array());
    }

    public static Position readPosition(byte[] d) {
        if (d.length < 22) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(d);
        byte[] call = new byte[6];
        b.get(call);
        Position p = new Position();
        p.name = ascii(call);
        p.lat = b.getInt() / 1e7;
        p.lon = b.getInt() / 1e7;
        p.alt = b.getShort();
        p.speed = (b.getShort() & 0xFFFF) / 100.0;
        p.course = (b.getShort() & 0xFFFF) / 100.0;
        int flags = b.get();
        int battery = b.get() & 0xFF;
        if ((flags & 4) != 0 && battery <= 100) {
            p.battery = battery;
        }
        if (Math.abs(p.lat) > 90 || Math.abs(p.lon) > 180) {
            return null;
        }
        if (d.length > 23 && d[22] == '|') {
            String ext = new String(d, 23, d.length - 23, StandardCharsets.UTF_8);
            int nul = ext.indexOf('\0');
            String name = (nul < 0 ? ext : ext.substring(0, nul)).trim();
            if (!name.isEmpty()) {
                p.name = name;
            }
            if (nul >= 0 && nul + 1 < ext.length()) {
                p.team = ext.substring(nul + 1).trim();
            }
        }
        return p;
    }

    // --- Chat ---

    public static final class Chat {
        public String sender;
        public String room;
        public int id;
        public String text;

        /** Le salon est coupe a 6 caracteres sur l'air : "All Ch". */
        public boolean isPublic() {
            return room.isEmpty() || room.toUpperCase(java.util.Locale.US).startsWith("ALL");
        }
    }

    public static Packet chat(String callsign, int id, String text) {
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        return new Packet(CHAT, ByteBuffer.allocate(16 + t.length).put(fixed(callsign))
                .put(fixed("All Chat Rooms")).putInt(id).put(t).array());
    }

    public static Chat readChat(byte[] d) {
        if (d.length < 17) {
            return null;
        }
        Chat c = new Chat();
        c.sender = ascii(Arrays.copyOfRange(d, 0, 6));
        c.room = ascii(Arrays.copyOfRange(d, 6, 12));
        c.id = ByteBuffer.wrap(d, 12, 4).getInt();
        c.text = new String(d, 16, d.length - 16, StandardCharsets.UTF_8);
        return c;
    }

    /** Coupe un long message sans jamais casser un caractere accentue ou un emoji. */
    public static List<String> splitText(String text, int maxBytes) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int size = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            String s = new String(Character.toChars(cp));
            int n = s.getBytes(StandardCharsets.UTF_8).length;
            if (size + n > maxBytes && cur.length() > 0) {
                parts.add(cur.toString());
                cur.setLength(0);
                size = 0;
            }
            cur.append(s);
            size += n;
            i += Character.charCount(cp);
        }
        if (cur.length() > 0) {
            parts.add(cur.toString());
        }
        return parts;
    }

    // --- Message prive et accuse de reception ---

    public static final class Direct {
        public int id;
        /** Destinataire du message, ou auteur du message accuse. */
        public String target;
        public String text;
    }

    public static Packet direct(int id, String target, String text) {
        byte[] to = target.getBytes(StandardCharsets.US_ASCII);
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        return new Packet(DIRECT, ByteBuffer.allocate(5 + to.length + t.length).putInt(id)
                .put((byte) to.length).put(to).put(t).array());
    }

    public static Packet directAck(int id, String author) {
        return new Packet(DIRECT_ACK, direct(id, author, "").payload);
    }

    public static Direct readDirect(byte[] d) {
        if (d.length < 6 || d[4] < 1 || d[4] > 9 || d.length < 5 + d[4]) {
            return null;
        }
        Direct m = new Direct();
        m.id = ByteBuffer.wrap(d).getInt();
        m.target = new String(d, 5, d[4], StandardCharsets.US_ASCII);
        m.text = new String(d, 5 + d[4], d.length - 5 - d[4], StandardCharsets.UTF_8);
        return m;
    }

    public static Packet ping(String callsign) {
        return new Packet(PING, fixed(callsign));
    }

    // --- outils ---

    private static byte[] fixed(String s) {
        return ((s == null ? "" : s) + "      ").substring(0, 6)
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static String ascii(byte[] b) {
        return new String(b, StandardCharsets.US_ASCII).trim();
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replace("\0", "").trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static int clamp(double v, int lo, int hi) {
        return Double.isNaN(v) ? Math.max(lo, 0) : (int) Math.max(lo, Math.min(hi, v));
    }
}
