package app.emoscroll.rebuilt;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

final class Transfers {
    private Transfers() {}

    static byte[] read(InputStream in, int limit) throws IOException {
        if (in == null) throw new IOException("无法读取文件");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int size;
        while ((size = in.read(buffer)) != -1) {
            if (size > limit - out.size()) throw new IOException("文件过大");
            out.write(buffer, 0, size);
        }
        return out.toByteArray();
    }

    static byte[] photo(ContentResolver resolver, Uri source) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(source)) { BitmapFactory.decodeStream(in, null, options); }
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("无法打开图片");
        int side = Math.max(options.outWidth, options.outHeight);
        options.inSampleSize = 1;
        while (side / options.inSampleSize > 1400) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap bmp;
        try (InputStream in = resolver.openInputStream(source)) { bmp = BitmapFactory.decodeStream(in, null, options); }
        if (bmp == null) throw new IOException("无法打开图片");
        try { return jpeg(bmp); }
        finally { bmp.recycle(); }
    }

    static byte[] jpeg(Bitmap bmp) throws IOException {
        for (int quality = 90; quality >= 40; quality -= 10) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (bmp.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= Journal.MAX_PHOTO)
                return out.toByteArray();
        }
        throw new IOException("图片过大");
    }

    static final class Dav {
        static final class Conflict extends IOException {
            Conflict() { super("远程备份持续更新，请稍后重试"); }
        }
        final URL endpoint;
        final String authorization;

        Dav(String address, String username, String password, String space) throws IOException {
            URL url = new URL(address.trim());
            if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getHost().isEmpty()
                    || url.getUserInfo() != null || url.getQuery() != null || url.getRef() != null)
                throw new IOException("请输入不含凭据、查询参数或片段的 HTTPS 目录地址");
            endpoint = new URL(url.toExternalForm().replaceAll("/+$", "") + "/emoscroll-" + space + ".emov");
            authorization = username.isEmpty() ? null : "Basic " + Base64.encodeToString(
                    (username + ":" + password).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }

        private HttpsURLConnection open(String method) throws IOException {
            HttpsURLConnection connection = (HttpsURLConnection) endpoint.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(20000);
            connection.setRequestMethod(method);
            if (authorization != null) connection.setRequestProperty("Authorization", authorization);
            return connection;
        }

        static final class Remote {
            final byte[] data;
            final String etag;
            Remote(byte[] data, String etag) { this.data = data; this.etag = etag; }
        }

        Remote get() throws IOException {
            HttpsURLConnection connection = open("GET");
            try {
                int status = connection.getResponseCode();
                if (status == 404) return new Remote(null, null);
                if (status != 200) throw new IOException("WebDAV 下载返回 HTTP " + status);
                try (InputStream in = connection.getInputStream()) {
                    return new Remote(read(in, Journal.MAX_BACKUP + 64),
                            connection.getHeaderField("ETag"));
                }
            } finally { connection.disconnect(); }
        }

        void put(byte[] bytes, Remote old) throws IOException {
            if (bytes.length > Journal.MAX_BACKUP + 64) throw new IOException("备份文件超过 32 MB");
            if (old.data != null && (old.etag == null || !old.etag.matches("\"[^\"\\r\\n]*\"")))
                throw new IOException("服务器未提供强 ETag，无法安全地覆盖已有备份");
            HttpsURLConnection connection = open("PUT");
            try {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/octet-stream");
                connection.setRequestProperty(old.data == null ? "If-None-Match" : "If-Match",
                        old.data == null ? "*" : old.etag);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
                int status = connection.getResponseCode();
                if (status == 412) throw new Conflict();
                if (status < 200 || status >= 300) throw new IOException("WebDAV 上传返回 HTTP " + status);
            } finally { connection.disconnect(); }
        }
    }
}
