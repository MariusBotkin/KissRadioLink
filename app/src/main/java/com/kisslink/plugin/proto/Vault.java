package com.kisslink.plugin.proto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Protection des trames. Trois modes :
 * OPEN    en clair, compatible BTECH Relay et UV-CORE ;
 * SIGNED  en clair pour tout le monde, mais signe (HMAC-SHA256) : pour les bandes amateur ;
 * SEALED  chiffre et authentifie (AES-256-GCM) : hors bandes amateur seulement.
 *
 * Enveloppe : compteur (6 octets, ms), tirage de session (4), contenu, sceau (12).
 * La station emettrice (en-tete AX.25) fait partie du sceau : une trame ne peut etre ni
 * modifiee, ni attribuee a une autre station, ni rejouee plus tard.
 */
public final class Vault {
    public enum Mode {
        OPEN, SIGNED, SEALED
    }

    public static final int TYPE_SIGNED = 0x20;
    public static final int TYPE_SEALED = 0x21;
    /** Octets ajoutes par l'enveloppe, en-tete de paquet compris. */
    public static final int OVERHEAD = 3 + 10 + 12;

    public static final int MIN_SECRET = 16;
    private static final int ITERATIONS = 310_000;
    private static final int HEADER = 10;
    private static final int TAG = 12;
    /** Ecart d'horloge tolere, et duree pendant laquelle on se souvient des trames vues. */
    public static final long FRESH_MS = 15 * 60_000;
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // sans I O 0 1

    public static final class Opened {
        public final Packet packet;
        /** Vrai si la trame vient bien d'un detenteur de la cle. */
        public final boolean trusted;
        /** Raison du rejet, ou null. */
        public final String refused;

        private Opened(Packet packet, boolean trusted, String refused) {
            this.packet = packet;
            this.trusted = trusted;
            this.refused = refused;
        }
    }

