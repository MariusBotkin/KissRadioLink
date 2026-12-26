package com.kisslink.plugin.link;

/** Une radio choisie par l'utilisateur, memorisable en une ligne de texte. */
public final class Target {
    public enum Kind {
        BLE, SPP, USB, TCP, MOTO, DMR
    }

    public final Kind kind;
    /** Adresse Bluetooth, "vendeur:produit" USB, "hote:port", ou "bt" / "usb" pour Motorola. */
    public final String address;
    public final String name;

    public Target(Kind kind, String address, String name) {
        this.kind = kind;
        this.address = address;
        this.name = name == null || name.isEmpty() ? address : name;
    }

    public String save() {
        return kind.name() + "\n" + address + "\n" + name;
    }

    public static Target load(String s) {
        if (s == null) {
            return null;
        }
        String[] p = s.split("\n", 3);
        if (p.length != 3) {
            return null;
        }
        try {
            return new Target(Kind.valueOf(p[0]), p[1], p[2]);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public String label() {
        switch (kind) {
            case BLE:
                return name + "  (Bluetooth LE)";
            case SPP:
                return name + "  (Bluetooth classique)";
            case USB:
                return name + "  (câble USB)";
            case MOTO:
            case DMR:
                return name;
            default:
                return name + "  (réseau)";
        }
    }
}
