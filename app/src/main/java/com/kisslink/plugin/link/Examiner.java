package com.kisslink.plugin.link;

import java.io.IOException;

/** Interroge la radio connectee. Tout est appele sur le fil de travail, sauf feed(). */
interface Examiner {
    interface Log {
        void line(String s);
    }

    /** Octets recus, depuis le fil de lecture. */
    void feed(byte[] data, int length);

    void setSealed(boolean on);

    /** A la connexion. Renvoie false si la radio ne parle pas ce langage. */
    boolean checkUp(String call) throws IOException;

    /** Envoie une trame et dit ce que la radio en a fait. */
    void test(byte[] ax25, String call) throws IOException;

    /** Trames arrivees jusqu'au plugin depuis le debut de l'ecoute. */
    interface Counter {
        int frames();
    }

    /** Ecoute un moment et dit ou une trame se perd. */
    void listen(Counter plugin) throws IOException;

    void setUp(String call, RadioSetup setup) throws IOException;
}
