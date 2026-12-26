package com.kisslink.plugin.atak;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import com.kisslink.plugin.link.RadioSetup;
import com.kisslink.plugin.link.Target;
import com.kisslink.plugin.proto.Peers;
import com.kisslink.plugin.proto.Vault;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Reglages, ranges dans les preferences d'ATAK (le plugin n'a pas les siennes). */
@SuppressWarnings("deprecation")
public final class Prefs {
    private static final String P = "kisslink_";
    public static final int MIN_INTERVAL_S = 15;

    private final SharedPreferences sp;

    public Prefs(Context atakContext) {
        sp = PreferenceManager.getDefaultSharedPreferences(atakContext);
    }

    public Vault.Mode mode() {
        try {
            return Vault.Mode.valueOf(sp.getString(P + "mode", "OPEN"));
        } catch (IllegalArgumentException e) {
            return Vault.Mode.OPEN;
        }
    }

    public String network() {
        return sp.getString(P + "network", "");
    }

    public String secret() {
        return new KeyBox(sp).load();
    }

    /** Le mode n'est enregistre que si la phrase l'a ete : jamais de mode sans cle. */
    public void setSecurity(Vault.Mode mode, String network, String secret)
            throws GeneralSecurityException, IOException {
        if (mode != Vault.Mode.OPEN) {
            new KeyBox(sp).save(secret);
        }
        sp.edit().putString(P + "mode", mode.name()).putString(P + "network", network).apply();
    }

    public String peersText() {
        return sp.getString(P + "peers", "");
    }

    public List<Peers.Peer> peers() {
        try {
            return Peers.parse(peersText());
        } catch (IllegalArgumentException e) {
            return Collections.emptyList();
        }
    }

    public void setPeers(String text) {
        sp.edit().putString(P + "peers", text).apply();
    }

    public boolean sendAlerts() {
        return sp.getBoolean(P + "alerts", true);
    }

    public void setSendAlerts(boolean on) {
        sp.edit().putBoolean(P + "alerts", on).apply();
    }

    public String callsign() {
        return sp.getString(P + "callsign", "");
    }

    /** Tire au hasard la premiere fois : deux telephones neufs n'ont pas le meme numero. */
    public synchronized int ssid() {
        int n = sp.getInt(P + "ssid", -1);
        if (n < 0) {
            n = 1 + new Random().nextInt(15);
            sp.edit().putInt(P + "ssid", n).apply();
        }
        return n;
    }

    public int intervalSeconds() {
        return Math.max(MIN_INTERVAL_S, sp.getInt(P + "interval", 120));
    }

    public int baud() {
        return sp.getInt(P + "baud", 115200);
    }

    public boolean limitSerial() {
        return sp.getBoolean(P + "limit_serial", true);
    }

    public boolean sendPosition() {
        return sp.getBoolean(P + "position", false);
    }

    public boolean sendChat() {
        return sp.getBoolean(P + "chat", true);
    }

    public boolean sendMarkers() {
        return sp.getBoolean(P + "markers", true);
    }

    public String anytoneCode() {
        return sp.getString(P + "anytone_code", "");
    }

    public void setAnytoneCode(String code) {
        sp.edit().putString(P + "anytone_code", code).apply();
    }

    /** Derniers reglages envoyes a la DM-32. */
    public String radioFrequency() {
        return sp.getString(P + "radio_mhz", "");
    }

    public int radioColorCode() {
        return sp.getInt(P + "radio_cc", 1);
    }

    public int radioSlot() {
        return sp.getInt(P + "radio_slot", 1);
    }

    public int radioTalkgroup() {
        return sp.getInt(P + "radio_tg", RadioSetup.DEFAULT_TALKGROUP);
    }

    public void setRadio(String mhz, int colorCode, int slot, int talkgroup) {
        sp.edit().putString(P + "radio_mhz", mhz).putInt(P + "radio_cc", colorCode)
                .putInt(P + "radio_slot", slot).putInt(P + "radio_tg", talkgroup).apply();
    }

    public Target lastTarget() {
        return Target.load(sp.getString(P + "target", null));
    }

    public String team() {
        return sp.getString("locationTeam", "Cyan");
    }

    public void setIdentity(String callsign, int ssid) {
        sp.edit().putString(P + "callsign", callsign).putInt(P + "ssid", ssid).apply();
    }

    public void setLink(int intervalSeconds, int baud, boolean limitSerial) {
        sp.edit().putInt(P + "interval", intervalSeconds).putInt(P + "baud", baud)
                .putBoolean(P + "limit_serial", limitSerial).apply();
    }

    public void setSendPosition(boolean on) {
        sp.edit().putBoolean(P + "position", on).apply();
    }

    public void setSendChat(boolean on) {
        sp.edit().putBoolean(P + "chat", on).apply();
    }

    public void setSendMarkers(boolean on) {
        sp.edit().putBoolean(P + "markers", on).apply();
    }

    public void setLastTarget(Target t) {
        sp.edit().putString(P + "target", t.save()).apply();
    }
}
