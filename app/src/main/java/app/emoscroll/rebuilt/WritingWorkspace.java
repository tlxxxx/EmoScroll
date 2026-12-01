package app.emoscroll.rebuilt;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class WritingWorkspace {
    private final MainActivity host;
    private final Journal store;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable autosave = () -> flush();
    private Journal.Note book, chapter;
    private TextView status, stats;
    private EditText editor;
    private DocumentPane document;
    private boolean wideLayout;
    private DocumentPane.State resizeState;
    private boolean dirty;
    private DocumentPane.Mode editorMode;
    private String chapterQuery = "";
    private String libraryQuery = "";

    WritingWorkspace(MainActivity host, Journal store) {
        this.host = host;
        this.store = store;
    }

    boolean flush() {
        handler.removeCallbacks(autosave);
        if (!dirty || chapter == null) return true;
        try {
            store.save(chapter);
            dirty = false;
            updateStatus();
            return true;
        } catch (RuntimeException e) {
            if (status != null) status.setText("保存失败");
            return false;
        }
    }

    void detach() {
        document = null;
        editor = null;
        status = null;
        stats = null;
    }

    void close() {
        handler.removeCallbacks(autosave);
        detach();
        book = chapter = null;
        libraryQuery = chapterQuery = "";
        resizeState = null;
    }

    void library() {
        host.pageHeader("写作", "作品库", null);
        LinearLayout surface = host.surface();
        LinearLayout tools = host.column();
        tools.setPadding(host.dp(22), 0, host.dp(22), host.dp(8));
        EditText search = host.field("搜索作品", libraryQuery, true, 120);
        tools.addView(search);
        host.addSpaced(tools, host.button("＋ 新建作品", true, this::createBook), 8);
        surface.addView(tools);
        LinearLayout list = host.scroll(surface);
        List<Journal.Note> books = store.books();
        host.watch(search, value -> { libraryQuery = value; renderLibrary(list, books); });
        renderLibrary(list, books);
    }

    private void renderLibrary(LinearLayout list, List<Journal.Note> books) {
        list.removeAllViews();
        String query = normalized(libraryQuery);
        int displayed = 0;
        for (Journal.Note value : books) {
            if (!normalized(value.title).contains(query)) continue;
            displayed++;
            host.action(list, value.displayTitle(), "打开章节目录和正文", () -> openBook(value));
        }
        if (displayed == 0) host.empty(list, query.isEmpty() ? "新建第一部作品" : "没有匹配的作品",
                query.isEmpty() ? "一部作品可以包含多个章节。" : null);
    }

    private void createBook() {
        askTitle("新建作品", "作品名称", "", value -> {
            Journal.Note next = new Journal.Note();
            next.kind = Journal.BOOK;
            next.title = value;
            if (save(next)) openBook(next);
        });
    }

    private void openBook(Journal.Note selected) {
        if (!flush()) return;
        book = selected;
        chapterQuery = "";
        List<Journal.Note> chapters = store.chapters(book.id);
        chapter = chapters.isEmpty() ? null : chapters.get(0);
        editorMode = DocumentPane.Mode.PREVIEW;
        host.hideKeyboard();
        host.show("workspace");
    }

    void resizeWorkspace() {
        if (wideLayout == isWide()) return;
        resizeState = document == null ? null : document.state();
        host.show("workspace");
        resizeState = null;
    }

    private boolean isWide() {
        return host.getResources().getConfiguration().screenWidthDp >= 680;
    }

    void workspace() {
        if (book == null) { host.show("writing"); return; }
        LinearLayout surface = host.surface();
        LinearLayout bar = host.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(host.dp(12), host.dp(5), host.dp(12), host.dp(5));
        bar.addView(host.button("‹ 作品库", false, () -> host.afterLatest(() -> host.show("writing"))));
        TextView title = host.text(book.displayTitle(), 20, MainActivity.INK, true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(host.dp(12), 0, host.dp(8), 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(host.button("作品选项", false, () -> host.afterLatest(this::bookOptions)));
        surface.addView(bar);

        wideLayout = isWide();
        LinearLayout catalog = null, menu = null;
        LinearLayout body = host.row();
        surface.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        if (wideLayout) {
            catalog = host.column();
            catalog.setBackgroundColor(0xffecefe6);
            body.addView(catalog, new LinearLayout.LayoutParams(host.dp(242), ViewGroup.LayoutParams.MATCH_PARENT));
            chapterCatalog(catalog, null);
        }

        LinearLayout manuscript = host.column();
        body.addView(manuscript, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        if (!wideLayout) {
            menu = host.row();
            menu.setPadding(host.dp(14), host.dp(3), host.dp(14), host.dp(3));
            menu.addView(host.button("章节目录", false, () -> host.afterLatest(this::chapterDialog)));
            menu.addView(host.button("＋ 新建章节", true, () -> host.afterLatest(this::createChapter)));
            manuscript.addView(menu);
        }
        if (chapter == null) {
            LinearLayout list = host.scroll(manuscript);
            host.empty(list, "还没有章节", "可以新建章节，也可以导入 Markdown 或纯文本。");
            host.action(list, "导入文稿", ".md 或 UTF-8 .txt", this::startImport);
            return;
        }
        renderChapter(manuscript, bar, catalog, menu);
    }

    private void chapterCatalog(LinearLayout panel, AlertDialog dialog) {
        LinearLayout controls = host.column();
        controls.setPadding(host.dp(18), host.dp(6), host.dp(18), host.dp(5));
        EditText search = host.field("搜索章节标题或正文", chapterQuery, true, 160);
        controls.addView(search);
        host.addSpaced(controls, host.button("＋ 新建章节", true, () -> host.afterLatest(() -> {
            if (dialog != null) dialog.dismiss();
            createChapter();
        })), 7);
        panel.addView(controls);
        LinearLayout list = host.scroll(panel);
        List<Journal.Note> chapters = store.chapters(book.id);
        host.watch(search, value -> { chapterQuery = value; renderCatalog(list, chapters, dialog); });
        renderCatalog(list, chapters, dialog);
    }

    private void renderCatalog(LinearLayout list, List<Journal.Note> chapters, AlertDialog dialog) {
        list.removeAllViews();
        String query = normalized(chapterQuery);
        int matched = 0;
        for (int index = 0; index < chapters.size(); index++) {
            Journal.Note row = chapters.get(index);
            if (!normalized(row.title).contains(query) && !normalized(row.body).contains(query)) continue;
            boolean selected = chapter != null && row.id.equals(chapter.id);
            String summary = "第 " + (index + 1) + " 章" + (selected ? " · 当前章节" : "");
            host.action(list, row.displayTitle(), summary, () -> host.afterLatest(() -> {
                if (!flush()) { host.toast("请先保存当前章节。"); return; }
                if (dialog != null) dialog.dismiss();
                chapter = store.find(row.id);
                editorMode = DocumentPane.Mode.PREVIEW;
                host.hideKeyboard();
                host.show("workspace");
            }));
            matched++;
        }
        if (matched == 0) host.empty(list, query.isEmpty() ? "暂无章节" : "没有匹配的章节", null);
    }

    private void chapterDialog() {
        if (!flush()) return;
        LinearLayout panel = host.column();
        int height = Math.min(560, Math.max(220, host.getResources().getConfiguration().screenHeightDp - 185));
        android.widget.FrameLayout bounds = new android.widget.FrameLayout(host);
        bounds.addView(panel, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(height)));
        AlertDialog dialog = new AlertDialog.Builder(host).setTitle("章节目录")
                .setView(bounds).setNegativeButton("关闭", null).create();
        chapterCatalog(panel, dialog);
        secureShow(dialog);
    }

    private void createChapter() {
        if (!flush()) return;
        int next = store.chapters(book.id).size() + 1;
        askTitle("新建章节", "章节标题", "第 " + next + " 章", value -> addChapter(value, ""));
    }

    private Journal.Note newChapter(String heading, String body) {
        Journal.Note next = new Journal.Note();
        next.kind = Journal.CHAPTER;
        next.parent = book.id;
        next.title = heading;
        next.body = body;
        int max = 0;
        for (Journal.Note row : store.chapters(book.id)) max = Math.max(max, row.position);
        next.position = max + 1;
        return next;
    }

    void addChapter(String title, String body) {
        if (book == null || !flush()) return;
        Journal.Note next = newChapter(title, body);
        if (!save(next)) return;
        chapter = next;
        editorMode = DocumentPane.Mode.RICH;
        host.show("workspace");
    }

    private void renderChapter(LinearLayout container, View bookBar, View catalog, View menu) {
        List<Journal.Note> chapters = store.chapters(book.id);
        int index = 0;
        while (index < chapters.size() && !chapter.id.equals(chapters.get(index).id)) index++;
        LinearLayout head = host.column();
        head.setPadding(host.dp(20), host.dp(11), host.dp(20), host.dp(7));
        TextView position = host.text("第 " + (index + 1) + " 章", 13, MainActivity.JADE, true);
        head.addView(position);
        TextView title = host.text(chapter.displayTitle(), 27, MainActivity.INK, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        head.addView(title);
        LinearLayout details = host.row();
        stats = host.text("", 13, MainActivity.MUTED, false);
        details.addView(stats, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        status = host.text("", 13, MainActivity.MUTED, false);
        details.addView(status);
        head.addView(details);
        LinearLayout modes = host.row();
        modes.addView(host.button("标题大纲", false, () -> host.afterLatest(this::headings)));
        modes.addView(host.button("章节选项", false, () -> host.afterLatest(this::chapterOptions)));
        HorizontalScrollView modeStrip = new HorizontalScrollView(host);
        modeStrip.setHorizontalScrollBarEnabled(false);
        modeStrip.addView(modes);
        host.addSpaced(head, modeStrip, 6);
        container.addView(head);
        View line = new View(host);
        line.setBackgroundColor(MainActivity.LINE);
        container.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.dp(1)));

        document = new DocumentPane(host, "在此写作，支持 Markdown", chapter.body,
                Journal.MAX_CHAPTER, "章节还是空的", editorMode);
        host.attachDocument(document);
        document.onModeChanged(() -> editorMode = document.mode());
        container.addView(document, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        HorizontalScrollView format = new HorizontalScrollView(host);
        format.setHorizontalScrollBarEnabled(false);
        format.setPadding(host.dp(15), 0, host.dp(15), host.dp(4));
        LinearLayout tools = host.row();
        format.addView(tools);
        tools.addView(host.button("标题", false, () -> insert("## ", "", true)));
        tools.addView(host.button("粗体", false, () -> insert("**", "**", false)));
        tools.addView(host.button("斜体", false, () -> insert("*", "*", false)));
        tools.addView(host.button("引用", false, () -> insert("> ", "", true)));
        tools.addView(host.button("列表", false, () -> insert("- ", "", true)));
        tools.addView(host.button("代码", false, () -> insert("```\n", "\n```", true)));
        document.setFormatToolbar(format);
        editor = document.editor;
        host.watch(editor, value -> {
            chapter.body = value;
            dirty = true;
            updateStatus();
            handler.removeCallbacks(autosave);
            handler.postDelayed(autosave, 560);
        });

        LinearLayout bottom = host.row();
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(host.dp(14), host.dp(3), host.dp(14), host.dp(5));
        final int ordinal = index;
        TextView progress = host.text((ordinal + 1) + " / " + chapters.size(), 13, MainActivity.MUTED, false);
        progress.setGravity(Gravity.CENTER);
        TextView previous = host.button("‹ 上一章", false, () -> host.afterLatest(() -> changeChapter(chapters, ordinal - 1)));
        TextView next = host.button("下一章 ›", false, () -> host.afterLatest(() -> changeChapter(chapters, ordinal + 1)));
        previous.setEnabled(ordinal > 0);
        next.setEnabled(ordinal + 1 < chapters.size());
        if (!previous.isEnabled()) previous.setAlpha(.5f);
        if (!next.isEnabled()) next.setAlpha(.5f);
        bottom.addView(previous);
        bottom.addView(progress, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bottom.addView(next);
        container.addView(bottom);
        document.hideWithTools(bookBar, catalog, menu, head, line, bottom);
        if (resizeState != null) document.restore(resizeState);
        updateStatus();
    }


    private void updateStatus() {
        if (chapter == null) return;
        if (stats != null) stats.setText(characters(chapter.body) + " 字符");
        if (status != null) status.setText(dirty ? "正在保存…" : "已保存");
    }

    private static int characters(String value) {
        int count = 0;
        for (int index = 0; index < value.length();) {
            int scalar = value.codePointAt(index);
            if (!Character.isWhitespace(scalar)) count++;
            index += Character.charCount(scalar);
        }
        return count;
    }

    private void changeChapter(List<Journal.Note> chapters, int index) {
        if (index < 0 || index >= chapters.size() || !flush()) return;
        chapter = store.find(chapters.get(index).id);
        editorMode = DocumentPane.Mode.PREVIEW;
        host.hideKeyboard();
        host.show("workspace");
    }

    private void insert(String before, String after, boolean block) {
        if (editor == null) return;
        int start = Math.max(0, Math.min(editor.getSelectionStart(), editor.getSelectionEnd()));
        int end = Math.max(start, Math.max(editor.getSelectionStart(), editor.getSelectionEnd()));
        Editable input = editor.getText();
        if (block && start > 0 && input.charAt(start - 1) != '\n') before = "\n" + before;
        String selected = input.subSequence(start, end).toString();
        int length = before.length() + selected.length() + after.length();
        if (input.length() - (end - start) + length > Journal.MAX_CHAPTER) {
            host.toast("已达到单章字符上限。");
            return;
        }
        input.replace(start, end, before + selected + after);
        editor.requestFocus();
        editor.setSelection(start + before.length() + selected.length());
    }

    private void headings() {
        if (!flush()) return;
        List<MarkdownText.HeadingEntry> headings = MarkdownText.headings(chapter.body);
        if (headings.isEmpty()) {
            secureShow(new AlertDialog.Builder(host).setTitle("标题大纲")
                    .setMessage("用 #、## 等 Markdown 标记添加标题，添加后可从这里跳转。")
                    .setPositiveButton("关闭", null).create());
            return;
        }
        String[] names = new String[headings.size()];
        for (int i = 0; i < names.length; i++) names[i] = headings.get(i).title;
        secureShow(new AlertDialog.Builder(host).setTitle("标题大纲").setItems(names, (dialog, which) -> {
            int offset = headings.get(which).offset;
            document.showSource(() -> {
                editor.requestFocus();
                editor.setSelection(Math.min(editor.length(), Math.max(0, offset)));
            });
        }).setNegativeButton("关闭", null).create());
    }

    private void bookOptions() {
        if (!flush()) return;
        String[] items = {"重命名作品", "导入文稿", "导出整部作品", "删除作品"};
        secureShow(new AlertDialog.Builder(host).setTitle("作品选项")
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            askTitle("重命名作品", "作品名称", book.title, title -> {
                                book.title = title;
                                if (save(book)) host.show("workspace");
                            });
                            break;
                        case 1: startImport(); break;
                        case 2: host.exportManuscript(book.title, bookMarkdown()); break;
                        default: deleteBook();
                    }
                }).setNegativeButton("取消", null).create());
    }

    private void chapterOptions() {
        if (!flush()) return;
        String[] items = {"重命名章节", "上移", "下移", "导出本章", "删除章节"};
        secureShow(new AlertDialog.Builder(host).setTitle("章节选项")
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            askTitle("重命名章节", "章节标题", chapter.title, title -> {
                                chapter.title = title;
                                if (save(chapter)) host.show("workspace");
                            });
                            break;
                        case 1: move(-1); break;
                        case 2: move(1); break;
                        case 3: host.exportManuscript(chapter.title, "# " + chapter.title + "\n\n" + chapter.body + "\n"); break;
                        default: deleteChapter();
                    }
                }).setNegativeButton("取消", null).create());
    }

    private void move(int direction) {
        List<Journal.Note> chapters = store.chapters(book.id);
        int at = 0;
        while (at < chapters.size() && !chapters.get(at).id.equals(chapter.id)) at++;
        int target = at + direction;
        if (at >= chapters.size() || target < 0 || target >= chapters.size()) {
            host.toast(direction < 0 ? "已经是第一章" : "已经是最后一章");
            return;
        }
        java.util.Collections.swap(chapters, at, target);
        ArrayList<Journal.Note> affected = new ArrayList<>();
        for (int i = 0; i < chapters.size(); i++) {
            Journal.Note row = chapters.get(i);
            if (row.position == i + 1) continue;
            row.position = i + 1;
            affected.add(row);
        }
        try {
            store.saveTogether(affected);
            chapter = store.find(chapter.id);
            host.show("workspace");
        } catch (RuntimeException error) { host.toast("无法调整章节顺序。"); }
    }

    private void deleteChapter() {
        confirmDelete("删除这一章？", "正文会从当前作品移除。", () -> {
            Journal.Note selected = store.find(chapter.id);
            try {
                store.changeState(selected, Journal.DELETED);
                List<Journal.Note> remaining = store.chapters(book.id);
                chapter = remaining.isEmpty() ? null : remaining.get(0);
                editorMode = DocumentPane.Mode.PREVIEW;
                host.show("workspace");
            } catch (RuntimeException error) { host.toast("无法删除章节。"); }
        });
    }

    private void deleteBook() {
        confirmDelete("删除这部作品？", "作品及其中的全部章节都会移除。", () -> {
            List<Journal.Note> removed = store.chapters(book.id);
            removed.add(store.find(book.id));
            for (Journal.Note row : removed) {
                row.title = row.body = "";
                row.state = Journal.DELETED;
            }
            try {
                store.saveTogether(removed);
                book = chapter = null;
                host.show("writing");
            } catch (RuntimeException error) { host.toast("无法删除作品。"); }
        });
    }

    private void confirmDelete(String title, String detail, Runnable action) {
        secureShow(new AlertDialog.Builder(host).setTitle(title).setMessage(detail)
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> action.run()).create());
    }

    private void startImport() {
        if (flush()) host.importManuscript();
    }

    private String bookMarkdown() {
        StringBuilder message = new StringBuilder("# ").append(book.title).append("\n\n");
        for (Journal.Note row : store.chapters(book.id)) message.append("## ").append(row.title)
                .append("\n\n").append(row.body).append("\n\n");
        return message.toString();
    }

    private boolean save(Journal.Note row) {
        try { store.save(row); return true; }
        catch (RuntimeException error) { host.toast("无法保存，请检查设备可用空间。"); return false; }
    }

    private void askTitle(String title, String hint, String initial, MainActivity.Choice done) {
        LinearLayout fields = host.column();
        fields.setPadding(host.dp(22), host.dp(5), host.dp(22), host.dp(5));
        EditText input = host.field(hint, initial, true, Journal.MAX_TITLE);
        fields.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(host).setTitle(title).setView(fields)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(event -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) { input.setError("请输入名称"); return; }
            dialog.dismiss();
            done.choose(value);
        }));
        secureShow(dialog);
    }

    private static void secureShow(AlertDialog dialog) {
        dialog.show();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private static String normalized(String text) { return text.trim().toLowerCase(Locale.ROOT); }
}

