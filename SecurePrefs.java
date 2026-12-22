package local.orbit;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.security.KeyStore;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Hardware-backed Android Keystore (AES-256-GCM) secret storage for API keys and internal tokens.
 * Transparently migrates legacy plaintext SharedPreferences keys to encrypted storage on first read.
 */
public final class SecurePrefs {
    private static final String KEY_ALIAS = "orbit_master_aes256_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String PREFIX = "enc_v1:";
    private static final int GCM_TAG_BITS = 128;
    private static final int IV_BYTES = 12;

    private SecurePrefs() {}

    private static synchronized SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
        return kg.generateKey();
    }

    public static String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance(TRANSFORMATION);
            c.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plaintext.getBytes(UTF_8));
            byte[] combined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ct, 0, combined, iv.length, ct.length);
            return PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    public static String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (!stored.startsWith(PREFIX)) return stored; // legacy plaintext
        try {
            byte[] combined = Base64.decode(stored.substring(PREFIX.length()), Base64.NO_WRAP);
            if (combined.length <= IV_BYTES) return "";
            byte[] iv = new byte[IV_BYTES];
            byte[] ct = new byte[combined.length - IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            System.arraycopy(combined, IV_BYTES, ct, 0, ct.length);
            Cipher c = Cipher.getInstance(TRANSFORMATION);
            c.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(c.doFinal(ct), UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    /** Reads a secret and transparently migrates legacy plaintext values into AES-256-GCM. */
    public static String getSecret(SharedPreferences prefs, String key) {
        String raw = prefs.getString(key, "");
        if (raw == null || raw.isEmpty()) return "";
        if (!raw.startsWith(PREFIX)) {
            // Migrate plaintext to encrypted immediately
            String enc = encrypt(raw);
            if (!enc.isEmpty()) prefs.edit().putString(key, enc).apply();
            return raw;
        }
        return decrypt(raw);
    }

    public static void putSecret(SharedPreferences prefs, String key, String value) {
        if (value == null || value.trim().isEmpty()) {
            prefs.edit().remove(key).apply();
            return;
        }
        String enc = encrypt(value.trim());
        prefs.edit().putString(key, enc).apply();
    }

    /** Per-install random 256-bit internal token used to authenticate OrbitAlarmReceiver intents. */
    public static String getInternalToken(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("orbit", 0);
        String tok = getSecret(p, "internal_ipc_token");
        if (tok.isEmpty()) {
            byte[] rnd = new byte[32];
            new SecureRandom().nextBytes(rnd);
            tok = Base64.encodeToString(rnd, Base64.URL_SAFE | Base64.NO_WRAP);
            putSecret(p, "internal_ipc_token", tok);
        }
        return tok;
    }
}
