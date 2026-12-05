package com.campusshowcase.chat;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** No plaintext fallback. Ciphertext is app-private; the AES key never leaves AndroidKeyStore. */
public final class CampusChatSecrets {
    private static final String ALIAS = "campus_chat_credentials_v1";
    private static final String PREFS = "campus_chat_encrypted_credentials_v1";
    private CampusChatSecrets() {}

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).setKeySize(256).build());
        return generator.generateKey();
    }
    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    private static void validate(String id) { if (id == null || id.trim().isEmpty() || id.length() > 200) throw new IllegalArgumentException("Invalid credential id"); }

    public static synchronized String read(Context context, String id) throws Exception {
        validate(id);
        String stored = prefs(context).getString(id, null);
        if (stored == null) return "";
        String[] pieces = stored.split(":", -1);
        if (pieces.length != 3 || !"v1".equals(pieces[0])) throw new SecurityException("Invalid encrypted credential");
        byte[] nonce = Base64.decode(pieces[1], Base64.NO_WRAP);
        byte[] ciphertext = Base64.decode(pieces[2], Base64.NO_WRAP);
        if (nonce.length != 12 || ciphertext.length < 16 || ciphertext.length > 131088) throw new SecurityException("Invalid encrypted credential size");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }
    public static synchronized void write(Context context, String id, String value) throws Exception {
        validate(id);
        if (value == null || value.length() > 32768) throw new IllegalArgumentException("Invalid credential size");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        String encoded = "v1:" + Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        if (!prefs(context).edit().putString(id, encoded).commit()) throw new IllegalStateException("Credential write failed");
    }
    public static synchronized void delete(Context context, String id) {
        validate(id);
        if (!prefs(context).edit().remove(id).commit()) throw new IllegalStateException("Credential deletion failed");
    }
}
