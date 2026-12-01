package app.emoscroll.rebuilt;

import android.net.Uri;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

final class CloudDrive {
    private static final String MS = "https://login.microsoftonline.com/common/oauth2/v2.0";
    private static final String GOOGLE = "https://oauth2.googleapis.com";
    private static final String GRAPH = "https://graph.microsoft.com/v1.0/me/drive";
    private static final String DRIVE = "https://www.googleapis.com/drive/v3";
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String BINARY = "application/octet-stream";
    private static final int JSON_LIMIT = 1024 * 1024;

    private final boolean google;
    private final String clientId, clientSecret;

    CloudDrive(String provider, String clientId, String clientSecret) throws IOException {
        if (!"google".equals(provider) && !"onedrive".equals(provider)) throw new IOException("无效的同步方式");
        google = "google".equals(provider);
        this.clientId = clientId.trim();
        this.clientSecret = google ? clientSecret.trim() : "";
        if (!(google ? this.clientId.matches("[\\w.-]+\\.apps\\.googleusercontent\\.com")
                : this.clientId.matches("(?i)[0-9a-f-]{36}")) || (google && this.clientSecret.isEmpty()))
            throw new IOException("请输入有效的 OAuth 客户端配置");
    }

    static final class Authorization {
        final String code, deviceCode;
        final Uri website;
        final long expires;
        long interval;
        Authorization(JSONObject reply, boolean google) throws Exception {
            code = reply.getString("user_code");
            deviceCode = reply.getString("device_code");
            expires = SystemClock.elapsedRealtime() + reply.getLong("expires_in") * 1000;
            interval = Math.max(5, reply.optLong("interval", 5)) * 1000;
            website = Uri.parse(reply.optString("verification_uri", reply.optString("verification_url")));
            String host = website.getHost();
            boolean allowed = google ? "www.google.com".equals(host) || "google.com".equals(host)
                    : "www.microsoft.com".equals(host) || "microsoft.com".equals(host) ||
                            "login.microsoftonline.com".equals(host);
            if (!"https".equals(website.getScheme()) || website.getUserInfo() != null || !allowed)
                throw new IOException("登录地址无效");
        }
    }

    Authorization start() throws Exception {
        String url = google ? GOOGLE + "/device/code" : MS + "/devicecode";
        String scope = google ? "https://www.googleapis.com/auth/drive.appdata"
                : "https://graph.microsoft.com/Files.ReadWrite.AppFolder offline_access";
        JSONObject value = form(url, "client_id=" + Uri.encode(clientId) + "&scope=" + Uri.encode(scope));
        if (!value.has("device_code")) throw new IOException(oauthError("无法开始云端授权", value));
        return new Authorization(value, google);
    }

    JSONObject poll(Authorization flow) throws Exception {
        if (SystemClock.elapsedRealtime() >= flow.expires) throw new IOException("登录验证码已过期");
        JSONObject value = token("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code&device_code="
                + Uri.encode(flow.deviceCode));
        String error = value.optString("error");
        if ("slow_down".equals(error)) flow.interval += 5000;
        if ("authorization_pending".equals(error) || "slow_down".equals(error)) return null;
        if (value.optString("refresh_token").isEmpty() || value.optString("access_token").isEmpty())
            throw new IOException(oauthError("云端授权失败", value));
        return value;
    }

    JSONObject refresh(String refreshToken) throws Exception {
        JSONObject value = token("grant_type=refresh_token&refresh_token=" + Uri.encode(refreshToken));
        if ("invalid_grant".equals(value.optString("error"))) throw new IOException("云端授权已过期，请重新登录");
        if (value.optString("access_token").isEmpty()) throw new IOException(oauthError("无法刷新云端授权", value));
        return value;
    }

    private JSONObject token(String values) throws Exception {
        return form((google ? GOOGLE : MS) + "/token", values + "&client_id=" + Uri.encode(clientId) +
                (google ? "&client_secret=" + Uri.encode(clientSecret) : ""));
    }

    private static String oauthError(String title, JSONObject reply) {
        String error = reply.optString("error");
        return error.isEmpty() ? title : title + "（" + error + "）";
    }

    byte[] transfer(String token, String filename, byte[] upload) throws Exception {
        return google ? googleDrive(token, filename, upload) : oneDrive(token, filename, upload);
    }

