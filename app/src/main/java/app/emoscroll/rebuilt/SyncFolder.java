package app.emoscroll.rebuilt;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Base64;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SyncFolder {
    private SyncFolder() {}

    static String spaceFor(String username) throws Exception {
        byte[] key = ("emoscroll-webdav-v1:" + username.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8);
        return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(key),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    static List<Journal.Note> download(ContentResolver resolver, Uri folder, String space, char[] password) throws Exception {
        String folderId = DocumentsContract.getTreeDocumentId(folder);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, folderId);
        String prefix = "emoscroll-sync-" + space + "-";
        boolean found = false;
        Pattern pattern = Pattern.compile("^" + prefix + "([a-f0-9]{64})\\.emov$");
        Map<String, Journal.Note> remote = new TreeMap<>();
        String[] fields = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE};
        try (Cursor rows = resolver.query(children, fields, null, null, null)) {
            if (rows == null) throw new IOException("无法读取同步目录");
            while (rows.moveToNext()) {
                Matcher name = pattern.matcher(rows.getString(1));
                if (!name.matches() || Document.MIME_TYPE_DIR.equals(rows.getString(2))) continue;
                Uri file = DocumentsContract.buildDocumentUriUsingTree(folder, rows.getString(0));
                byte[] bytes;
                try (InputStream in = resolver.openInputStream(file)) {
                    bytes = Transfers.read(in, Journal.MAX_BACKUP + 64);
                }
                if (!VaultCrypto.isBackup(bytes) || !hash(bytes).equals(name.group(1)))
                    throw new IOException("同步文件尚未下载完成或已损坏：" + rows.getString(1));
                found = true;
                for (Journal.Note row : Journal.parse(open(password, bytes))) {
                    Journal.Note previous = remote.get(row.id);
                    if (previous == null || Journal.compare(row, previous) > 0) remote.put(row.id, row);
                }
            }
        }
        if (!found) throw new IOException("同步目录没有可下载的备份");
        return new java.util.ArrayList<>(remote.values());
    }

    static void upload(ContentResolver resolver, Uri folder, String space, byte[] bytes) throws Exception {
        write(resolver, folder, "emoscroll-sync-" + space + "-" + hash(bytes) + ".emov", bytes);
    }

    static void write(ContentResolver resolver, Uri folder, String filename, byte[] bytes) throws Exception {
        Uri root = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder));
        Uri file = DocumentsContract.createDocument(resolver, root, "application/octet-stream", filename);
        if (file == null) throw new IOException("同步目录无法创建文件");
        try {
            try (Cursor info = resolver.query(file, new String[]{Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (info == null || !info.moveToFirst() || !filename.equals(info.getString(0)))
                    throw new IOException("该目录无法保留同步文件的文件名");
            }
            try (OutputStream out = resolver.openOutputStream(file, "wt")) {
                if (out == null) throw new IOException("无法写入同步文件");
                out.write(bytes);
            }
        } catch (Exception problem) {
            try { DocumentsContract.deleteDocument(resolver, file); }
            catch (Exception cleanup) { problem.addSuppressed(cleanup); }
            throw problem;
        }
    }

    static String open(char[] password, byte[] bytes) throws Exception {
        if (!VaultCrypto.isBackup(bytes)) throw new IOException("同步文件不是加密备份");
        byte[] plain = VaultCrypto.openBackup(password, bytes);
        try { return new String(plain, StandardCharsets.UTF_8); }
        finally { Arrays.fill(plain, (byte) 0); }
    }

    private static String hash(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            hex.append(Character.forDigit((b & 0xff) >>> 4, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        return hex.toString();
    }
}
