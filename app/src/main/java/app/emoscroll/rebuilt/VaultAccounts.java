package app.emoscroll.rebuilt;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;

final class VaultAccounts {
    private static final String EMAIL_LOOKUP = "emoscroll-email-lookup-v1";
    private static final Object REGISTRY_LOCK = new Object();
    private static final int MAX_ACCOUNTS = 100;
    private final Context context;
    private final AtomicFile registry;
    private final LocalAccount previous;

    VaultAccounts(Context context) {
        this.context = context.getApplicationContext();
        registry = new AtomicFile(new File(context.getFilesDir(), "vault-accounts.json"));
        previous = new LocalAccount(context);
    }

    static final class Open {
        final String id, username;
        final Journal journal;
        boolean bound;
        private byte[] key;

        Open(Context context, JSONObject account, byte[] key) throws Exception {
            id = account.getString("id");
            username = account.getString("username");
            bound = account.has("emailTag");
            this.key = key;
            journal = new Journal(context, id, key);
            try { journal.getWritableDatabase(); }
            catch (RuntimeException e) { close(); throw e; }
        }

        void close() {
            journal.close();
            if (key != null) Arrays.fill(key, (byte) 0);
            key = null;
        }
    }

    boolean hasLegacyJournal() {
        return context.getDatabasePath("journal.db").exists();
    }

    String legacyUsername() { return previous.username(); }

    Open register(String name, char[] password, boolean migrateGuestJournal) throws Exception {
        if (!LocalAccount.validUsername(name)) throw new IllegalArgumentException("用户名格式不正确");
        requireNewPassword(password);
        synchronized (REGISTRY_LOCK) {
            JSONArray list = load();
            if (byName(list, name) != null || normalize(legacyUsername()).equals(normalize(name)))
                throw new IllegalArgumentException("该用户名已存在，请直接登录");
            if (list.length() >= MAX_ACCOUNTS) throw new IOException("本机账号数量已达上限");
            boolean migrate = migrateGuestJournal && legacyUsername().isEmpty() && hasLegacyJournal();
            return create(list, name, password, migrate, false);
        }
    }

    Open signIn(String identity, char[] password) throws Exception {
        synchronized (REGISTRY_LOCK) {
            JSONArray list = load();
            JSONObject row = lookup(list, identity);
            if (row != null) {
                Open open = unlock(row, password);
                if (row.optBoolean("legacyOwner", false)) cleanupLegacy();
                return open;
            }
            if (!legacyUsername().isEmpty() && previous.matchesForMigration(identity, password)) {
                return create(list, legacyUsername(), password, hasLegacyJournal(), true);
            }
            throw new GeneralSecurityException("登录信息不正确");
        }
    }

    private Open unlock(JSONObject row, char[] password) throws Exception {
        byte[] key = passwordKey(row, password);
        try { return new Open(context, row, key); }
        catch (Exception e) { Arrays.fill(key, (byte) 0); throw e; }
    }

    private Open create(JSONArray list, String name, char[] password, boolean migrate, boolean oldAccount) throws Exception {
        JSONObject row = new JSONObject().put("id", UUID.randomUUID().toString()).put("username", name);
        byte[] key = VaultCrypto.random(32);
        Open open = null;
        try {
            setPassword(row, password, key);
            open = new Open(context, row, key);
            if (migrate) open.journal.migratePlain(context);
            if (migrate || oldAccount) row.put("legacyOwner", true);
            list.put(row);
            save(list);
        } catch (Exception e) {
            if (open != null) open.close();
            else Arrays.fill(key, (byte) 0);
            context.deleteDatabase(Journal.databaseName(row.getString("id")));
            throw e;
        }
        if (migrate || oldAccount) cleanupLegacy();
        return open;
    }

    private void cleanupLegacy() {
        if (hasLegacyJournal()) context.deleteDatabase("journal.db");
        previous.discardAfterMigration();
    }

    String bind(Open open, String email, char[] current) throws Exception {
        if (!LocalAccount.validEmail(email)) throw new IllegalArgumentException("邮箱格式不正确");
        synchronized (REGISTRY_LOCK) {
            JSONArray list = load();
            JSONObject row = find(list, open.id);
            verifyPassword(row, current);
            String tag = emailTag(email);
            for (int i = 0; i < list.length(); i++) {
                JSONObject other = list.getJSONObject(i);
                if (!open.id.equals(other.getString("id")) && sameTag(other, tag))
                    throw new IllegalArgumentException("此邮箱已绑定本机其他账号");
            }
            String code = android.util.Base64.encodeToString(VaultCrypto.random(24),
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP);
            char[] secret = recoverySecret(email, code.toCharArray());
            try {
                int kdf = VaultCrypto.preferredKdf();
                byte[] salt = VaultCrypto.random(16);
                byte[] cipher = VaultCrypto.wrap(secret, salt, kdf, recoveryPurpose(row), open.key);
                row.put("emailTag", tag).put("recoverySalt", VaultCrypto.encode(salt))
                   .put("recoveryKdf", kdf).put("recoveryWrap", VaultCrypto.encode(cipher));
                save(list);
                open.bound = true;
                return code;
            } finally { Arrays.fill(secret, (char) 0); }
        }
    }

    void changePassword(Open open, String email, char[] current, char[] next) throws Exception {
        requireNewPassword(next);
        synchronized (REGISTRY_LOCK) {
            JSONArray list = load();
            JSONObject row = find(list, open.id);
            requireBoundEmail(row, email);
            verifyPassword(row, current);
            setPassword(row, next, open.key);
            save(list);
        }
    }

