package com.kisslink.plugin.link;

import com.kisslink.plugin.proto.Kiss;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

/**
 * AnyTone 878 sous firmware d878-cfw : etat et compte rendu d'emission en Bluetooth LE
 * (anytone878_kitchen, docs/remote.md). Il faut le code de la radio, donne par le flasheur.
 */
final class AnytoneDoctor implements Examiner {
    private static final int TAGGED = 7;
    private static final int REPLY_MS = 2_500;
    private static final int WRITE_MS = 30_000;
    /** Le canal que le plugin cree dans la radio. */
    private static final String NAME = "ATAK";
    /** La radio abandonne apres 3 s sans demarrage ou 30 s d'emission. */
    private static final int TEST_MS = 35_000;

    private final Object lock = new Object();
    private final Transport tr;
    private final Log log;
    private final byte[] key;
    private final Kiss.Decoder decoder = new Kiss.Decoder(this::onKiss);
    private char wanted;
    private byte[] reply;
    private int testId;
    private int tag;

    AnytoneDoctor(Transport tr, Log log, String code) {
        this.tr = tr;
        this.log = log;
        this.key = key(code);
    }

    /** null si le code n'a pas la bonne forme. */
    static byte[] key(String code) {
        String c = clean(code);
        if (c.length() != 8) {
            return null;
        }
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest(("kerchunk:" + c).getBytes(StandardCharsets.US_ASCII));
            return Arrays.copyOf(h, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String clean(String code) {
        return code.toUpperCase(Locale.US).replace('O', '0').replace('I', '1').replace('L', '1')
                .replaceAll("[^0-9A-Z]", "");
    }

    @Override
    public void feed(byte[] data, int length) {
        decoder.feed(data, length);
    }

    private void onKiss(int command, byte[] b) {
        if (command != Kiss.CMD_SET_HARDWARE || b.length < 2 || b[0] != 'r') {
            return;
        }
        synchronized (lock) {
            if (b[1] == wanted) {
                reply = b;
                lock.notifyAll();
            }
        }
    }

    private void expect(char what) {
        synchronized (lock) {
            wanted = what;
            reply = null;
        }
    }

    private byte[] await(long ms) throws IOException {
        long end = System.nanoTime() + ms * 1_000_000L;
        synchronized (lock) {
            long left;
            while (reply == null && (left = (end - System.nanoTime()) / 1_000_000L) > 0) {
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    throw new IOException("arrêt");
                }
            }
            byte[] r = reply;
            reply = null;
            return r;
        }
    }

    private byte[] ask(char command, byte[] argument) throws IOException {
        return ask(command, argument, REPLY_MS);
    }

    private byte[] ask(char command, byte[] argument, long timeoutMs) throws IOException {
        byte[] body = new byte[argument.length + 2];
        body[0] = 'R';
        body[1] = (byte) command;
        System.arraycopy(argument, 0, body, 2, argument.length);
        expect(command);
        tr.write(Kiss.frame(Kiss.CMD_SET_HARDWARE, body));
        return await(timeoutMs);
    }

    /** L'etat de la radio, ou null apres avoir dit pourquoi. */
    private byte[] status() throws IOException {
        if (key == null) {
            log.line("Pour savoir pourquoi la 878 n'émet pas, ajoute son code dans Réglages. "
                    + "C'est le code à 8 caractères donné par le flasheur.");
            return null;
        }
        byte[] login = ask('L', key);
        if (login == null) {
            log.line("⚠ La 878 ne répond pas. Il lui faut le firmware d878-cfw avec l'option "
                    + "Bluetooth. Si elle l'a, éteins-la et rallume-la.");
            return null;
        }
        if (login.length < 3 || login[2] != 1) {
            log.line("⚠ Code de la radio AnyTone refusé. Vérifie-le dans Réglages.");
            return null;
        }
        byte[] s = ask('S', new byte[0]);
        if (s == null || s.length < 24) {
            log.line("⚠ La 878 n'a pas donné son état.");
            return null;
        }
        return s;
    }

    private static long hz(byte[] b, int at) {
        return ((b[at] & 0xFFL) | (b[at + 1] & 0xFFL) << 8 | (b[at + 2] & 0xFFL) << 16
                | (b[at + 3] & 0xFFL) << 24) * 10;
    }

    /** Vrai si la radio peut emettre. */
    private boolean say(byte[] s) {
        // Seconde voie choisie : ses frequences sont 8 octets plus loin
        int at = s[18] == 1 ? 10 : 2;
        long rx = hz(s, at);
        long tx = hz(s, at + 4);
        boolean ok = true;
        if (s[23] == 0) {
            log.line("⚠ 878 : « TNC Mode » est coupé. Active-le en bas du menu principal.");
            ok = false;
        }
        if (s.length > 56 && s[56] == 0) {
            log.line("⚠ 878 : « BLE TX » est coupé, elle reçoit mais n'émet pas. Active-le juste "
                    + "sous « TNC Mode », à chaque démarrage de la radio.");
            ok = false;
        }
        if (rx != tx) {
            log.line("⚠ 878 : le canal a un décalage de relais. Mets un canal FM simplex.");
            ok = false;
        }
        if (s[21] != 0) {
            log.line("878 : le squelch est ouvert. Elle attend un canal libre pour émettre.");
        }
        if (ok) {
            log.line(String.format(Locale.FRANCE, "✓ 878 prête sur %.4f MHz.", tx / 1e6));
        }
        return ok;
    }

    @Override
    public void setSealed(boolean on) {
        // rien a verifier ici
    }

    @Override
    public boolean checkUp(String call) throws IOException {
        byte[] s = status();
        if (s != null) {
            say(s);
        }
        return s != null;
    }

    @Override
    public void test(byte[] ax25, String call) throws IOException {
        byte[] s = status();
        if (s == null) {
            tr.send(ax25);
            log.line("Trame envoyée en Bluetooth. Regarde si la 878 passe en émission.");
            return;
        }
        if (!say(s)) {
            return;
        }
        if (s.length <= 56) {
            tr.send(ax25);
            log.line("Trame envoyée. Ce firmware ne dit pas s'il a émis : prends la dernière "
                    + "version sur le flasheur.");
            return;
        }
        testId = (testId + 1) & 0xFFFF;
        byte[] body = new byte[ax25.length + 2];
        body[0] = (byte) testId;
        body[1] = (byte) (testId >> 8);
        System.arraycopy(ax25, 0, body, 2, ax25.length);
        expect('B');
        tr.write(Kiss.frame(TAGGED, body));
        long end = System.nanoTime() + TEST_MS * 1_000_000L;
        while (true) {
            long left = (end - System.nanoTime()) / 1_000_000L;
            byte[] r = left > 0 ? await(left) : null;
            if (r == null) {
                log.line("⚠ La 878 n'a pas donné de résultat.");
                return;
            }
            if (r.length < 5 || r[2] != body[0] || r[3] != body[1] || r[4] == 0) {
                continue; // 0 : acceptee, la suite arrive
            }
            log.line(outcome(r[4]));
            return;
        }
    }

    @Override
    public void listen(Counter plugin) throws IOException {
        long end = System.nanoTime() + 30_000 * 1_000_000L;
        while (System.nanoTime() < end && plugin.frames() == 0) {
            expect('?');
            await(300);
        }
        if (plugin.frames() > 0) {
            log.line("✓ Réception : la trame est arrivée jusqu'au plugin.");
            return;
        }
        log.line("⚠ Rien reçu de la 878. Vérifie « TNC Mode », la même fréquence des deux côtés, "
                + "25 kHz et aucune tonalité.");
        byte[] s = key == null ? null : status();
        if (s != null) {
            say(s);
        }
    }

    private static String outcome(int code) {
        switch (code) {
            case 1:
                return "✓ La 878 a émis.";
            case 2:
                return "⚠ La 878 a refusé : « TNC Mode » ou « BLE TX » est coupé.";
            case 3:
                return "⚠ La 878 a refusé : il faut un canal FM simplex.";
            case 4:
                return "⚠ La 878 n'a pas trouvé le canal libre. Monte le squelch.";
            case 5:
                return "⚠ La 878 ne confirme pas l'émission. Vérifie que le canal n'est pas en "
                        + "réception seule.";
            default:
                return "⚠ La 878 a refusé la trame (" + code + ").";
        }
    }

    /**
     * Cree ou met a jour un canal « ATAK » dans la zone affichee, puis le choisit. Le firmware
     * n'accepte ces changements qu'avec TNC Mode coupe, et interdit d'armer BLE TX a distance.
     */
    @Override
    public void setUp(String call, RadioSetup setup) throws IOException {
        byte[] s = status();
        if (s == null) {
            return;
        }
        int at = s[18] == 1 ? 10 : 2;
        if (setup.hz == 0 || (hz(s, at) == setup.hz && hz(s, at + 4) == setup.hz)) {
            if (say(s)) {
                log.line("Rien à changer. Touche « Test radio ».");
            }
            return;
        }
        if (s.length < 61 || (s[60] & 1) == 0) {
            log.line("⚠ Ce firmware ne permet pas de créer un canal à distance. Prends la dernière "
                    + "version sur le flasheur, ou règle la fréquence sur la radio.");
            return;
        }
        if (s[23] != 0) {
            log.line("Coupe « TNC Mode » sur la 878 le temps du réglage, puis touche à nouveau "
                    + "« Régler la radio ».");
            return;
        }
        int zone = s[58] & 0xFF;
        if (zone == 0xFF) {
            log.line("⚠ Mets la 878 sur un canal mémorisé, pas en VFO, puis recommence.");
            return;
        }
        log.line("Réglage de la 878…");
        int[] found = find(zone);
        if (found == null) {
            return;
        }
        byte[] r = found[0] < 0 ? create(zone, setup.hz) : retune(zone, found, setup.hz);
        if (r == null) {
            return;
        }
        if (found[0] < 0) {
            found = new int[] {
                    r[5] & 0xFF, (r[6] & 0xFF) | (r[7] & 0xFF) << 8
            };
        }
        byte[] m = ask('M', new byte[] {
                (byte) zone, (byte) found[0], (byte) found[1], (byte) (found[1] >> 8)
        }, WRITE_MS);
        if (refused(m)) {
            return;
        }
        log.line(String.format(Locale.FRANCE, "✓ Canal « %s » réglé sur %.4f MHz et choisi.", NAME,
                setup.hz / 1e6));
        log.line("Reste à faire sur la 878 : active « TNC Mode », puis « BLE TX » juste en "
                + "dessous. Ensuite, « Test radio ».");
    }

    /** Position et numero du canal « ATAK » ; {-1, 0} s'il n'existe pas ; null si echec. */
    private int[] find(int zone) throws IOException {
        int start = 0;
        while (start != 0xFF) {
            byte[] r = ask('C', new byte[] {
                    (byte) zone, (byte) start
            });
            if (refused(r)) {
                return null;
            }
            if (r.length < 7) {
                break;
            }
            for (int i = 0; i < (r[6] & 0xFF) && 7 + 28 * (i + 1) <= r.length; i++) {
                int p = 7 + 28 * i;
                String name = new String(r, p + 8, 16, StandardCharsets.US_ASCII).trim();
                if (NAME.equals(name.replace("\0", ""))) {
                    return new int[] {
                            r[p] & 0xFF, (r[p + 1] & 0xFF) | (r[p + 2] & 0xFF) << 8
                    };
                }
            }
            int next = r[5] & 0xFF;
            if (next <= start) {
                break;
            }
            start = next;
        }
        return new int[] {
                -1, 0
        };
    }

    /** FM simplex, 25 kHz, puissance moyenne, sans tonalite. */
    private byte[] create(int zone, long hz) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) zone).put((byte) ++tag).put((byte) 0);
        b.put(Arrays.copyOf(NAME.getBytes(StandardCharsets.US_ASCII), 16));
        b.putInt((int) (hz / 10)).putInt((int) (hz / 10)).put((byte) (8 | 1)).putShort((short) 0);
        byte[] r = ask('U', b.array(), WRITE_MS);
        if (refused(r)) {
            return null;
        }
        if (r.length < 8 || (r[5] & 0xFF) >= 250) {
            log.line("⚠ La 878 n'a pas confirmé le nouveau canal.");
            return null;
        }
        return r;
    }

    private byte[] retune(int zone, int[] channel, long hz) throws IOException {
        byte[] id = {
                (byte) zone, (byte) channel[0], (byte) channel[1], (byte) (channel[1] >> 8)
        };
        byte[] now = ask('I', id);
        if (refused(now)) {
            return null;
        }
        if (now.length < 41 || now[36] != 0) {
            log.line("⚠ Le canal « " + NAME + " » de la 878 n'est pas en FM. Renomme-le, puis "
                    + "recommence.");
            return null;
        }
        if (hz(now, 27) == hz && hz(now, 31) == hz) {
            return now;
        }
        ByteBuffer b = ByteBuffer.allocate(39).order(ByteOrder.LITTLE_ENDIAN);
        b.put(id).put(now, 7, 4).put((byte) 2).put(new byte[16]);
        b.putInt((int) (hz / 10)).putInt((int) (hz / 10)).put(now[35]);
        byte[] r = ask('P', b.array(), WRITE_MS);
        return refused(r) ? null : r;
    }

    private boolean refused(byte[] r) {
        if (r != null && r.length > 2 && r[2] == 0) {
            return false;
        }
        String why;
        switch (r == null || r.length < 3 ? -1 : r[2]) {
            case -1:
                why = "elle n'a pas répondu";
                break;
            case 1:
                why = "elle est occupée, reviens à l'écran d'accueil";
                break;
            case 3:
                why = "mets-la sur un canal mémorisé, pas en VFO";
                break;
            case 4:
                why = "coupe « TNC Mode » le temps du réglage";
                break;
            case 10:
                why = "la deuxième voie utilise ce canal, mets-la sur un autre";
                break;
            case 11:
                why = "cette fréquence est hors des bandes programmées dans la radio";
                break;
            case 14:
                why = "la zone est pleine";
                break;
            default:
                why = "code " + r[2];
        }
        log.line("⚠ La 878 n'a pas été réglée : " + why + ".");
        return true;
    }
}
