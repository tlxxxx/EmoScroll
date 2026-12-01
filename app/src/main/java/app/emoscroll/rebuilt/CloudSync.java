package app.emoscroll.rebuilt;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

final class CloudSync {
    private final Context context;
    private final Journal journal;
    private final String username;
    private final JSONObject settings;
    private static final String CONFIG = "cloud-sync";

    CloudSync(Context context, VaultAccounts.Open account) throws Exception {
        this.context = context.getApplicationContext();
        this.journal = account.journal;
        this.username = account.username;
        byte[] clear = journal.readAppearance(context, CONFIG);
        try {
            settings = clear == null ? new JSONObject() : new JSONObject(new String(clear, StandardCharsets.UTF_8));
        } finally {
            if (clear != null) Arrays.fill(clear, (byte) 0);
        }
    }

    synchronized JSONObject connection(String provider) {
        JSONObject config = settings.optJSONObject(provider);
        return config == null ? new JSONObject() : config;
    }

    synchronized Uri backupFolder() {
        String folder = settings.optString("backup");
        return folder.isEmpty() ? null : Uri.parse(folder);
    }

    synchronized void setBackupFolder(Uri folder) throws Exception {
        save("backup", folder.toString());
    }

    synchronized void configure(String provider, JSONObject config) throws Exception {
        save(provider, config);
    }

    private void save(String key, Object value) throws Exception {
        JSONObject next = new JSONObject(settings.toString()).put(key, value);
        byte[] clear = next.toString().getBytes(StandardCharsets.UTF_8);
        try { journal.writeAppearance(context, CONFIG, clear); }
        finally { Arrays.fill(clear, (byte) 0); }
        settings.put(key, value);
    }

    String configureDav(String address, String user, String password) throws Exception {
        JSONObject old = connection("dav");
        if (password.isEmpty() && address.equals(old.optString("address")) && user.equals(old.optString("user")))
            password = old.optString("password");
        Transfers.Dav client = new Transfers.Dav(address, user, password, SyncFolder.spaceFor(username));
        boolean found = client.get().data != null;
        configure("dav", new JSONObject().put("address", address).put("user", user).put("password", password));
        return found ? "连接成功，云端已有备份" : "连接成功，云端尚无备份";
    }

    String transfer(String provider, boolean upload, char[] password) throws Exception {
        JSONObject config = connection(provider);
        ContentResolver resolver = context.getContentResolver();
        String space = SyncFolder.spaceFor(username);
        String backup = null;
        try {
            if (!upload) {
                Uri folder = backupFolder();
                if (folder == null) throw new IOException("请先设置下载前的本机备份目录");
                if ("other".equals(provider) && sameFolder(folder, Uri.parse(config.getString("folder"))))
                    throw new IOException("本机备份目录与同步目录相同，请重新设置");
                String name = "心事卷轴-下载前-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",
                        java.util.Locale.ROOT).format(new java.util.Date()) + "-" + UUID.randomUUID() + ".emov";
                SyncFolder.write(resolver, folder, name, snapshot(password));
                backup = describe(folder) + "/" + name;
            }
            byte[] packed = upload ? snapshot(password) : null;
            byte[] remote;
            if ("dav".equals(provider)) {
                Transfers.Dav client = new Transfers.Dav(config.getString("address"), config.optString("user"),
                        config.optString("password"), space);
                Transfers.Dav.Remote previous = client.get();
                if (upload) {
                    if (previous.data != null) Journal.parse(SyncFolder.open(password, previous.data));
                    client.put(packed, previous);
                    return "本机加密快照已上传";
                }
                remote = previous.data;
            } else if ("other".equals(provider)) {
                Uri folder = Uri.parse(config.getString("folder"));
                if (upload) {
                    SyncFolder.upload(resolver, folder, space, packed);
                    return "加密快照已保存到同步目录";
                }
                List<Journal.Note> notes = SyncFolder.download(resolver, folder, space, password);
                return downloaded(journal.merge(notes), backup);
            } else {
                CloudDrive cloud = new CloudDrive(provider, config.getString("clientId"), config.optString("clientSecret"));
                String saved = config.getString("refreshToken");
                JSONObject token = cloud.refresh(saved);
                String refreshed = token.optString("refresh_token", saved);
                if (!refreshed.equals(saved)) configure(provider, new JSONObject(config.toString()).put("refreshToken", refreshed));
                remote = cloud.transfer(token.getString("access_token"), "emoscroll-" + space + ".emov", packed);
            }
            if (upload) return "本机加密快照已上传";
            if (remote == null) throw new IOException("云端尚无可下载的备份");
            return downloaded(journal.merge(Journal.parse(SyncFolder.open(password, remote))), backup);
        } catch (Exception failure) {
            if (upload) throw failure;
            throw new IOException(message(failure) + (backup == null ? "\n本机备份未完成，已停止下载。"
                    : "\n下载前备份已保存至 " + backup), failure);
        }
    }

    private byte[] snapshot(char[] password) throws Exception {
        byte[] plaintext = journal.snapshot().getBytes(StandardCharsets.UTF_8);
        try { return VaultCrypto.backup(password, plaintext); }
        finally { Arrays.fill(plaintext, (byte) 0); }
    }

    private static String downloaded(int count, String backup) {
        return "已合并 " + count + " 条记录。\n下载前备份已保存至 " + backup;
    }

    static String describe(Uri folder) {
        return DocumentsContract.getTreeDocumentId(folder);
    }

    static boolean sameFolder(Uri a, Uri b) {
        return a != null && b != null && a.getAuthority().equals(b.getAuthority()) && describe(a).equals(describe(b));
    }

    static String message(Exception failure) {
        return failure.getLocalizedMessage() == null ? "操作失败" : failure.getLocalizedMessage();
    }
}
