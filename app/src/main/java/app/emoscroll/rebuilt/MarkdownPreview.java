package app.emoscroll.rebuilt;

import android.text.TextUtils;
import android.view.View;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;

final class MarkdownPreview extends WebView {
    private static final String ORIGIN = "https://document.invalid/";
    private static final String FONT_URL = ORIGIN + "account-font";
    private static final String STYLE =
            "html {background:#fffdf8;color:#1c332b;}" +
            "body {margin:0;line-height:1.72;overflow-wrap:break-word;word-wrap:break-word;}" +
            "main {max-width:42em;margin:auto;padding:1em 1.05em 2.5em;}" +
            "main>:first-child {margin-top:0;}" +
            "h1,h2,h3,h4,h5,h6 {line-height:1.28;margin:1.25em 0 .5em;}" +
            "h1 {font-size:1.85em;} h2 {font-size:1.48em;} h3 {font-size:1.24em;}" +
            "h4 {font-size:1.12em;} h5,h6 {font-size:1em;}" +
            "p,ul,ol,blockquote,pre,table {margin:.7em 0 1em;}" +
            "ul,ol {padding-left:1.55em;} li+li {margin-top:.23em;}" +
            "li>ul,li>ol {margin:.2em 0;}" +
            "blockquote {padding:.5em .85em;border-left:.23em solid #55927c;background:#edf2e9;color:#364f44;}" +
            "blockquote>:first-child {margin-top:0;} blockquote>:last-child {margin-bottom:0;}" +
            "hr {border:0;border-top:1px solid #c7d4c9;margin:1.5em 0;}" +
            "code {font-family:monospace;font-size:.9em;background:#edf0e6;border-radius:.22em;padding:.1em .3em;}" +
            "pre {padding:.72em .82em;background:#edf0e6;border-radius:.4em;overflow-x:auto;}" +
            "pre code {padding:0;background:none;}" +
            "table {display:block;max-width:100%;overflow-x:auto;border-collapse:collapse;font-size:.92em;}" +
            "th,td {border:1px solid #cbd7cb;padding:.44em .65em;min-width:3em;}" +
            "th {background:#e4eee3;} tbody tr:nth-child(even) {background:#f1f4ed;}" +
            ".link-label {color:#225f4d;text-decoration:underline;}" +
            ".image-label {color:#526759;background:#edf0e6;padding:.12em .3em;}" +
            ".empty {color:#56655d;}";

    private volatile byte[] font;
    private int initialScroll;
    private boolean loaded;

    MarkdownPreview(MainActivity host, String markdown, String empty, Typography typography) {
        super(host);
        font = typography == null ? null : typography.previewFont();
        setBackgroundColor(MainActivity.WHITE);
        setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        setSaveEnabled(false);
        WebSettings settings = getSettings();
        settings.setJavaScriptEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setDomStorageEnabled(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setSaveFormData(false);
        settings.setUseWideViewPort(true);
        settings.setTextZoom(Math.round(host.getResources().getConfiguration().fontScale * 100));

        setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return true; }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) { return true; }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                byte[] bytes = font;
                if (bytes != null && FONT_URL.equals(request.getUrl().toString()))
                    return new WebResourceResponse("application/octet-stream", null, new ByteArrayInputStream(bytes));
                return super.shouldInterceptRequest(view, request);
            }

            @Override public void onPageFinished(WebView view, String url) {
                loaded = true;
                clearHistory();
                if (initialScroll > 0) scrollTo(0, initialScroll);
            }
        });

        int size = typography == null ? 17 : typography.size();
        int style = typography == null ? 0 : typography.style();
        String family = font != null ? "AccountFont,sans-serif"
                : style == 1 ? "serif" : style == 2 ? "monospace" : "sans-serif";
        String fontRule = font == null ? "" : "@font-face{font-family:AccountFont;src:url('" + FONT_URL + "');}";
        String body = markdown.trim().isEmpty() ? "<p class=\"empty\">" + TextUtils.htmlEncode(empty) + "</p>"
                : MarkdownText.html(markdown);
        String html = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; font-src 'self'\">"
                + "<style>" + STYLE + fontRule + "body{font-family:" + family + ";font-size:" + size + "px;}"
                + "</style></head><body><main>" + body + "</main></body></html>";
        loadDataWithBaseURL(ORIGIN, html, "text/html", "UTF-8", ORIGIN);
    }

    void restoreScroll(int position) {
        initialScroll = position;
        if (loaded) scrollTo(0, position);
    }

    void release() {
        font = null;
        stopLoading();
        setWebViewClient(null);
        destroy();
    }
}

