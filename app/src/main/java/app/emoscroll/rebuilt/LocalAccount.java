package app.emoscroll.rebuilt;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Patterns;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

final class LocalAccount {
    static final int MAX_USERNAME = 32, MAX_EMAIL = 254, MIN_PASSWORD = 8, MAX_PASSWORD = 128;
    private final SharedPreferences prefs;

    LocalAccount(Context context) {
        prefs = context.getSharedPreferences("local-account", Context.MODE_PRIVATE);
    }

    String username() { return prefs.getString("username", ""); }

    static boolean validEmail(String email) {
        return email.length() <= MAX_EMAIL && Patterns.EMAIL_ADDRESS.matcher(email).matches();
    }

    static boolean validUsername(String name) {
        return name.length() >= 2 && name.length() <= MAX_USERNAME
                && name.matches("[\\p{L}\\p{N}_-]+");
    }

    boolean matchesForMigration(String identity, char[] password) throws GeneralSecurityException {
        String candidate = identity.toLowerCase(Locale.ROOT);
        if (username().isEmpty() || !(username().toLowerCase(Locale.ROOT).equals(candidate)
                || prefs.getString("email", "").toLowerCase(Locale.ROOT).equals(candidate))) return false;
        byte[] hash = VaultCrypto.decode(prefs.getString("hash", ""));
        byte[] salt = VaultCrypto.decode(prefs.getString("salt", ""));
        int algorithm = "PBKDF2WithHmacSHA1".equals(prefs.getString("algorithm", "")) ? 1 : 2;
        byte[] derived = VaultCrypto.derive(password, salt, algorithm);
        try { return MessageDigest.isEqual(hash, derived); }
        finally { Arrays.fill(derived, (byte) 0); }
    }

    void discardAfterMigration() { prefs.edit().clear().commit(); }
}