    private final Mode mode;
    private final byte[] master;
    private final byte[] session = new byte[4];
    private long counter;
    private final Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) {
            return size() > 8192;
        }
    };

    /** master : resultat de derive(), ou null en mode OPEN. */
    public Vault(Mode mode, byte[] master) {
        if (mode != Mode.OPEN && (master == null || master.length != 32)) {
            throw new IllegalArgumentException("cle absente");
        }
        this.mode = mode;
        this.master = master == null ? null : master.clone();
        new SecureRandom().nextBytes(session);
    }

    public Mode mode() {
        return mode;
    }

    /** Lent expres (environ une seconde) : freine les essais de phrases au hasard. */
    public static byte[] derive(String network, String secret) throws GeneralSecurityException {
        byte[] salt = MessageDigest.getInstance("SHA-256").digest(
                ("KissRadioLink/2/" + network.trim().toUpperCase(Locale.ROOT))
                        .getBytes(StandardCharsets.UTF_8));
        PBEKeySpec spec = new PBEKeySpec(secret.trim().toCharArray(), salt, ITERATIONS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
                    .getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    /** 130 bits de hasard, lisibles a voix haute : ABCDE-FGHJK-... */
    public static String randomSecret() {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 26; i++) {
            if (i > 0 && i % 5 == 0) {
                sb.append('-');
            }
            sb.append(ALPHABET.charAt(r.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    /** Cinq chiffres a comparer entre telephones pour verifier que la cle est la meme. */
    public String checkCode() {
        if (master == null) {
            return "";
        }
        byte[] h = hmac(master, "check".getBytes(StandardCharsets.US_ASCII));
        int v = (ByteBuffer.wrap(h).getInt() & 0x7FFFFFFF) % 100_000;
        return String.format(Locale.US, "%05d", v);
    }

    /** Emballe un paquet emis par station ("F4ABC-1"). */
    public synchronized Packet wrap(String station, Packet p, long now) {
        if (mode == Mode.OPEN) {
            return p;
        }
        counter = Math.max(counter + 1, now);
        byte[] header = ByteBuffer.allocate(HEADER).putShort((short) (counter >>> 32))
                .putInt((int) counter).put(session).array();
        byte[] inner = p.encode();
        try {
            byte[] out;
            if (mode == Mode.SEALED) {
                byte[] sealed = gcm(Cipher.ENCRYPT_MODE, station, header, inner, 0,
                        inner.length);
                out = join(header, sealed);
            } else {
                byte[] body = join(header, inner);
                out = join(body, Arrays.copyOf(sign(station, body, body.length), TAG));
            }
            return new Packet(mode == Mode.SEALED ? TYPE_SEALED : TYPE_SIGNED, out);
        } catch (GeneralSecurityException e) {
            // Jamais de repli en clair : mieux vaut ne rien emettre
            throw new IllegalStateException("chiffrement impossible", e);
        }
    }

    public synchronized Opened open(String station, Packet p, long now) {
        boolean sealed = p.type == TYPE_SEALED;
        if (!sealed && p.type != TYPE_SIGNED) {
            return mode == Mode.SEALED ? no("trame en clair ignorée") : new Opened(p, false, null);
        }
        byte[] d = p.payload;
        if (d.length < HEADER + TAG + 3) {
            return no("trame abîmée");
        }
        if (sealed && mode != Mode.SEALED) {
            return no("trame chiffrée, clé absente");
        }
        if (!sealed && mode == Mode.SEALED) {
            return no("trame en clair ignorée");
        }
        if (!sealed && mode == Mode.OPEN) {
            // Signee mais lisible par tous : on la lit sans pouvoir la verifier
            Packet inner = Packet.decode(Arrays.copyOfRange(d, HEADER, d.length - TAG));
            return inner == null ? no("trame abîmée") : new Opened(inner, false, null);
        }
        byte[] inner;
        byte[] header = Arrays.copyOf(d, HEADER);
        try {
            if (sealed) {
                inner = gcm(Cipher.DECRYPT_MODE, station, header, d, HEADER, d.length - HEADER);
            } else {
                byte[] want = Arrays.copyOf(sign(station, d, d.length - TAG), TAG);
                if (!MessageDigest.isEqual(want,
                        Arrays.copyOfRange(d, d.length - TAG, d.length))) {
                    return no("clé différente ou trame falsifiée");
                }
                inner = Arrays.copyOfRange(d, HEADER, d.length - TAG);
            }
        } catch (GeneralSecurityException e) {
            return no("clé différente ou trame falsifiée");
        }
        long sentAt = ((long) (ByteBuffer.wrap(header).getShort() & 0xFFFF) << 32)
                | (ByteBuffer.wrap(header, 2, 4).getInt() & 0xFFFFFFFFL);
        if (Math.abs(now - sentAt) > FRESH_MS) {
            return no("trame trop ancienne, ou heure du téléphone déréglée");
        }
        String key = station + Arrays.toString(header);
        if (seen.put(key, Boolean.TRUE) != null) {
            return no("trame déjà reçue");
        }
        Packet result = Packet.decode(inner);
        return result == null ? no("trame abîmée") : new Opened(result, true, null);
    }

    private static Opened no(String why) {
        return new Opened(null, false, why);
    }

    /** Une cle par station : deux telephones ne peuvent pas reutiliser le meme couple cle/nonce. */
    private byte[] gcm(int op, String station, byte[] header, byte[] in, int off, int len)
            throws GeneralSecurityException {
        byte[] key = hmac(master, ("aes/" + station).getBytes(StandardCharsets.US_ASCII));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(op, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(TAG * 8, Arrays.copyOf(header, 12)));
        c.updateAAD(header);
        c.updateAAD(station.getBytes(StandardCharsets.US_ASCII));
        return c.doFinal(in, off, len);
    }

    private byte[] sign(String station, byte[] d, int len) {
        byte[] key = hmac(master, ("mac/" + station).getBytes(StandardCharsets.US_ASCII));
        return hmac(key, Arrays.copyOf(d, len));
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return m.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] join(byte[] a, byte[] b) {
        byte[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }
}
