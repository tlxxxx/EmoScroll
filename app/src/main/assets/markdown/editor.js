/* The message port is transferred only to this app-owned document. */
(function () {
    "use strict";

    // Vditor remembers UI preferences even when its draft cache is disabled.
    // Keep that state in the lifetime of this document, with WebView storage disabled.
    var preferences = Object.create(null);
    Object.defineProperty(window, "localStorage", {value: {
        getItem: function (key) { return key in preferences ? preferences[key] : null; },
        setItem: function (key, value) { preferences[key] = String(value); },
        removeItem: function (key) { delete preferences[key]; }
    }});

    var outlet = document.getElementById("document");
    var cdn = location.origin + "/vendor";
    var markdown = {sanitize: true, footnotes: true, toc: true, mark: true, gfmAutoLink: true};
    var math = {engine: "KaTeX"};
    var theme = {current: "light", path: cdn + "/dist/css/content-theme"};
    var media = {media: {enable: false}};
    var code = {enable: true, style: "github"};
    var port;
    var editor;
    var ready = false;
    var last;
    var maximum;
    var queued = [];

    function send(type, value) {
        if (port) port.postMessage(JSON.stringify({type: type, value: value}));
    }

    function sync() {
        if (!ready || !editor) return;
        var value = editor.getValue();
        if (value === last) return;
        if (value.length > maximum) {
            editor.setValue(last, false);
            send("limit");
            return;
        }
        last = value;
        send("change", value);
    }

    function init(options) {
        maximum = options.maximum;
        document.documentElement.style.setProperty("--body-size", options.size + "px");
        document.documentElement.style.setProperty("--body-font", options.family);
        if (!options.editing) {
            document.body.classList.add("reading");
            if (!options.body.trim()) {
                var empty = document.createElement("p");
                empty.className = "empty";
                empty.textContent = options.empty;
                outlet.appendChild(empty);
                send("ready");
            } else {
                Vditor.preview(outlet, options.body, {
                    cdn: cdn, lang: "zh_CN", icon: "material", markdown: markdown,
                    math: math, theme: theme, hljs: code, render: media, anchor: 0
                }).then(function () { send("ready"); }, function () { send("failure"); });
            }
            return;
        }

        document.body.classList.add("editing");
        editor = new Vditor(outlet, {
            cdn: cdn, lang: "zh_CN", icon: "material", mode: "ir", height: "100%", minHeight: 0,
            placeholder: options.empty, value: options.body, cache: {enable: false},
            undoDelay: 120, link: {isOpen: false}, image: {isPreview: false},
            toolbar: ["headings", "bold", "italic", "strike", "line", "quote", "list",
                "ordered-list", "check", "table", "code", "inline-code", "link", "emoji",
                "undo", "redo"],
            preview: {markdown: markdown, math: math, theme: theme, hljs: code, render: media, actions: []},
            input: sync,
            after: function () {
                last = editor.getValue();
                ready = true;
                // Send ordinary input without waiting for the editor's history timer.
                outlet.addEventListener("input", function (event) {
                    if (!event.isComposing) setTimeout(sync, 0);
                });
                outlet.addEventListener("compositionend", function () { setTimeout(sync, 0); });
                queued.forEach(function (snippet) { editor.insertMD(snippet); });
                queued.length = 0;
                sync();
                send("ready");
            }
        });
    }

    window.addEventListener("message", function (event) {
        if (port || event.data !== "emoscroll" || event.ports.length !== 1) return;
        port = event.ports[0];
        port.onmessage = function (message) {
            var command = JSON.parse(message.data);
            switch (command.type) {
                case "init":
                    try { init(command); } catch (error) { send("failure"); }
                    break;
                case "toolbar":
                    document.body.classList.toggle("toolbar-hidden", !command.visible);
                    break;
                case "insert":
                    if (ready && editor) {
                        editor.insertMD(command.snippet);
                        sync();
                    } else {
                        queued.push(command.snippet);
                    }
                    break;
                case "sync":
                    sync();
                    send("synced", command.id);
                    break;
            }
        };
    });

    document.addEventListener("click", function (event) {
        var link = event.target.closest("a[href]");
        if (!link) return;
        event.preventDefault();
        var destination = link.getAttribute("href");
        if (destination.charAt(0) !== "#") return;
        try {
            var target = document.getElementById(decodeURIComponent(destination.slice(1)));
            if (target) target.scrollIntoView();
        } catch (ignored) {}
    });
}());

