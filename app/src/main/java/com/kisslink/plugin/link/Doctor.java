package com.kisslink.plugin.link;

import com.kisslink.plugin.proto.DebugLink;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Demande a une radio sous firmware RadioFoundry (DM-32) ou elle en est, et le dit en clair.
 * Tout se passe sur le fil de travail de RadioLink.
 */
final class Doctor implements Examiner {
    private static final int REPLY_MS = 900;
    private static final int LISTEN_MS = 30_000;
    /** Le temps d'attendre un canal libre, le preambule et la trame. */
    private static final int TEST_MS = 6_000;

    private final Object lock = new Object();
    private final DebugLink.Parser parser = new DebugLink.Parser(this::onReply);
    private final Transport tr;
    private final Log log;
    private final boolean dmr;
    private boolean sealed;
    private int seq;
    private int waiting = -1;
    private byte[] reply;

    /** dmr : la radio sert en donnees DMR, sinon en KISS FM. */
    Doctor(Transport tr, Log log, boolean dmr) {
        this.tr = tr;
        this.log = log;
        this.dmr = dmr;
    }

    /** Octets recus, depuis le fil de lecture. */
    @Override
    public void feed(byte[] data, int length) {
        parser.feed(data, length);
    }

    private void onReply(int command, int s, byte[] payload) {
        synchronized (lock) {
            if (s == waiting) {
                reply = payload;
                waiting = -1;
                lock.notifyAll();
            }
        }
    }

    /** null : pas de reponse. */
    private byte[] ask(int command, byte[] payload) throws IOException {
        for (int tries = 0; tries < 2; tries++) {
            int s;
            synchronized (lock) {
                seq = (seq + 1) & 0xFF;
                s = seq;
                waiting = s;
                reply = null;
            }
            tr.write(DebugLink.frame(command, s, payload));
            long end = System.nanoTime() + REPLY_MS * 1_000_000L;
            synchronized (lock) {
                long left;
                while (reply == null && (left = (end - System.nanoTime()) / 1_000_000L) > 0) {
                    pause(left);
                }
                waiting = -1;
                if (reply != null) {
                    return reply;
                }
            }
        }
        return null;
    }

    private void pause(long ms) throws IOException {
        try {
            lock.wait(ms);
        } catch (InterruptedException e) {
            throw new IOException("arrêt");
        }
    }

    /** Vrai quand le plugin chiffre : le diagnostic previent si la frequence est amateur. */
    @Override
    public void setSealed(boolean on) {
        sealed = on;
    }

    /** L'etat de la radio, ou null si elle ne repond pas. */
    private Map<String, String> read() throws IOException {
        Map<String, String> all = new LinkedHashMap<>();
        int[] sections = dmr ? new int[] {
                DebugLink.VIEW_CORE, DebugLink.VIEW_DMR, DebugLink.VIEW_DMR_IP
        } : new int[] {
                DebugLink.VIEW_CORE, DebugLink.VIEW_APRS, DebugLink.VIEW_APRS_SET
        };
        for (int section : sections) {
            byte[] r = ask(DebugLink.GET_VIEW, new byte[] {
                    (byte) section
            });
            if (r == null) {
                return null;
            }
            all.putAll(DebugLink.view(r));
        }
        if (dmr) {
            tr.useTalkgroup("1".equals(all.get("dmr.target_private")) ? 0
                    : (int) number(all, "dmr.target_id"));
        }
        return all;
    }

