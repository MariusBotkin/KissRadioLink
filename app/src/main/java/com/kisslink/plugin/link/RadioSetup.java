package com.kisslink.plugin.link;

/** Reglages a envoyer a la radio par le cable. */
public final class RadioSetup {
    public static final int DEFAULT_TALKGROUP = 9;

    /** 0 : garder le canal affiche. */
    public final long hz;
    public final int colorCode;
    public final int slot;
    public final int talkgroup;

    public RadioSetup(long hz, int colorCode, int slot, int talkgroup) {
        this.hz = hz;
        this.colorCode = colorCode;
        this.slot = slot;
        this.talkgroup = talkgroup;
    }

    /** "433,65" ou "433.650" en Hz, 0 si vide. */
    public static long parseMhz(String s) {
        String t = s.trim().replace(',', '.');
        if (t.isEmpty()) {
            return 0;
        }
        if (!t.matches("[0-9]{2,4}(\\.[0-9]{1,6})?")) {
            throw new IllegalArgumentException(s);
        }
        return Math.round(Double.parseDouble(t) * 1_000_000);
    }
}
