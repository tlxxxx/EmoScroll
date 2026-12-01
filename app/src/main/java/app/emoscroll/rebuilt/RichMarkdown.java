package app.emoscroll.rebuilt;

import android.net.Uri;
import android.os.Build;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

final class RichMarkdown extends WebView {
    private static final String HOST = "markdown.emoscroll.invalid";
    private static final Uri ORIGIN = Uri.parse("https://" + HOST);
    private static final String PAGE = ORIGIN + "/editor.html";
    private final Map<Integer, Runnable> pending = new HashMap<>();
    private final ArrayList<String> queuedSnippets = new ArrayList<>();
    private final MainActivity host;
    private final boolean editing;
    private final MainActivity.Choice onChange;
    private final Runnable fallback;
    private final Runnable bootTimeout = this::fail;
    private volatile byte[] font;
    private WebMessagePort port;
    private boolean ready, released;
    private boolean toolsVisible = true;
    private int nextRequest;
    private int pendingScroll;

    RichMarkdown(MainActivity host, boolean editing, String body, String empty, int max,
                 Typography typography, MainActivity.Choice onChange, Runnable fallback) {
        super(host);
        this.host = host;
        this.editing = editing;
        this.onChange = onChange;
        this.fallback = fallback;
        font = typography == null ? null : typography.previewFont();
        int style = typography == null ? 0 : typography.style();
        String family = font != null ? "AccountFont,sans-serif" : style == 1 ? "serif"
                : style == 2 ? "monospace" : "sans-serif";
        JSONObject initial = command("init");
        put(initial, "editing", editing);
        put(initial, "body", body);
        put(initial, "empty", empty);
        put(initial, "maximum", max);
        put(initial, "size", typography == null ? 17 : typography.size());
        put(initial, "family", family);

        setBackgroundColor(MainActivity.WHITE);
        setSaveEnabled(false);
        WebSettings settings = getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        // All HTTP(S) requests are intercepted below. The virtual HTTPS origin needs WebView's URL loader.
        settings.setDomStorageEnabled(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setSaveFormData(false);
        settings.setUseWideViewPort(true);
        settings.setTextZoom(Math.round(host.getResources().getConfiguration().fontScale * 100));

        setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return true; }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) { return true; }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return resource(request.getUrl());
            }

            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                post(() -> { if (!released) fallback.run(); });
                return true;
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (released || port != null || !PAGE.equals(url)) return;
                WebMessagePort[] pair = createWebMessageChannel();
                port = pair[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                    @Override public void onMessage(WebMessagePort channel, WebMessage message) {
                        receive(message.getData());
                    }
                });
                postWebMessage(new WebMessage("emoscroll", new WebMessagePort[]{pair[1]}), ORIGIN);
                send(initial);
                if (!toolsVisible) sendToolbar();
                for (String snippet : queuedSnippets) insert(snippet);
                queuedSnippets.clear();
            }
        });
        postDelayed(bootTimeout, 12000);
        loadUrl(PAGE);
    }

    private WebResourceResponse resource(Uri uri) {
        String path = uri.getPath();
        if ("https".equals(uri.getScheme()) && HOST.equals(uri.getHost()) && path != null
                && !path.contains("..") && !path.contains("\\") && uri.getPort() == -1) {
            try {
                if ("/account-font".equals(path)) {
                    byte[] bytes = font;
                    if (bytes != null) return localAsset("application/octet-stream", null,
                            new ByteArrayInputStream(bytes));
                } else if ("/editor.html".equals(path) || "/editor.js".equals(path) || "/editor.css".equals(path)
                        || path.startsWith("/vendor/dist/")) {
                    String mime = path.endsWith(".html") ? "text/html" : path.endsWith(".css") ? "text/css"
                            : path.endsWith(".js") ? "application/javascript" : "application/octet-stream";
                    return localAsset(mime, mime.equals("application/octet-stream") ? null : "UTF-8",
                            host.getAssets().open("markdown" + path));
                }
            } catch (IOException ignored) {}
        }
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    private static WebResourceResponse localAsset(String mime, String encoding, InputStream bytes) {
        return new WebResourceResponse(mime, encoding, 200, "OK",
                Collections.singletonMap("Cache-Control", "no-store"), bytes);
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo input) {
        InputConnection connection = super.onCreateInputConnection(input);
        input.imeOptions |= EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN;
        if (Build.VERSION.SDK_INT >= 26) input.imeOptions |= EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        return connection;
    }

    private void receive(String value) {
        if (released || value == null) return;
        JSONObject event;
        try { event = new JSONObject(value); } catch (JSONException error) { return; }
        switch (event.optString("type")) {
            case "change":
                if (editing && event.opt("value") instanceof String) onChange.choose(event.optString("value"));
                break;
            case "ready":
                ready = true;
                removeCallbacks(bootTimeout);
                clearHistory();
                if (pendingScroll > 0) scrollTo(0, pendingScroll);
                break;
            case "limit":
                if (editing) host.toast("已达到正文字符上限。");
                break;
            case "synced":
                complete(event.optInt("value", -1));
                break;
            case "failure":
                fail();
                break;
        }
    }

    private void fail() {
        if (!released && !ready) fallback.run();
    }

    void setToolbarVisible(boolean visible) {
        if (toolsVisible == visible) return;
        toolsVisible = visible;
        sendToolbar();
    }

    private void sendToolbar() {
        JSONObject command = command("toolbar");
        put(command, "visible", toolsVisible);
        send(command);
    }

    void insert(String snippet) {
        if (port == null) {
            queuedSnippets.add(snippet);
            return;
        }
        JSONObject command = command("insert");
        put(command, "snippet", snippet);
        send(command);
    }

    void afterLatest(Runnable action) {
        if (!editing || !ready || released) {
            action.run();
            return;
        }
        int id = nextRequest++;
        pending.put(id, action);
        JSONObject command = command("sync");
        put(command, "id", id);
        send(command);
        postDelayed(() -> complete(id), 600);
    }

    private void complete(int id) {
        Runnable action = pending.remove(id);
        if (!released && action != null) action.run();
    }

    void restoreScroll(int y) {
        pendingScroll = y;
        if (ready) scrollTo(0, y);
    }

    private void send(JSONObject command) {
        if (port != null && !released) port.postMessage(new WebMessage(command.toString()));
    }

    private static JSONObject command(String type) {
        JSONObject command = new JSONObject();
        put(command, "type", type);
        return command;
    }

    private static void put(JSONObject json, String field, Object value) {
        try { json.put(field, value); }
        catch (JSONException error) { throw new IllegalArgumentException(error); }
    }

    void release() {
        released = true;
        removeCallbacks(bootTimeout);
        pending.clear();
        queuedSnippets.clear();
        font = null;
        if (port != null) port.close();
        stopLoading();
        setWebViewClient(null);
        destroy();
    }
}

