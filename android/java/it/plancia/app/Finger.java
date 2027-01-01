package it.plancia.app;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.*;
import android.hardware.biometrics.*;
import android.os.*;
import android.provider.Settings;
import android.security.keystore.*;

import org.json.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import java.util.function.Supplier;

import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Unlocking with the fingerprint, from Android 11. What stays on the phone is the vault's key (never the password),
 * encrypted with a key that lives in the security chip and that Android uses only after a valid fingerprint. If a
 * fingerprint is added to the phone that key is no longer valid. Every 30 days the password is needed anyway.
 */
@TargetApi(30)
final class Finger {
    interface Done {
        /** Both null = the user cancelled. */
        void go(byte[] value, String error);
    }

    private static final long MONTH = 30L * 86_400_000;
    private final Activity app;
    private final File file;
    private final String alias;
    private final Supplier<String> who;

    /** Each vault has a file and a key of its own. `who` = its name, null if there is only one. */
    Finger(Activity a, File f, String k, Supplier<String> w) {
        app = a;
        file = f;
        alias = k;
        who = w;
    }

    static boolean here() {
        return Build.VERSION.SDK_INT >= 30;
    }

    private JSONObject saved() {
        try (InputStream i = new FileInputStream(file)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
            return new JSONObject(new String(o.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    private void save(JSONObject o) throws IOException {
        File t = new File(file.getPath() + ".tmp");
        try (FileOutputStream x = new FileOutputStream(t)) {
            x.write(o.toString().getBytes(StandardCharsets.UTF_8));
            x.getFD().sync();
        }
        if (!t.renameTo(file)) throw new IOException(T.r("Salvataggio non riuscito"));
    }

    /** Why the fingerprint can't be used. Empty = it can. */
    String missing() {
        switch (app.getSystemService(BiometricManager.class)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            case BiometricManager.BIOMETRIC_SUCCESS:
                return "";
            case BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED:
                return "nessuna";
            case BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE:
                return "manca";
            default:
                return "riprova";
        }
    }

    /** Opens the Android page where a fingerprint is registered. */
    void add() {
        try {
            app.startActivity(
                    new Intent(Settings.ACTION_BIOMETRIC_ENROLL)
                            .putExtra(
                                    Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                                    BiometricManager.Authenticators.BIOMETRIC_STRONG));
        } catch (ActivityNotFoundException e) {
            app.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
        }
    }

    /**
     * "no" = this phone can't; "spento" = off; "acceso" = on; "vecchio" = the master password changed; "scaduto" = the
     * password is needed again.
     */
    String state(String kdf) {
        if (!missing().isEmpty()) return "no";
        JSONObject o = saved();
        if (o == null) return "spento";
        if (!kdf.equals(o.optString("kdf"))) return "vecchio";
        long age = System.currentTimeMillis() - o.optLong("at");
        return age < 0 || age > MONTH ? "scaduto" : "acceso";
    }

    void off() {
        file.delete();
        try {
            KeyStore k = KeyStore.getInstance("AndroidKeyStore");
            k.load(null);
            k.deleteEntry(alias);
        } catch (Exception e) {
            /* without the file that key opens nothing */
        }
    }

    /** The master password has just been typed: the 30 days start again. */
    void typed(String kdf) throws IOException, JSONException {
        JSONObject o = saved();
        if (o != null && kdf.equals(o.optString("kdf")))
            save(o.put("at", System.currentTimeMillis()));
    }

    void on(byte[] key, String kdf, Done back) {
        byte[] raw = key.clone();
        Done d =
                (v, e) -> {
                    Arrays.fill(raw, (byte) 0);
                    back.go(v, e);
                };
        try {
            off();
            KeyGenerator g =
                    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, make(g));
            ask(
                    c,
                    T.r("Conferma con l'impronta"),
                    (who.get() == null ? "" : who.get() + ": ")
                            + T.r("Da adesso Plancia si sblocca così."),
                    T.r("Annulla"),
                    d,
                    () -> {
                        c.updateAAD(kdf.getBytes(StandardCharsets.UTF_8));
                        byte[] x = c.doFinal(raw);
                        save(
                                new JSONObject()
                                        .put("kdf", kdf)
                                        .put("iv", Base64.getEncoder().encodeToString(c.getIV()))
                                        .put("data", Base64.getEncoder().encodeToString(x))
                                        .put("at", System.currentTimeMillis()));
                        return new byte[0];
                    });
        } catch (Exception e) {
            off();
            d.go(null, T.r("Il telefono non riesce a usare l'impronta: {0}", why(e)));
        }
    }

    /**
     * Better a separate security chip (StrongBox); many phones don't have one and the processor's protected area
     * remains.
     */
    private SecretKey make(KeyGenerator g) throws java.security.GeneralSecurityException {
        KeyGenParameterSpec.Builder b =
                new KeyGenParameterSpec.Builder(
                                alias,
                                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setUserAuthenticationRequired(true)
                        .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                        .setInvalidatedByBiometricEnrollment(true);
        try {
            g.init(b.setIsStrongBoxBacked(true).build());
            return g.generateKey();
        } catch (java.security.ProviderException e) {
            g.init(b.setIsStrongBoxBacked(false).build());
            return g.generateKey();
        }
    }

    void open(String kdf, Done d) {
        try {
            JSONObject o = saved();
            if (o == null || !state(kdf).equals("acceso")) {
                d.go(null, null);
                return;
            }
            KeyStore k = KeyStore.getInstance("AndroidKeyStore");
            k.load(null);
            SecretKey key = (SecretKey) k.getKey(alias, null);
            if (key == null) throw new KeyPermanentlyInvalidatedException();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(
                    Cipher.DECRYPT_MODE,
                    key,
                    new GCMParameterSpec(128, Base64.getDecoder().decode(o.getString("iv"))));
            byte[] data = Base64.getDecoder().decode(o.getString("data"));
            ask(
                    c,
                    T.r("Sblocca Plancia"),
                    who.get(),
                    T.r("Usa la password"),
                    d,
                    () -> {
                        c.updateAAD(kdf.getBytes(StandardCharsets.UTF_8));
                        return c.doFinal(data);
                    });
        } catch (KeyPermanentlyInvalidatedException | java.security.UnrecoverableKeyException e) {
            off();
            d.go(
                    null,
                    T.r(
                            "Le impronte del telefono sono cambiate: scrivi la password, poi riaccendi lo sblocco con l'impronta"));
        } catch (Exception e) {
            d.go(null, T.r("Il telefono non riesce a usare l'impronta: {0}", why(e)));
        }
    }

    private static String why(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private void ask(Cipher c, String title, String text, String no, Done d, Callable then) {
        app.runOnUiThread(() -> {
            try {
                BiometricPrompt.Builder b =
                        new BiometricPrompt.Builder(app)
                                .setTitle(title)
                                .setAllowedAuthenticators(
                                        BiometricManager.Authenticators.BIOMETRIC_STRONG)
                                .setConfirmationRequired(false)
                                .setNegativeButton(
                                        no, app.getMainExecutor(), (x, w) -> d.go(null, null));
                if (text != null) b.setSubtitle(text);
                b.build()
                        .authenticate(
                                new BiometricPrompt.CryptoObject(c),
                                new CancellationSignal(),
                                app.getMainExecutor(),
                                new BiometricPrompt.AuthenticationCallback() {
                                    @Override
                                    public void onAuthenticationSucceeded(
                                            BiometricPrompt.AuthenticationResult r) {
                                        try {
                                            d.go(then.go(), null);
                                        } catch (Exception e) {
                                            d.go(
                                                    null,
                                                    T.r(
                                                            "Il telefono non riesce a usare l'impronta: {0}",
                                                            why(e)));
                                        }
                                    }

                                    @Override
                                    public void onAuthenticationError(int code, CharSequence m) {
                                        d.go(
                                                null,
                                                code
                                                                        == BiometricPrompt
                                                                                .BIOMETRIC_ERROR_USER_CANCELED
                                                                || code
                                                                        == BiometricPrompt
                                                                                .BIOMETRIC_ERROR_CANCELED
                                                        ? null
                                                        : m.toString());
                                    }
                                });
            } catch (RuntimeException e) {
                d.go(null, T.r("Il telefono non riesce a usare l'impronta: {0}", why(e)));
            }
        });
    }

    private interface Callable {
        byte[] go() throws Exception;
    }
}
