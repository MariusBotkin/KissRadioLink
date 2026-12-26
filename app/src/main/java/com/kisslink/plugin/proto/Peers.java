package com.kisslink.plugin.proto;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Radios Motorola a joindre, en texte : "1001 1002/usb 1003/gps".
 * Adresse IP sur l'air : 12.x = la radio, 13.x = l'appareil branche en USB derriere elle,
 * 14.x = l'appareil relie en Bluetooth. x = identifiant DMR.
 */
public final class Peers {
    public enum Kind {
        BLUETOOTH, USB, GPS
    }

    public static final class Peer {
        public final int id;
        public final Kind kind;

        Peer(int id, Kind kind) {
            this.id = id;
            this.kind = kind;
        }

        public String address() {
            int net = kind == Kind.GPS ? 12 : kind == Kind.USB ? 13 : 14;
            return net + "." + (id >> 16) + "." + ((id >> 8) & 0xFF) + "." + (id & 0xFF);
        }
    }

    private Peers() {
    }

    /** Leve IllegalArgumentException avec l'element fautif. */
    public static List<Peer> parse(String text) {
        List<Peer> out = new ArrayList<>();
        for (String s : text.trim().split("[\\s,;]+")) {
            if (s.isEmpty()) {
                continue;
            }
            String[] p = s.toLowerCase(Locale.US).split("/", 2);
            Kind k;
            if (p.length == 1 || p[1].equals("bt")) {
                k = Kind.BLUETOOTH;
            } else if (p[1].equals("usb")) {
                k = Kind.USB;
            } else if (p[1].equals("gps")) {
                k = Kind.GPS;
            } else {
                throw new IllegalArgumentException(s);
            }
            if (!p[0].matches("\\d{1,8}")) {
                throw new IllegalArgumentException(s);
            }
            int id = Integer.parseInt(p[0]);
            if (id < 1 || id > 16776415) {
                throw new IllegalArgumentException(s);
            }
            out.add(new Peer(id, k));
        }
        return out;
    }
}
