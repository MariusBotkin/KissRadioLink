package com.kisslink.plugin.proto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Un point de carte en une seule trame, au lieu de trois ou quatre pour le meme CoT compresse :
 * une trame perdue sur quatre suffisait a perdre le point.
 */
public final class Point {
    /** Assez court pour ne pas etre decoupe. */
    static final int MAX = 170;
    private static final int UID_IS_UUID = 1;
    private static final int HAS_COLOR = 2;
    private static final short NO_ALT = Short.MIN_VALUE;

    public String uid = "";
    public String type = "";
    public String how = "";
    public String name = "";
    public String remarks = "";
    public String icon = "";
    public double lat;
    public double lon;
    /** NaN si inconnue. */
    public double alt = Double.NaN;
    public boolean hasColor;
    public int color;
    public int staleMinutes;

    /** null si le point ne tient pas dans une trame. */
    public Packet encode() {
        byte[] id;
        int flags = hasColor ? HAS_COLOR : 0;
        UUID u = uuid(uid);
        if (u != null) {
            flags |= UID_IS_UUID;
            id = ByteBuffer.allocate(16).putLong(u.getMostSignificantBits())
                    .putLong(u.getLeastSignificantBits()).array();
        } else {
            id = uid.getBytes(StandardCharsets.UTF_8);
        }
        byte[][] texts = {
                id, utf(type), utf(how), utf(name), utf(remarks), utf(icon)
        };
        int size = 13 + (hasColor ? 4 : 0);
        for (byte[] t : texts) {
            size += 1 + t.length;
        }
        if (size > MAX || id.length == 0) {
            return null;
        }
        ByteBuffer b = ByteBuffer.allocate(size);
        b.put((byte) flags);
        b.putInt((int) Math.round(lat * 1e7)).putInt((int) Math.round(lon * 1e7));
        b.putShort(Double.isNaN(alt) || Math.abs(alt) > 30_000 ? NO_ALT
                : (short) Math.round(alt));
        b.putShort((short) Math.max(1, Math.min(0xFFFF, staleMinutes)));
        if (hasColor) {
            b.putInt(color);
        }
        for (byte[] t : texts) {
            b.put((byte) t.length).put(t);
        }
        return new Packet(Packet.POINT, b.array());
    }

    /** null si la trame est illisible. */
    public static Point decode(byte[] d) {
        try {
            ByteBuffer b = ByteBuffer.wrap(d);
            Point p = new Point();
            int flags = b.get();
            p.lat = b.getInt() / 1e7;
            p.lon = b.getInt() / 1e7;
            short alt = b.getShort();
            p.alt = alt == NO_ALT ? Double.NaN : alt;
            p.staleMinutes = b.getShort() & 0xFFFF;
            p.hasColor = (flags & HAS_COLOR) != 0;
            if (p.hasColor) {
                p.color = b.getInt();
            }
            byte[] id = bytes(b);
            if ((flags & UID_IS_UUID) != 0) {
                ByteBuffer u = ByteBuffer.wrap(id);
                p.uid = new UUID(u.getLong(), u.getLong()).toString();
            } else {
                p.uid = new String(id, StandardCharsets.UTF_8);
            }
            p.type = text(b);
            p.how = text(b);
            p.name = text(b);
            p.remarks = text(b);
            p.icon = text(b);
            return p.uid.isEmpty() || Math.abs(p.lat) > 90 || Math.abs(p.lon) > 180 ? null : p;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static UUID uuid(String s) {
        try {
            UUID u = UUID.fromString(s);
            return u.toString().equals(s) ? u : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static byte[] utf(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] bytes(ByteBuffer b) {
        byte[] t = new byte[b.get() & 0xFF];
        b.get(t);
        return t;
    }

    private static String text(ByteBuffer b) {
        return new String(bytes(b), StandardCharsets.UTF_8);
    }
}
