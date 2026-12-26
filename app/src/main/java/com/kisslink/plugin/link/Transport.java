package com.kisslink.plugin.link;

import com.kisslink.plugin.proto.Kiss;
import com.kisslink.plugin.proto.Pacer;

import java.io.IOException;

/** Liaison vers une radio : tuyau d'octets KISS, ou paquets. open() et send() bloquent. */
interface Transport {
    interface Listener {
        void onBytes(Transport from, byte[] data, int length);

        /** Trame AX.25 entiere, pour les liaisons en paquets. */
        void onPacket(Transport from, byte[] ax25);

        /** Position d'une radio sans le plugin, donnee par sa propre radio. */
        void onRadioPosition(Transport from, int radioId, double lat, double lon, double alt);

        void onNote(Transport from, String line);

        void onClosed(Transport from, String reason);
    }

    void open() throws IOException;

    void write(byte[] kissFrame) throws IOException;

    default void send(byte[] ax25) throws IOException {
        write(Kiss.frame(Kiss.CMD_DATA, ax25));
    }

    /** Duree d'antenne estimee d'une trame. */
    default long airtimeMs(int ax25Length) {
        return Pacer.airtimeMs(ax25Length);
    }

    /** Peut etre appele depuis n'importe quel fil, plusieurs fois. */
    void close();

    /** Rappel affiche une fois connecte, ou null. */
    String advice();

    /** Liaison par cable serie simple (pas une radio avec son propre port USB). */
    boolean isPlainSerial();

    /** Silence a laisser entre deux trames. */
    default long gapMs() {
        return 600;
    }

    /** AnyTone 878 en Bluetooth LE. */
    default boolean isAnytone() {
        return false;
    }

    /** Donnees DMR a travers une DM-32. */
    default boolean isDmr() {
        return false;
    }

    /** Groupe DMR destinataire, pour isDmr(). */
    default void useTalkgroup(int id) {
    }
}
