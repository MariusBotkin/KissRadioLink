package com.kisslink.plugin.atak;

import android.annotation.TargetApi;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Garde la phrase secrete chiffree par le coffre materiel du telephone. Les preferences
 * d'ATAK peuvent etre exportees ou partagees : elle ne doit jamais y figurer en clair.
 */
@TargetApi(23)
final class KeyBox {
    private static final String STORE = "AndroidKeyStore";
    private static final String ALIAS = "kisslink_box";
    private static final String PREF = "kisslink_box";

    private final SharedPreferences sp;

    KeyBox(SharedPreferences sp) {
        this.sp = sp;
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance(STORE);
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
        if (k == null && create) {
            KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
            g.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build());
            k = g.generateKey();
        }
        return k;
    }

    void save(String secret) throws GeneralSecurityException, IOException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(true));
        byte[] body = c.doFinal(secret.getBytes(StandardCharsets.UTF_8));
        sp.edit().putString(PREF, Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(body, Base64.NO_WRAP)).apply();
    }

    /** "" si rien n'est enregistre ou si le coffre a ete vide. */
    String load() {
        String[] p = sp.getString(PREF, "").split(":");
        if (p.length != 2) {
            return "";
        }
        try {
            SecretKey k = key(false);
            if (k == null) {
                return "";
            }
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, k,
                    new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(p[1], Base64.NO_WRAP)),
                    StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            return "";
        }
    }
}