    void resetPassword(String email, char[] code, char[] next) throws Exception {
        requireNewPassword(next);
        synchronized (REGISTRY_LOCK) {
            JSONArray list = load();
            if (!LocalAccount.validEmail(email)) throw new GeneralSecurityException("绑定邮箱或恢复密钥不正确");
            JSONObject row = lookup(list, email);
            if (row == null || !row.has("recoveryWrap"))
                throw new GeneralSecurityException("绑定邮箱或恢复密钥不正确");
            char[] secret = recoverySecret(email, code);
            byte[] key = null;
            try {
                try {
                    key = VaultCrypto.unwrap(secret, VaultCrypto.decode(row.getString("recoverySalt")),
                            row.getInt("recoveryKdf"), recoveryPurpose(row),
                            VaultCrypto.decode(row.getString("recoveryWrap")));
                } catch (GeneralSecurityException e) {
                    throw new GeneralSecurityException("绑定邮箱或恢复密钥不正确");
                }
                setPassword(row, next, key);
                save(list);
            } finally {
                Arrays.fill(secret, (char) 0);
                if (key != null) Arrays.fill(key, (byte) 0);
            }
        }
    }

    private void requireBoundEmail(JSONObject row, String email) throws Exception {
        if (!row.has("emailTag")) throw new IllegalStateException("修改密码前请先绑定邮箱");
        if (!LocalAccount.validEmail(email) || !sameTag(row, emailTag(email)))
            throw new GeneralSecurityException("输入的邮箱与绑定邮箱不一致");
    }

    private static void requireNewPassword(char[] password) {
        if (password.length < LocalAccount.MIN_PASSWORD || password.length > LocalAccount.MAX_PASSWORD)
            throw new IllegalArgumentException("密码长度不符合要求");
    }

    private static void setPassword(JSONObject row, char[] password, byte[] key) throws Exception {
        byte[] salt = VaultCrypto.random(16);
        int kdf = VaultCrypto.preferredKdf();
        row.put("passwordSalt", VaultCrypto.encode(salt)).put("passwordKdf", kdf)
                .put("passwordWrap", VaultCrypto.encode(VaultCrypto.wrap(password, salt, kdf, passwordPurpose(row), key)));
    }

    private static byte[] passwordKey(JSONObject row, char[] password) throws Exception {
        try {
            return VaultCrypto.unwrap(password, VaultCrypto.decode(row.getString("passwordSalt")),
                    row.getInt("passwordKdf"), passwordPurpose(row),
                    VaultCrypto.decode(row.getString("passwordWrap")));
        } catch (GeneralSecurityException e) { throw new GeneralSecurityException("密码不正确"); }
    }

    private static void verifyPassword(JSONObject row, char[] current) throws Exception {
        Arrays.fill(passwordKey(row, current), (byte) 0);
    }

    private static String passwordPurpose(JSONObject row) throws Exception { return "account-password-v1:" + row.getString("id"); }
    private static String recoveryPurpose(JSONObject row) throws Exception { return "account-recovery-v1:" + row.getString("id"); }

    private static char[] recoverySecret(String email, char[] code) {
        char[] prefix = (normalize(email) + ":").toCharArray();
        char[] result = Arrays.copyOf(prefix, prefix.length + code.length);
        System.arraycopy(code, 0, result, prefix.length, code.length);
        return result;
    }

    private static boolean sameTag(JSONObject row, String tag) {
        return MessageDigest.isEqual(row.optString("emailTag", "").getBytes(StandardCharsets.US_ASCII),
                tag.getBytes(StandardCharsets.US_ASCII));
    }

    private static String emailTag(String email) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(EMAIL_LOOKUP, null);
        if (key == null) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(EMAIL_LOOKUP, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256).setKeySize(256).build());
            key = generator.generateKey();
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        return VaultCrypto.encode(mac.doFinal(normalize(email).getBytes(StandardCharsets.UTF_8)));
    }

    private static String normalize(String text) { return text.trim().toLowerCase(Locale.ROOT); }

    private static JSONObject byName(JSONArray list, String identity) throws Exception {
        String username = normalize(identity);
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.getJSONObject(i);
            if (normalize(row.getString("username")).equals(username)) return row;
        }
        return null;
    }

    private static JSONObject lookup(JSONArray list, String identity) throws Exception {
        if (!LocalAccount.validEmail(identity)) return byName(list, identity);
        String tag = emailTag(identity);
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.getJSONObject(i);
            if (sameTag(row, tag)) return row;
        }
        return null;
    }

    private static JSONObject find(JSONArray list, String id) throws Exception {
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.getJSONObject(i);
            if (id.equals(row.getString("id"))) return row;
        }
        throw new IOException("账号不可用");
    }

    private JSONArray load() throws Exception {
        try { return new JSONArray(new String(registry.readFully(), StandardCharsets.UTF_8)); }
        catch (FileNotFoundException e) {
            if (registry.getBaseFile().exists()) throw e;
            return new JSONArray();
        }
    }

    private void save(JSONArray list) throws IOException {
        FileOutputStream out = registry.startWrite();
        try {
            out.write(list.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
            registry.finishWrite(out);
        } catch (IOException | RuntimeException e) {
            registry.failWrite(out);
            throw e;
        }
    }
}