    private byte[] oneDrive(String token, String filename, byte[] upload) throws Exception {
        HttpsURLConnection root = open(GRAPH + "/special/approot", "GET", token);
        String id;
        try {
            check(root, "OneDrive 应用目录读取");
            id = readJson(root.getInputStream()).getString("id");
        } finally { root.disconnect(); }
        String url = GRAPH + "/items/" + Uri.encode(id) + ":/" + filename + ":/content";
        HttpsURLConnection connection = open(url, upload == null ? "GET" : "PUT", token);
        String target;
        try {
            if (upload != null) {
                write(connection, BINARY, upload);
                check(connection, "OneDrive 上传");
                return null;
            }
            int status = connection.getResponseCode();
            if (status == 404) return null;
            if (status != 302) return download(connection, "OneDrive 下载");
            target = connection.getHeaderField("Location");
            if (target == null) throw new IOException("OneDrive 下载地址无效");
        } finally { connection.disconnect(); }
        HttpsURLConnection file = open(target, "GET", null);
        try { return download(file, "OneDrive 下载"); }
        finally { file.disconnect(); }
    }

    private byte[] googleDrive(String token, String filename, byte[] upload) throws Exception {
        if (upload != null) {
            JSONObject metadata = new JSONObject().put("name", filename)
                    .put("parents", new org.json.JSONArray().put("appDataFolder"));
            HttpsURLConnection init = open("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id",
                    "POST", token);
            String location;
            try {
                init.setRequestProperty("X-Upload-Content-Type", BINARY);
                init.setRequestProperty("X-Upload-Content-Length", Integer.toString(upload.length));
                write(init, "application/json; charset=UTF-8", metadata.toString().getBytes(StandardCharsets.UTF_8));
                check(init, "Google 云盘上传初始化");
                location = init.getHeaderField("Location");
                if (location == null) throw new IOException("Google 云盘未返回上传地址");
            } finally { init.disconnect(); }
            URL address = new URL(location);
            if (!"www.googleapis.com".equals(address.getHost()) || (address.getPort() != -1 && address.getPort() != 443))
                throw new IOException("Google 云盘上传地址无效");
            HttpsURLConnection connection = open(location, "PUT", token);
            try {
                write(connection, BINARY, upload);
                check(connection, "Google 云盘上传");
                return null;
            } finally { connection.disconnect(); }
        }
        String query = DRIVE + "/files?spaces=appDataFolder&pageSize=1&orderBy=createdTime%20desc"
                + "&fields=nextPageToken%2Cfiles%28id%29&q=" + Uri.encode("name = '" + filename + "' and trashed = false");
        String page = "", id = "";
        do {
            HttpsURLConnection list = open(query + (page.isEmpty() ? "" : "&pageToken=" + Uri.encode(page)), "GET", token);
            try {
                check(list, "Google 云盘备份查询");
                JSONObject value = readJson(list.getInputStream());
                org.json.JSONArray files = value.getJSONArray("files");
                if (files.length() > 0) id = files.getJSONObject(0).getString("id");
                page = value.optString("nextPageToken");
            } finally { list.disconnect(); }
        } while (id.isEmpty() && !page.isEmpty());
        if (id.isEmpty()) return null;
        HttpsURLConnection file = open(DRIVE + "/files/" + Uri.encode(id) + "?alt=media", "GET", token);
        try { return download(file, "Google 云盘下载"); }
        finally { file.disconnect(); }
    }

    private static JSONObject form(String url, String fields) throws Exception {
        HttpsURLConnection connection = open(url, "POST", null);
        try {
            write(connection, FORM, fields.getBytes(StandardCharsets.UTF_8));
            int status = connection.getResponseCode();
            if (status >= 400 && status < 500 && connection.getErrorStream() != null)
                return readJson(connection.getErrorStream());
            check(connection, "云端授权");
            return readJson(connection.getInputStream());
        } finally { connection.disconnect(); }
    }

    private static HttpsURLConnection open(String address, String method, String token) throws IOException {
        URL url = new URL(address);
        if (!"https".equals(url.getProtocol()) || url.getHost().isEmpty() || url.getUserInfo() != null)
            throw new IOException("云端地址无效");
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(45000);
        connection.setRequestMethod(method);
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    private static void write(HttpsURLConnection connection, String type, byte[] bytes) throws IOException {
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", type);
        connection.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = connection.getOutputStream()) {
            out.write(bytes);
        }
    }

    private static void check(HttpsURLConnection connection, String operation) throws IOException {
        int status = connection.getResponseCode();
        if (status == 401) throw new IOException("登录凭据无效或已过期，请重新连接");
        if (status < 200 || status >= 300) throw new IOException(operation + "返回 HTTP " + status);
    }

    private static JSONObject readJson(InputStream stream) throws Exception {
        try (InputStream input = stream) {
            return new JSONObject(new String(Transfers.read(input, JSON_LIMIT), StandardCharsets.UTF_8));
        }
    }

    private static byte[] download(HttpsURLConnection connection, String operation) throws IOException {
        check(connection, operation);
        try (InputStream input = connection.getInputStream()) {
            return Transfers.read(input, Journal.MAX_BACKUP + 64);
        }
    }
}