    private static long number(Map<String, String> m, String key) {
        String v = m.get(key);
        try {
            return v == null ? 0 : Long.parseLong(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String mhz(long hz) {
        return String.format(Locale.FRANCE, "%.4f MHz", hz / 1e6);
    }

    private static String base(String call) {
        int dash = call.indexOf('-');
        return dash < 0 ? call : call.substring(0, dash);
    }

    private static boolean isMode(Map<String, String> m, String mode) {
        return mode.equalsIgnoreCase(m.get("mode"));
    }

    /** Bandes amateur 2 m et 70 cm en Europe. */
    static boolean amateur(long hz) {
        return (hz >= 144_000_000L && hz < 146_000_000L)
                || (hz >= 430_000_000L && hz < 440_000_000L);
    }

    /** Rappels, sans rien bloquer : le choix de la frequence appartient a l'utilisateur. */
    private void remind(long hz) {
        if (hz == 0) {
            return;
        }
        if (hz == 144_800_000L) {
            log.line("Rappel : 144,8000 MHz est réservée à l'APRS en Europe.");
        } else if (!amateur(hz)) {
            log.line("Rappel : " + mhz(hz) + " n'est pas une fréquence amateur en Europe. "
                    + "Il te faut une autorisation pour y émettre.");
        } else if (sealed) {
            log.line("⚠ Mode Privé AES-256 sur une fréquence amateur : c'est interdit. "
                    + "Passe en « Amateur signé » dans Sécurité.");
        }
    }

    /** Ce qui empeche d'emettre ou de recevoir. */
    private List<String> problems(Map<String, String> m, String call) {
        List<String> out = new ArrayList<>();
        if (dmr) {
            if ("0".equals(m.get("dmr.built"))) {
                out.add("ce firmware est compilé sans DMR");
                return out;
            }
            if (number(m, "dmr.own_id") == 0) {
                out.add("elle n'a pas d'identifiant DMR. Mets-en un, différent sur chaque radio, "
                        + "dans Paramètres › Ma radio");
            }
            if (!isMode(m, "dmr")) {
                out.add("le canal est en " + mode(m) + ", il faut du DMR");
            } else if (number(m, "dmr.target_id") == 0
                    || "1".equals(m.get("dmr.target_private"))) {
                out.add("le canal n'appelle pas un groupe DMR");
            }
        } else {
            kissProblems(m, call, out);
        }
        if ("0".equals(m.get("can_tx"))) {
            out.add("l'émission est bloquée dans la radio");
        }
        return out;
    }

    private static String mode(Map<String, String> m) {
        String v = m.get("mode");
        return v == null || v.isEmpty() ? "mode inconnu" : v.toUpperCase(Locale.US);
    }

    private static void kissProblems(Map<String, String> m, String call, List<String> out) {
        if ("0".equals(m.get("aprs.built")) || "0".equals(m.get("aprs.afsk_built"))) {
            out.add("ce firmware est compilé sans APRS en FM, il ne peut pas faire de KISS. "
                    + "Utilise « DM-32 en DMR »");
            return;
        }
        if ("0".equals(m.get("set.aprs_kiss"))) {
            out.add("« KISS on USB » est coupé");
        }
        String radio = m.containsKey("aprs.call") ? m.get("aprs.call") : "";
        if (radio.isEmpty()) {
            out.add("elle n'a pas d'indicatif");
        } else if (!base(radio).equals(call)) {
            out.add("elle a l'indicatif " + base(radio) + " et le plugin "
                    + (call.isEmpty() ? "n'en a pas" : call));
        }
        long data = number(m, "aprs.freq_hz");
        String block = m.get("aprs.block");
        if ("no_freq".equals(block)) {
            out.add("sa fréquence APRS n'est pas réglée");
        } else if ("not_amateur".equals(block)) {
            out.add("son firmware refuse le KISS sur " + mhz(data)
                    + ". Sur cette fréquence, connecte « DM-32 en DMR »");
        } else if ("no_afsk".equals(block)) {
            out.add("elle n'a pas de modem FM");
        }
        long channel = number(m, "rx_hz");
        if (data != 0 && channel != 0 && data != channel) {
            out.add("le canal affiché (" + mhz(channel) + ") n'est pas la fréquence APRS ("
                    + mhz(data) + ") : elle émettrait sans rien recevoir");
        }
        if (m.get("mode") != null && !isMode(m, "fm")) {
            out.add("le canal est en " + mode(m) + ", il faut du FM");
        }
    }

    /** A la connexion. Renvoie false si la radio ne parle pas ce langage. */
    @Override
    public boolean checkUp(String call) throws IOException {
        Map<String, String> m = read();
        if (m == null) {
            log.line("La radio n'a pas répondu au diagnostic. Normal si ce n'est pas un firmware "
                    + "RadioFoundry. Sinon, enfonce bien la fiche du câble et rallume la radio.");
            return false;
        }
        return say(m, call);
    }

    /** Sur le cable nu, avant d'ouvrir la liaison de donnees. */
    void enterDmr() throws IOException {
        Map<String, String> m = read();
        if (m == null) {
            throw new IOException("la radio ne répond pas sur le câble. Enfonce bien la fiche, "
                    + "éteins-la et rallume-la. Il faut un firmware RadioFoundry");
        }
        if ("0".equals(m.get("dmr.built"))) {
            throw new IOException("le firmware de la radio est compilé sans DMR");
        }
        if (number(m, "dmr.own_id") == 0) {
            throw new IOException("la radio n'a pas d'identifiant DMR. Mets-en un, différent sur "
                    + "chaque radio, dans Paramètres › Ma radio");
        }
        byte[] r = ask(DebugLink.RADIO, DebugLink.ppp());
        if (r != null && r.length > 0 && r[0] != 0) {
            throw new IOException("ce firmware ne sait pas passer des données en DMR par le câble. "
                    + "Prends la version complète sur le flasheur");
        }
    }

    private long frequency(Map<String, String> m) {
        return dmr ? number(m, "tx_hz") : number(m, "aprs.freq_hz");
    }

    private boolean say(Map<String, String> m, String call) {
        List<String> bad = problems(m, call);
        if (bad.isEmpty()) {
            log.line(dmr ? "✓ Radio prête en DMR : ID " + m.get("dmr.own_id") + ", groupe "
                    + m.get("dmr.target_id") + ", code couleur " + m.get("dmr.cc") + ", slot "
                    + m.get("dmr.ts") + ", " + mhz(frequency(m)) + "."
                    : "✓ Radio prête : " + m.get("aprs.call") + " sur " + mhz(frequency(m)) + ".");
        } else {
            for (String b : bad) {
                log.line("⚠ Radio : " + b + ".");
            }
            log.line("Touche « Régler la radio » pour corriger.");
        }
        remind(frequency(m));
        return !"0".equals(m.get("set.aprs_kiss"));
    }

    /** Envoie une trame et regarde ce que la radio en fait. */
    @Override
    public void test(byte[] ax25, String call) throws IOException {
        Map<String, String> before = read();
        if (before != null && !problems(before, call).isEmpty()) {
            log.line("⚠ Rien n'a été émis.");
            say(before, call);
            return;
        }
        tr.send(ax25);
        if (before == null) {
            log.line("Trame envoyée dans le câble, mais la radio ne répond pas au diagnostic : "
                    + "impossible de savoir si elle a émis.");
            return;
        }
        String sent = dmr ? "ip.sent" : "aprs.rf_sent";
        String refused = dmr ? "ip.failed" : "aprs.host_dropped";
        long end = System.nanoTime() + TEST_MS * 1_000_000L;
        Map<String, String> now = before;
        while (System.nanoTime() < end) {
            synchronized (lock) {
                pause(700);
            }
            Map<String, String> m = read();
            if (m == null) {
                continue;
            }
            now = m;
            if (number(m, sent) > number(before, sent)) {
                log.line("✓ La radio a émis sur " + mhz(frequency(m))
                        + (dmr ? ", groupe " + m.get("dmr.target_id") + "." : "."));
                return;
            }
            if (number(m, refused) > number(before, refused)) {
                break;
            }
        }
        if (dmr) {
            log.line(number(now, refused) > number(before, refused)
                    ? "⚠ La radio n'a pas pu émettre : canal occupé, ou émission interdite sur ce canal."
                    : "⚠ La radio n'a pas encore émis. Vérifie que le canal est libre, et coupe le "
                            + "balayage et la double écoute.");
        } else if (number(now, refused) > number(before, refused)) {
            log.line("⚠ La radio a refusé la trame : trop d'envois à la suite. "
                    + "Attends 30 secondes et recommence.");
        } else if (number(now, "aprs.host_in") == number(before, "aprs.host_in")) {
            log.line("⚠ La trame n'est pas arrivée jusqu'au modem de la radio. "
                    + "Éteins et rallume la radio, puis reconnecte.");
        } else {
            log.line("⚠ La radio a la trame mais attend pour émettre (raison : "
                    + now.get("aprs.rf_fail") + "). Vérifie le squelch, et coupe le balayage, "
                    + "la double écoute et le moniteur.");
        }
    }

    @Override
    public void listen(Counter plugin) throws IOException {
        Map<String, String> before = read();
        long end = System.nanoTime() + LISTEN_MS * 1_000_000L;
        Map<String, String> now = before;
        boolean open = false;
        while (System.nanoTime() < end && plugin.frames() == 0) {
            synchronized (lock) {
                pause(400);
            }
            Map<String, String> m = read();
            if (m != null) {
                now = m;
                open |= "rx".equalsIgnoreCase(m.get("state"));
            }
        }
        if (plugin.frames() > 0) {
            log.line("✓ Réception : la trame est arrivée jusqu'au plugin.");
        } else if (now == null || before == null) {
            log.line("⚠ Rien reçu, et la radio ne répond pas au diagnostic.");
        } else if (dmr) {
            log.line(open ? "⚠ La radio a entendu un signal, mais pas de données DMR pour ce groupe. "
                    + "Une 878 ou une autre radio en FM ne peut pas être reçue en DMR : connecte "
                    + "« DM-32 en FM (KISS) »."
                    : "⚠ La radio n'a rien entendu. Vérifie la fréquence, le code couleur, le slot "
                            + "et le groupe.");
        } else {
            lost(before, now, open);
        }
    }

    /** KISS FM : la radio compte ce qu'elle entend, ce qui permet de situer la perte. */
    private void lost(Map<String, String> a, Map<String, String> b, boolean open) {
        long decoded = number(b, "aprs.rx_frames") - number(a, "aprs.rx_frames");
        long broken = number(b, "aprs.rx_fcs_errors") - number(a, "aprs.rx_fcs_errors");
        if (decoded > 0) {
            log.line("⚠ La radio a décodé la trame mais ne l'a pas passée au plugin. Éteins-la, "
                    + "rallume-la et reconnecte.");
        } else if ("0".equals(b.get("set.aprs_rx"))) {
            log.line("⚠ La réception APRS est coupée dans la radio. Touche « Régler la radio ».");
        } else if ("0".equals(b.get("aprs.rx_listening"))) {
            log.line("⚠ La radio n'écoute pas les données. Il faut un canal FM exactement sur sa "
                    + "fréquence APRS : canal " + mhz(number(b, "rx_hz")) + ", APRS "
                    + mhz(number(b, "aprs.freq_hz")) + ", mode " + mode(b)
                    + ". Touche « Régler la radio ».");
        } else if (broken > 0) {
            log.line("⚠ La radio entend des données mais elles sont abîmées. Éloigne les deux radios "
                    + "de quelques mètres, mets-les en puissance basse, et la même largeur de "
                    + "canal (25 kHz) sur les deux.");
        } else if (open) {
            log.line("⚠ La radio entend un signal, mais ne reconnaît pas de données. Mets 25 kHz des "
                    + "deux côtés et coupe les tonalités. Niveau reçu : " + b.get("aprs.rx_peak")
                    + ".");
        } else {
            log.line("⚠ La radio n'a rien entendu pendant l'écoute. Vérifie la fréquence des deux "
                    + "côtés.");
        }
        log.line("Détail : décodées " + decoded + ", abîmées " + broken + ", débuts de trame "
                + (number(b, "aprs.rx_hdlc_frames") - number(a, "aprs.rx_hdlc_frames"))
                + ", niveau " + b.get("aprs.rx_peak") + ".");
    }

    /** Regle la radio, a la demande de l'utilisateur. */
    @Override
    public void setUp(String call, RadioSetup s) throws IOException {
        Map<String, String> m = read();
        if (m == null) {
            log.line("⚠ La radio ne répond pas, rien n'a été changé.");
            return;
        }
        String wanted = dmr ? "dmr" : "fm";
        boolean ok = true;
        long hz = s.hz;
        if (hz == 0 && !isMode(m, wanted)) {
            hz = number(m, "rx_hz");
        }
        if (hz != 0) {
            // Le VFO : les canaux enregistres de la radio ne sont pas touches
            ok = radio(DebugLink.vfo(true)) & radio(DebugLink.mode(dmr ? 1 : 0, 0xFF, 0))
                    & radio(DebugLink.frequency(hz));
        }
        if (hz != 0 && !dmr) {
            ok &= radio(DebugLink.wide()); // 25 kHz, comme sur la 878
        }
        if (dmr) {
            ok &= radio(DebugLink.mode(0xFF, s.colorCode, s.slot))
                    & radio(DebugLink.talkgroup(s.talkgroup));
        }
        synchronized (lock) {
            pause(800);
        }
        m = read();
        if (m == null) {
            log.line("⚠ La radio ne répond plus.");
            return;
        }
        if (hz != 0 && number(m, "rx_hz") != hz) {
            log.line("⚠ La radio a refusé " + mhz(hz) + " : elle est restée sur "
                    + mhz(number(m, "rx_hz")) + ". Cette fréquence est hors de ses bandes.");
            return;
        }
        if (!dmr) {
            ok &= setUpKiss(m, call);
            m = read();
        }
        if (!ok) {
            log.line("⚠ La radio a refusé une partie des réglages.");
        }
        if (m != null) {
            say(m, call);
        }
    }

    private boolean setUpKiss(Map<String, String> m, String call) throws IOException {
        long rx = number(m, "rx_hz");
        if (rx != number(m, "tx_hz")) {
            log.line("⚠ Ce canal a un décalage de relais. Donne une fréquence, ou prends un canal "
                    + "simplex.");
            return false;
        }
        boolean ok = apply(DebugLink.APRS, DebugLink.set(DebugLink.F_FREQ_HZ, rx))
                & apply(DebugLink.APRS, DebugLink.set(DebugLink.F_REGION, DebugLink.REGION_CUSTOM))
                & apply(DebugLink.APRS, DebugLink.set(DebugLink.F_RX, 1));
        if ("0".equals(m.get("set.aprs_kiss"))) {
            ok &= apply(DebugLink.APRS, DebugLink.set(DebugLink.F_KISS, 1));
        }
        String radio = m.containsKey("aprs.call") ? m.get("aprs.call") : "";
        if (!base(radio).equals(call)) {
            ok &= apply(DebugLink.APRS, DebugLink.callsign(call));
            log.line("Indicatif " + call + " donné à la radio jusqu'à son extinction. Pour le garder, "
                    + "mets-le comme nom de la radio.");
        }
        // Le firmware applique l'indicatif et la frequence avec un peu de retard
        synchronized (lock) {
            pause(1500);
        }
        return ok;
    }

    private boolean radio(byte[] payload) throws IOException {
        boolean ok = apply(DebugLink.RADIO, payload);
        synchronized (lock) {
            pause(150); // la radio n'accepte pas deux demandes collees
        }
        return ok;
    }

    private boolean apply(int command, byte[] payload) throws IOException {
        byte[] r = ask(command, payload);
        return r != null && r.length > 0 && r[0] == 0;
    }
}
