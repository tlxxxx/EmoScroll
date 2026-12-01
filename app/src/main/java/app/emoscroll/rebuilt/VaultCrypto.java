package app.emoscroll.rebuilt;

import android.os.Build;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

final class VaultCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    static final int GCM_OVERHEAD = 28;
    private static final int NONCE_BYTES = 12;
    private static final byte[] BACKUP_MAGIC = {'E', 'M', 'O', 'V', 1};

    private VaultCrypto() {}

    static byte[] random(int length) {
        byte[] value = new byte[length];
        RANDOM.nextBytes(value);
        return value;
    }

    static byte[] encrypt(byte[] key, String purpose, byte[] plain) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] nonce = random(NONCE_BYTES);
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        byte[] result = cipher.doFinal(plain);
        byte[] packed = Arrays.copyOf(nonce, nonce.length + result.length);
        System.arraycopy(result, 0, packed, nonce.length, result.length);
        return packed;
    }

    static byte[] decrypt(byte[] key, String purpose, byte[] packed) throws GeneralSecurityException {
        if (packed.length < GCM_OVERHEAD) throw new GeneralSecurityException("密文不完整");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, packed, 0, NONCE_BYTES));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(packed, NONCE_BYTES, packed.length - NONCE_BYTES);
    }

    static int preferredKdf() { return Build.VERSION.SDK_INT >= 26 ? 2 : 1; }

    static byte[] derive(char[] password, byte[] salt, int version) throws GeneralSecurityException {
        String algorithm;
        int iterations;
        if (version == 2) {
            algorithm = "PBKDF2WithHmacSHA256";
            iterations = 600000;
        } else if (version == 1) {
            algorithm = "PBKDF2WithHmacSHA1";
            iterations = 1300000;
        } else throw new GeneralSecurityException("未知的密钥算法");
        if (salt.length != 16) throw new GeneralSecurityException("盐值无效");
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
        try { return SecretKeyFactory.getInstance(algorithm).generateSecret(spec).getEncoded(); }
        finally { spec.clearPassword(); }
    }

    static byte[] wrap(char[] password, byte[] salt, int kdf, String purpose, byte[] dataKey)
            throws GeneralSecurityException {
        byte[] key = derive(password, salt, kdf);
        try { return encrypt(key, purpose, dataKey); }
        finally { Arrays.fill(key, (byte) 0); }
    }

    static byte[] unwrap(char[] password, byte[] salt, int kdf, String purpose, byte[] wrapped)
            throws GeneralSecurityException {
        byte[] key = derive(password, salt, kdf);
        try { return decrypt(key, purpose, wrapped); }
        finally { Arrays.fill(key, (byte) 0); }
    }

    static boolean isBackup(byte[] bytes) {
        if (bytes.length < BACKUP_MAGIC.length) return false;
        for (int i = 0; i < BACKUP_MAGIC.length; i++) if (bytes[i] != BACKUP_MAGIC[i]) return false;
        return true;
    }

    static byte[] backup(char[] password, byte[] payload) throws GeneralSecurityException {
        byte[] salt = random(16);
        // Version 1 is available across the full supported Android API range.
        byte[] ciphertext = wrap(password, salt, 1, "emoscroll-encrypted-backup-v1", payload);
        byte[] result = Arrays.copyOf(BACKUP_MAGIC, BACKUP_MAGIC.length + salt.length + ciphertext.length);
        System.arraycopy(salt, 0, result, BACKUP_MAGIC.length, salt.length);
        System.arraycopy(ciphertext, 0, result, BACKUP_MAGIC.length + salt.length, ciphertext.length);
        return result;
    }

    static byte[] openBackup(char[] password, byte[] ciphertext) throws GeneralSecurityException {
        int offset = BACKUP_MAGIC.length;
        if (!isBackup(ciphertext) || ciphertext.length < offset + 16 + GCM_OVERHEAD)
            throw new GeneralSecurityException("加密备份无效");
        try {
            return unwrap(password, Arrays.copyOfRange(ciphertext, offset, offset + 16), 1,
                    "emoscroll-encrypted-backup-v1", Arrays.copyOfRange(ciphertext, offset + 16, ciphertext.length));
        } catch (GeneralSecurityException e) { throw new GeneralSecurityException("备份密码错误或文件已损坏"); }
    }

    static String encode(byte[] data) { return Base64.encodeToString(data, Base64.NO_WRAP); }
    static byte[] decode(String data) { return Base64.decode(data, Base64.NO_WRAP); }
}
