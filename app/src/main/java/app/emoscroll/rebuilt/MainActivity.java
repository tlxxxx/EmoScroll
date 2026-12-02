package app.emoscroll.rebuilt;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    static final int PAPER = 0xfff6f3ed, WHITE = 0xfffffdf8, INK = 0xff1c332b;
    static final int MUTED = 0xff56655d, JADE = 0xff2c6656, FOREST = 0xff17382e;
    static final int LINE = 0xffdfded2, GOLD = 0xffe4c398, RED = 0xff9d4838;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int PHOTO = 40, EXPORT = 41, IMPORT = 42, FONT = 43, WRITING_IMPORT = 44, WRITING_EXPORT = 45;
    private static final int SYNC_FOLDER = 46, SYNC_BACKUP = 47;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService jobs = Executors.newSingleThreadExecutor();
    private final Runnable deferredSave = () -> flush();
    private Journal data;
    private VaultAccounts accounts;
    private VaultAccounts.Open session;
    private Typography typography;
    private WritingWorkspace writing;
    private WritingExport pendingManuscript;
    private WritingExport.Format pendingWritingFormat;
    private boolean songExpanded;
    private LinearLayout root, main, recordColumns;
    private View recordDetails;
    private DocumentPane document;
    private int documentSystemUi;
    private String page = "timeline", query = "", moodFilter = "", track = "", editorReturn = "timeline";
    private Journal.Note active;
    private int contentFilter;
    private TextView saveStatus;
    private boolean dirty, persisted;
    private CloudSync cloudSync;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        accounts = new VaultAccounts(getApplicationContext());
        clearLegacyTempFiles();
        applyScreenOrientation(getSharedPreferences("display", MODE_PRIVATE).getBoolean("landscape", false));
        locked();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        flush();
        super.onSaveInstanceState(out);
    }

    private void clearLegacyTempFiles() {
        java.io.File[] files = getCacheDir().listFiles((folder, name) -> name.startsWith("journal-import-") || name.startsWith("writing-font-") || name.startsWith("writing-export-"));
        if (files != null) for (java.io.File file : files) file.delete();
    }

    @Override protected void onPause() {
        afterLatest(this::flush);
        flush();
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(deferredSave);
        detachDocument();
        if (writing != null) writing.close();
        pendingManuscript = null;
        pendingWritingFormat = null;
        VaultAccounts.Open closing = session;
        if (closing != null) jobs.execute(closing::close);
        jobs.shutdown();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (session == null) { super.onBackPressed(); return; }
        if (document != null && document.exitFullscreen()) return;
        if (active != null) { leaveEditor(); return; }
        if ("track".equals(page)) { show("songs"); return; }
        if ("workspace".equals(page)) { afterLatest(() -> { hideKeyboard(); show("writing"); }); return; }
        if ("trash".equals(page) || "photos".equals(page) || "anniversary".equals(page) || "garden".equals(page)) {
            show("settings");
            return;
        }
        if (!"timeline".equals(page)) { show("timeline"); return; }
        super.onBackPressed();
    }

    void show(String destination) {
        if (session == null) { locked(); return; }
        if (writing != null && !writing.flush()) { toast("请先保存当前章节。"); return; }
        if (writing != null) writing.detach();
        active = null;
        page = destination;
        shell();
        switch (page) {
            case "writing": writing.library(); nav(); break;
            case "workspace": writing.workspace(); break;
            case "songs": songs(); break;
            case "track": trackPage(); break;
            case "settings": settings(); break;
            case "trash": trash(); break;
            case "photos": photos(); break;
            case "anniversary": anniversary(); break;
            case "garden": garden(); break;
            default: timeline();
        }
    }

    LinearLayout surface() { return main; }

    @Override public void onConfigurationChanged(android.content.res.Configuration updated) {
        super.onConfigurationChanged(updated);
        if ("workspace".equals(page) && writing != null) afterLatest(writing::resizeWorkspace);
        if ("editor".equals(page) && recordColumns != null) layoutRecordColumns();
    }

    private void shell() {
        detachDocument();
        recordColumns = null;
        recordDetails = null;
        root = new LinearLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                if (document != null) document.measureViewport(View.MeasureSpec.getSize(height));
                super.onMeasure(width, height);
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAPER);
        root.setFocusableInTouchMode(true);
        main = column();
        root.addView(main, new LinearLayout.LayoutParams(MATCH, 0, 1));
        setContentView(root);
        root.requestFocus();
    }

    private void nav() {
        LinearLayout bar = row();
        bar.setPadding(dp(12), dp(6), dp(12), dp(6));
        bar.setBackgroundColor(FOREST);
        navItem(bar, "记录", "timeline", "timeline".equals(page));
        navItem(bar, "写作", "writing", "writing".equals(page));
        navItem(bar, "歌曲", "songs", "songs".equals(page));
        navItem(bar, "我的", "settings", "settings".equals(page));
        root.addView(bar, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    private void navItem(LinearLayout bar, String label, String destination, boolean selected) {
        TextView item = text(label, 15, selected ? FOREST : 0xffe6eee8, true);
        item.setGravity(Gravity.CENTER);
        item.setMinHeight(dp(48));
        item.setBackground(ripple(selected ? 0xffe2ecdf : FOREST, 14));
        item.setOnClickListener(v -> { hideKeyboard(); show(destination); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WRAP, 1);
        lp.setMargins(dp(3), 0, dp(3), 0);
        bar.addView(item, lp);
    }

    void pageHeader(String title, String detail, Runnable back) {
        LinearLayout top = column();
        top.setPadding(dp(22), dp(16), dp(22), dp(10));
        if (back != null) top.addView(button("‹ 返回", false, back));
        TextView heading = text(title, 34, INK, true);
        heading.setTypeface(Typeface.create("serif", Typeface.BOLD));
        top.addView(heading);
        if (detail != null) {
            TextView line = text(detail, 14, MUTED, false);
            line.setPadding(0, dp(4), 0, dp(2));
            top.addView(line);
        }
        main.addView(top);
    }

    private void timeline() {
        List<Journal.Note> notes = data.list(Journal.LIVE);
        LinearLayout head = row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(22), dp(19), dp(22), dp(10));
        LinearLayout name = column();
        TextView title = text("心事卷轴", 34, INK, true);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        name.addView(title);
        name.addView(text(format(System.currentTimeMillis(), "M月d日 EEEE"), 14, MUTED, false));
        head.addView(name, new LinearLayout.LayoutParams(0, WRAP, 1));
        head.addView(button("＋ 写记录", true, this::newRecord));
        main.addView(head);

        LinearLayout tools = column();
        tools.setPadding(dp(22), dp(4), dp(22), dp(6));
        EditText search = field("搜索标题、正文或歌曲", query, true, 240);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((label, action, event) -> { hideKeyboard(); search.clearFocus(); return true; });
        tools.addView(search, new LinearLayout.LayoutParams(MATCH, WRAP));
        TextView content = button("内容 · " + new String[]{"全部", "图片", "歌曲"}[contentFilter],
                contentFilter != 0, this::chooseContent);
        addSpaced(tools, content, 6);
        main.addView(tools);
        LinearLayout list = scroll(main);
        main.addView(moodStrip(moodFilter, value -> {
            moodFilter = value;
            hideKeyboard();
            show("timeline");
        }), 2);
        nav();
        watch(search, value -> { query = value; renderTimeline(list, notes); });
        renderTimeline(list, notes);
    }

    private void renderTimeline(LinearLayout list, List<Journal.Note> notes) {
        list.removeAllViews();
        String needle = query.trim().toLowerCase(Locale.ROOT);
        String previous = "";
        int count = 0;
        for (Journal.Note note : notes) {
            if (!moodFilter.isEmpty() && !moodFilter.equals(note.mood)) continue;
            if (contentFilter == 1 && !note.hasPhoto) continue;
            if (contentFilter == 2 && note.song.trim().isEmpty()) continue;
            if (!(note.title + "\n" + note.body + "\n" + note.song + "\n" + note.mood)
                    .toLowerCase(Locale.ROOT).contains(needle)) continue;
            String month = format(note.created, "yyyy年 M月");
            if (!month.equals(previous)) { section(list, month); previous = month; }
            noteCard(list, note, () -> openEditor(note, true));
            count++;
        }
        if (count == 0) {
            if (!needle.isEmpty() || !moodFilter.isEmpty() || contentFilter != 0) empty(list, "没有匹配的记录", "试试其他关键词或情绪。");
            else empty(list, "从今天写起", "记下一段心事、一张照片，或一首想留住的歌。");
        }
    }

    private void noteCard(LinearLayout list, Journal.Note note, Runnable open) {
        LinearLayout card = column();
        card.setPadding(dp(16), dp(12), dp(16), dp(13));
        card.setBackground(ripple(WHITE, 16));
        card.setOnClickListener(v -> open.run());
        String meta = format(note.created, "M月d日  HH:mm");
        if (!note.mood.isEmpty()) meta += "  ·  " + note.mood;
        card.addView(text(meta, 13, JADE, true));
        TextView title = text(note.displayTitle(), 19, INK, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(0, dp(4), 0, 0);
        card.addView(title);
        if (!note.body.trim().isEmpty() && !note.body.trim().equals(note.displayTitle())) {
            TextView preview = text(note.body.trim(), 15, MUTED, false);
            preview.setMaxLines(2);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            preview.setPadding(0, dp(4), 0, 0);
            card.addView(preview);
        }
        if (!note.song.trim().isEmpty()) card.addView(text("♪  " + note.song.trim(), 13, JADE, true));
        addSpaced(list, card, 8);
    }

    private void songs() {
        pageHeader("歌曲展台", null, null);
        LinearLayout list = scroll(main);
        nav();
        Map<String, Integer> songs = new TreeMap<>();
        for (Journal.Note note : data.list(Journal.LIVE)) {
            String song = note.song.trim();
            if (!song.isEmpty()) songs.put(song, songs.containsKey(song) ? songs.get(song) + 1 : 1);
        }
        if (songs.isEmpty()) empty(list, "还没有关联的歌曲", "编辑记录时填写歌名，就能从这里找到相关心事。");
        for (Map.Entry<String, Integer> item : songs.entrySet()) {
            action(list, "♪  " + item.getKey(), item.getValue() + " 条记录", () -> {
                track = item.getKey();
                show("track");
            });
        }
    }

    private void trackPage() {
        pageHeader(track, "相关记录", () -> show("songs"));
        LinearLayout list = scroll(main);
        int count = 0;
        for (Journal.Note note : data.list(Journal.LIVE)) {
            if (!track.equals(note.song.trim())) continue;
            noteCard(list, note, () -> openEditor(note, true));
            count++;
        }
        if (count == 0) empty(list, "这首歌暂无记录", null);
    }

    private void settings() {
        List<Journal.Note> notes = data.list(Journal.LIVE);
        pageHeader("我的", notes.size() + " 条心事", null);
        LinearLayout list = scroll(main);
        nav();
        accountSection(list);
        section(list, "回顾");
        action(list, "情绪统计", "查看各类情绪的记录数量", () -> statistics(notes));
        action(list, "照片回忆", null, () -> show("photos"));
        action(list, "心事花园", "按情绪回顾记录", () -> show("garden"));
        action(list, "往年今日", null, () -> show("anniversary"));
        action(list, "回收站", data.list(Journal.TRASH).size() + " 条记录", () -> show("trash"));
        section(list, "排版");
        action(list, "字体与排版", "设置正文和写作字体、字号或导入字体", this::typographyDialog);
        boolean landscape = getSharedPreferences("display", MODE_PRIVATE).getBoolean("landscape", false);
        action(list, "屏幕方向", landscape ? "横屏" : "跟随系统", this::chooseScreenOrientation);
        section(list, "数据");
        action(list, "导出备份", "导出需独立密码的加密文件", this::exportBackup);
        action(list, "恢复备份", "支持加密备份和旧版 JSON、ESM 文件", this::importBackup);
        action(list, "本机备份目录", "下载前保存本机加密备份", this::backupDirectory);
        for (String provider : new String[]{"dav", "onedrive", "google", "other"})
            action(list, syncName(provider), "手动上传或下载加密备份", () -> syncPanel(provider));
        action(list, "关于", null, this::showAbout);
    }

    private void chooseScreenOrientation() {
        boolean landscape = getSharedPreferences("display", MODE_PRIVATE).getBoolean("landscape", false);
        new AlertDialog.Builder(this).setTitle("屏幕方向")
                .setSingleChoiceItems(new String[]{"跟随系统", "横屏"}, landscape ? 1 : 0, (dialog, which) -> {
                    dialog.dismiss();
                    boolean enabled = which == 1;
                    getSharedPreferences("display", MODE_PRIVATE).edit().putBoolean("landscape", enabled).apply();
                    applyScreenOrientation(enabled);
                    show("settings");
                }).setNegativeButton("取消", null).show();
    }

    private void applyScreenOrientation(boolean landscape) {
        setRequestedOrientation(landscape
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }

    private void showAbout() {
        String description = "独立重建版";
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            description = version + " · " + description;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
        new AlertDialog.Builder(this).setTitle("心事卷轴")
                .setMessage(description).setPositiveButton("关闭", null).show();
    }

    private void accountSection(LinearLayout list) {
        section(list, "账号");
        TextView info = text(session.username + "  ·  " + (session.bound ? "恢复邮箱已绑定" : "尚未绑定恢复邮箱"),
                16, INK, true);
        info.setPadding(dp(4), dp(8), 0, dp(5));
        addSpaced(list, info, 4);
        action(list, session.bound ? "更换绑定邮箱或恢复密钥" : "绑定邮箱",
                "用于忘记密码时恢复记录空间", () -> accountDialog(AccountAction.BIND, false));
        action(list, "修改密码", session.bound ? "需要绑定邮箱和当前密码" : "请先绑定邮箱", () -> {
            if (session.bound) accountDialog(AccountAction.CHANGE, false);
            else toast("请先绑定邮箱，再修改密码。");
        });
        action(list, "退出登录", "关闭当前账号的加密记录空间", this::lockAfterSignOut);
    }

    private void locked() {
        active = null;
        page = "locked";
        shell();
        pageHeader("心事卷轴", "登录后打开你的加密记录空间", null);
        LinearLayout list = scroll(main);
        action(list, "登录", "使用用户名或绑定邮箱", () -> accountDialog(AccountAction.LOGIN, false));
        action(list, "注册本机账号", "创建独立的加密记录空间", () -> accountDialog(AccountAction.REGISTER, false));
        action(list, "忘记密码", "使用绑定邮箱与恢复密钥重设密码", () -> accountDialog(AccountAction.RESET, false));
        if (accounts.hasLegacyJournal() && accounts.legacyUsername().isEmpty()) {
            action(list, "迁移未设账号的旧版记录", "创建账号并将旧记录移入该账号", () ->
                    new AlertDialog.Builder(this).setTitle("迁移旧版记录")
                            .setMessage("这台设备上有未设账号的旧记录。完成后，记录将归新注册的账号所有。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("继续", (d, w) -> accountDialog(AccountAction.REGISTER, true)).show());
        } else if (!accounts.legacyUsername().isEmpty()) {
            section(list, "从旧版升级");
            addSpaced(list, text("使用原有账号和密码登录，可迁移旧记录。迁移后请重新设置恢复邮箱。",
                    15, MUTED, false), 6);
        }
    }

    private void lockAfterSignOut() {
        if (!flush()) { toast("请先保存未保存的记录。"); return; }
        hideKeyboard();
        clearJournalClipboard();
        handler.removeCallbacks(deferredSave);
        VaultAccounts.Open closing = session;
        session = null;
        data = null;
        if (writing != null) writing.close();
        writing = null;
        typography = null;
        pendingManuscript = null;
        pendingWritingFormat = null;
        query = moodFilter = track = "";
        cloudSync = null;
        contentFilter = 0;
        songExpanded = dirty = persisted = false;
        editorReturn = "timeline";
        active = null;
        saveStatus = null;
        closing.close();
        locked();
    }

    private void clearJournalClipboard() {
        try {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            android.content.ClipDescription clip = clipboard.getPrimaryClipDescription();
            if (clip == null || !"心事卷轴".contentEquals(clip.getLabel())) return;
            if (android.os.Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip();
            else clipboard.setPrimaryClip(ClipData.newPlainText("", ""));
        } catch (RuntimeException ignored) { }
    }

    private enum AccountAction {
        REGISTER("注册本机账号", "用户名", "注册", "设置密码", null),
        LOGIN("登录", "用户名或邮箱", "登录", "密码", null),
        BIND("绑定恢复邮箱", "邮箱地址", "绑定并生成恢复密钥", "当前密码", null),
        CHANGE("修改密码", "绑定邮箱", "确认修改", "当前密码", "新密码"),
        RESET("重设密码", "绑定邮箱", "重设密码", "恢复密钥", "新密码");

        final String title, identity, submit, secret, next;
        AccountAction(String title, String identity, String submit, String secret, String next) {
            this.title = title;
            this.identity = identity;
            this.submit = submit;
            this.secret = secret;
            this.next = next;
        }
    }

    private void accountDialog(AccountAction action, boolean migrate) {
        boolean requiresOpen = action == AccountAction.BIND || action == AccountAction.CHANGE;
        if (requiresOpen != (session != null)) return;
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(6), dp(22), dp(12));
        int limit = action == AccountAction.REGISTER ? LocalAccount.MAX_USERNAME : LocalAccount.MAX_EMAIL;
        EditText identity = field(action.identity, "", true, limit);
        if (action != AccountAction.REGISTER) {
            identity.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                    android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
            protectInput(identity);
        }
        EditText secret = secretField(action.secret, LocalAccount.MAX_PASSWORD);
        EditText next = action.next == null ? null : secretField(action.next, LocalAccount.MAX_PASSWORD);
        addSpaced(fields, identity, 4);
        addSpaced(fields, secret, 9);
        if (next != null) addSpaced(fields, next, 9);
        if (action == AccountAction.BIND) addSpaced(fields, text(
                "请保管生成的恢复密钥。重设密码时需要它和绑定邮箱。重新绑定会替换旧密钥。",
                13, MUTED, false), 7);
        if (action == AccountAction.REGISTER) addSpaced(fields, text(
                "用户名为 2–32 个字母、数字、下划线或连字符。密码至少 8 位。",
                13, MUTED, false), 7);
        if (action == AccountAction.RESET) addSpaced(fields, text(
                "输入绑定邮箱和保存的恢复密钥。重设后请用新密码登录。",
                13, MUTED, false), 7);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(action.title)
                .setView(scroll).setNegativeButton("取消", null).setPositiveButton(action.submit, null).create();
        dialog.setOnShowListener(event -> {
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v ->
                    submitAccount(dialog, action, migrate, identity, secret, next));
        });
        dialog.show();
    }

    private EditText secretField(String hint, int limit) {
        EditText input = field(hint, "", true, limit);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        protectInput(input);
        return input;
    }

    private void protectInput(EditText input) {
        input.setSaveEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= 26)
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    }

    private char[] takeSecret(EditText input) {
        if (input == null) return new char[0];
        Editable entry = input.getText();
        char[] secret = new char[entry.length()];
        entry.getChars(0, entry.length(), secret, 0);
        entry.clear();
        return secret;
    }

    private void submitAccount(AlertDialog dialog, AccountAction action, boolean migrate,
                               EditText identity, EditText secret, EditText next) {
        String name = identity.getText().toString().trim();
        if (action == AccountAction.REGISTER && !LocalAccount.validUsername(name)) {
            identity.setError("请输入有效的用户名");
            return;
        }
        if (action != AccountAction.LOGIN && action != AccountAction.REGISTER && !LocalAccount.validEmail(name)) {
            identity.setError("请输入有效的邮箱地址");
            return;
        }
        if (name.isEmpty()) { identity.setError("请填写用户名或邮箱"); return; }
        if (secret.length() == 0) { secret.setError("请填写此项"); return; }
        EditText newPassword = action == AccountAction.REGISTER ? secret : next;
        if (newPassword != null && newPassword.length() < LocalAccount.MIN_PASSWORD) {
            newPassword.setError("密码至少需要 8 位");
            return;
        }
        char[] verification = takeSecret(secret);
        char[] replacement = takeSecret(next);
        VaultAccounts.Open current = session;
        dialog.dismiss();
        if (action == AccountAction.LOGIN || action == AccountAction.REGISTER) {
            work(action.title, () -> {
                try {
                    return action == AccountAction.LOGIN ? accounts.signIn(name, verification)
                            : accounts.register(name, verification, migrate);
                } finally { java.util.Arrays.fill(verification, (char) 0); }
            }, this::openSpace);
            return;
        }
        work(action.title, () -> {
            try {
                switch (action) {
                    case BIND: return accounts.bind(current, name, verification);
                    case CHANGE: accounts.changePassword(current, name, verification, replacement); return "";
                    default: accounts.resetPassword(name, verification, replacement); return "";
                }
            } finally {
                java.util.Arrays.fill(verification, (char) 0);
                java.util.Arrays.fill(replacement, (char) 0);
            }
        }, recovery -> {
            if (action == AccountAction.BIND) {
                show("settings");
                showRecovery(recovery);
            } else if (action == AccountAction.CHANGE) {
                lockAfterSignOut();
                toast("密码已更新，请使用新密码登录。");
            } else toast("密码已重设，请登录。");
        });
    }

    private void openSpace(VaultAccounts.Open opened) {
        session = opened;
        data = opened.journal;
        typography = new Typography(this, data);
        try { typography.load(); }
        catch (Exception error) { toast("无法加载排版设置，已使用默认字体。"); }
        writing = new WritingWorkspace(this, data);
        try { cloudSync = new CloudSync(this, opened); }
        catch (Exception error) { toast("无法加载同步设置。"); }
        show("timeline");
        if (cloudSync != null && cloudSync.backupFolder() == null) backupDirectory();
    }

    private void showRecovery(String code) {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("请保存恢复密钥")
                .setMessage("请将密钥保存在安全的地方。重设密码时需同时输入绑定邮箱和此密钥。\n\n" + code)
                .setCancelable(false).setPositiveButton("我已保存", null).create();
        dialog.show();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }

    private void statistics(List<Journal.Note> notes) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String mood : Journal.MOODS) counts.put(mood, 0);
        for (Journal.Note note : notes) counts.put(note.mood, counts.get(note.mood) + 1);
        StringBuilder report = new StringBuilder();
        for (Map.Entry<String, Integer> item : counts.entrySet()) {
            String label = item.getKey().isEmpty() ? "未标记" : item.getKey();
            report.append(label).append("　").append(item.getValue()).append(" 条\n");
        }
        new AlertDialog.Builder(this).setTitle("情绪统计").setMessage(report.toString().trim())
                .setPositiveButton("完成", null).show();
    }

    private void photos() {
        pageHeader("照片回忆", null, () -> show("settings"));
        LinearLayout list = scroll(main);
        int count = 0;
        for (Journal.Note summary : data.list(Journal.LIVE)) {
            if (!summary.hasPhoto) continue;
            Journal.Note note = data.find(summary.id);
            if (note == null || note.photo == null) continue;
            count++;
            ImageView preview = preview(note.photo);
            preview.setContentDescription("查看照片记录：" + note.displayTitle());
            preview.setOnClickListener(v -> openEditor(note, true));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, dp(180));
            lp.topMargin = dp(12);
            list.addView(preview, lp);
            noteCard(list, note, () -> openEditor(note, true));
        }
        if (count == 0) empty(list, "还没有照片", "可以从编辑页为一条记录添加照片。");
    }

    private void anniversary() {
        pageHeader("往年今日", null, () -> show("settings"));
        LinearLayout list = scroll(main);
        Calendar today = Calendar.getInstance();
        Calendar date = Calendar.getInstance();
        int count = 0;
        for (Journal.Note note : data.list(Journal.LIVE)) {
            date.setTimeInMillis(note.created);
            if (date.get(Calendar.YEAR) >= today.get(Calendar.YEAR) ||
                    date.get(Calendar.MONTH) != today.get(Calendar.MONTH) ||
                    date.get(Calendar.DAY_OF_MONTH) != today.get(Calendar.DAY_OF_MONTH)) continue;
            section(list, format(note.created, "yyyy年"));
            noteCard(list, note, () -> openEditor(note, true));
            count++;
        }
        if (count == 0) empty(list, "今天没有往年记录", null);
    }

    private void trash() {
        pageHeader("回收站", null, () -> show("settings"));
        LinearLayout list = scroll(main);
        List<Journal.Note> notes = data.list(Journal.TRASH);
        if (notes.isEmpty()) empty(list, "回收站为空", null);
        for (Journal.Note note : notes) noteCard(list, note, () ->
                new AlertDialog.Builder(this).setTitle(note.displayTitle())
                        .setItems(new String[]{"恢复", "永久删除"}, (dialog, which) -> {
                            if (which == 0) updateState(note.id, Journal.LIVE);
                            else new AlertDialog.Builder(this).setTitle("永久删除这条记录？")
                                    .setMessage("记录内容会从本地移除，下一次同步将更新云端。")
                                    .setNegativeButton("取消", null)
                                    .setPositiveButton("永久删除", (d, w) -> updateState(note.id, Journal.DELETED)).show();
                        }).show());
    }

    private void updateState(String id, int state) {
        Journal.Note full = data.find(id);
        if (full == null) return;
        try {
            data.changeState(full, state);
            show("trash");
        } catch (RuntimeException e) { toast("操作失败，请重试。"); }
    }


    private void newRecord() {
        String[] labels = Journal.MOODS.clone();
        labels[0] = "暂不选择";
        new AlertDialog.Builder(this).setTitle("选一个此刻的情绪")
                .setItems(labels, (dialog, which) -> {
                    Journal.Note note = new Journal.Note();
                    note.mood = Journal.MOODS[which];
                    openEditor(note, false);
                }).setNegativeButton("取消", null).show();
    }

    private void chooseContent() {
        new AlertDialog.Builder(this).setTitle("筛选内容")
                .setSingleChoiceItems(new String[]{"全部", "图片", "歌曲"}, contentFilter, (dialog, which) -> {
                    contentFilter = which;
                    dialog.dismiss();
                    show("timeline");
                }).setNegativeButton("取消", null).show();
    }

    private void garden() {
        pageHeader("心事花园", "选择一种情绪，回看相应记录", () -> show("settings"));
        LinearLayout list = scroll(main);
        List<Journal.Note> notes = data.list(Journal.LIVE);
        for (String mood : Journal.MOODS) {
            if (mood.isEmpty()) continue;
            int count = 0;
            for (Journal.Note note : notes) if (note.mood.equals(mood)) count++;
            action(list, mood, count + " 条记录", () -> {
                query = "";
                moodFilter = mood;
                contentFilter = 0;
                show("timeline");
            });
        }
    }

    private void openEditor(Journal.Note summary, boolean existing) {
        Journal.Note note = existing ? data.find(summary.id) : summary;
        if (note == null) { toast("这条记录已不存在。"); return; }
        editorReturn = page;
        songExpanded = false;
        hideKeyboard();
        editor(note, existing);
    }

    private void editor(Journal.Note note, boolean existing) {
        page = "editor";
        active = note;
        dirty = false;
        persisted = existing;
        shell();

        LinearLayout top = row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(16), dp(8), dp(16), dp(8));
        top.addView(button("‹ 返回", false, this::leaveEditor));
        saveStatus = text(existing ? "已保存" : "新记录", 14, MUTED, false);
        saveStatus.setGravity(Gravity.CENTER);
        saveStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        top.addView(saveStatus, new LinearLayout.LayoutParams(0, WRAP, 1));
        top.addView(button("完成", true, this::leaveEditor));
        main.addView(top);
        LinearLayout heading = column();
        heading.setPadding(dp(14), 0, dp(14), dp(5));
        LinearLayout caption = row();
        caption.setGravity(Gravity.CENTER_VERTICAL);
        TextView date = text(format(note.created, "yyyy年M月d日  EEEE"), 14, MUTED, false);
        caption.addView(date, new LinearLayout.LayoutParams(0, WRAP, 1));
        DocumentPane pane = new DocumentPane(this, "写下此刻的心事", note.body,
                Journal.MAX_BODY, "暂无正文", DocumentPane.Mode.RICH);
        TextView details = button("记录详情 ▸", false, () -> {});
        details.setOnClickListener(v -> details.setText(pane.toggleDetails() ? "记录详情 ▾" : "记录详情 ▸"));
        caption.addView(details);
        heading.addView(caption);
        EditText title = field("标题", note.title, true, Journal.MAX_TITLE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        addSpaced(heading, title, 4);
        main.addView(heading);
        recordColumns = column();
        main.addView(recordColumns, new LinearLayout.LayoutParams(MATCH, 0, 1));
        recordColumns.addView(pane, new LinearLayout.LayoutParams(MATCH, 0, 1));
        attachDocument(pane);

        LinearLayout form = scroll(recordColumns);
        recordDetails = (View) form.getParent();
        form.setBackgroundColor(0xffecefe6);
        pane.hideWithTools(top, heading);
        pane.setDetails(recordDetails);
        layoutRecordColumns();

        section(form, "情绪");
        final HorizontalScrollView[] moods = new HorizontalScrollView[1];
        Choice chooseMood = value -> {
            note.mood = value;
            markDirty();
            fillMoods((LinearLayout) moods[0].getChildAt(0), value, false, moodClick(moods, note));
        };
        moods[0] = moodStrip(note.mood, false, chooseMood);
        form.addView(moods[0]);

        addSongEditor(form, note);

        section(form, "照片");
        LinearLayout photoArea = column();
        form.addView(photoArea);
        renderPhotoArea(photoArea, note);
        photoArea.setTag("editor-photo");

        LinearLayout actions = row();
        actions.addView(button("复制正文", false, () -> afterLatest(() -> {
            if (note.body.isEmpty()) { toast("这条记录还没有正文。"); return; }
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData copy = ClipData.newPlainText("心事卷轴", note.body);
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                android.os.PersistableBundle extras = new android.os.PersistableBundle();
                extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
                copy.getDescription().setExtras(extras);
            }
            clipboard.setPrimaryClip(copy);
            if (android.os.Build.VERSION.SDK_INT < 33) toast("已复制正文");
        })));
        actions.addView(button("移入回收站", false, () -> afterLatest(() -> confirmTrash(note))));
        addSpaced(form, actions, 12);

        watch(title, value -> { note.title = value; markDirty(); });
        watch(pane.editor, value -> { note.body = value; markDirty(); });
    }

    private void layoutRecordColumns() {
        boolean wide = getResources().getConfiguration().screenWidthDp >= 680;
        recordColumns.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        document.setLayoutParams(wide ? new LinearLayout.LayoutParams(0, MATCH, 1)
                : new LinearLayout.LayoutParams(MATCH, 0, 1));
        recordDetails.setLayoutParams(wide ? new LinearLayout.LayoutParams(dp(300), MATCH)
                : new LinearLayout.LayoutParams(MATCH, 0, 1));
    }

    private void addSongEditor(LinearLayout form, Journal.Note note) {
        EditText song = field("歌名或歌名 · 歌手", note.song, true, Journal.MAX_SONG);
        TextView heading = button("关联歌曲", false, () -> {});
        heading.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setOnClickListener(v -> {
            songExpanded = !songExpanded;
            if (!songExpanded && song.hasFocus()) {
                hideKeyboard();
                root.requestFocus();
            }
            updateSongDisclosure(heading, song, note.song);
        });
        updateSongDisclosure(heading, song, note.song);
        addSpaced(form, heading, 14);
        addSpaced(form, song, 5);
        watch(song, value -> {
            note.song = value;
            updateSongDisclosure(heading, song, value);
            markDirty();
        });
    }

    private void updateSongDisclosure(TextView heading, EditText editor, String value) {
        String summary = value.trim();
        heading.setText((songExpanded ? "▾ 关联歌曲" : "▸ 关联歌曲")
                + (summary.isEmpty() ? "" : "  ·  " + summary));
        heading.setContentDescription("关联歌曲，" + (songExpanded ? "已展开" : "已折叠")
                + (summary.isEmpty() ? "" : "，" + summary));
        editor.setVisibility(songExpanded ? View.VISIBLE : View.GONE);
    }

    private Choice moodClick(HorizontalScrollView[] moods, Journal.Note note) {
        return value -> {
            note.mood = value;
            markDirty();
            fillMoods((LinearLayout) moods[0].getChildAt(0), value, false, moodClick(moods, note));
        };
    }

    private void renderPhotoArea(LinearLayout box, Journal.Note note) {
        box.removeAllViews();
        if (note.photo != null) {
            ImageView image = preview(note.photo);
            image.setContentDescription("已添加的照片");
            box.addView(image, new LinearLayout.LayoutParams(MATCH, dp(185)));
        }
        LinearLayout buttons = row();
        buttons.addView(button(note.photo == null ? "添加照片" : "更换照片", false, () ->
                picker(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*"), PHOTO)));
        if (note.photo != null) buttons.addView(button("移除照片", false, () -> {
            note.photo = null;
            markDirty();
            renderPhotoArea(box, note);
        }));
        box.addView(buttons);
    }

    private void markDirty() {
        dirty = true;
        saveStatus.setText("正在保存…");
        handler.removeCallbacks(deferredSave);
        handler.postDelayed(deferredSave, 420);
    }

    private boolean flush() {
        if (writing != null && !writing.flush()) return false;
        handler.removeCallbacks(deferredSave);
        if (active == null || !dirty) return true;
        if (!persisted && active.empty()) {
            dirty = false;
            if (saveStatus != null) saveStatus.setText("新记录");
            return true;
        }
        try {
            data.save(active);
            persisted = true;
            dirty = false;
            if (saveStatus != null) saveStatus.setText("已保存");
            return true;
        } catch (RuntimeException e) {
            if (saveStatus != null) saveStatus.setText("保存失败");
            return false;
        }
    }

    private void leaveEditor() {
        afterLatest(() -> {
            if (!flush()) { toast("保存失败。请检查设备的可用空间。"); return; }
            hideKeyboard();
            show(editorReturn);
        });
    }

    private void confirmTrash(Journal.Note note) {
        if (!persisted && note.empty()) { leaveEditor(); return; }
        new AlertDialog.Builder(this).setTitle("移入回收站？")
                .setMessage("稍后可在「我的 → 回收站」里恢复这条记录。")
                .setNegativeButton("取消", null).setPositiveButton("移入回收站", (d, w) -> {
                    if (!flush()) { toast("无法保存，未移动记录。"); return; }
                    try {
                        if (persisted) data.changeState(note, Journal.TRASH);
                        show(editorReturn);
                    } catch (RuntimeException e) {
                        note.state = Journal.LIVE;
                        toast("操作失败，请重试。");
                    }
                }).show();
    }

    void applyTypography(TextView value) {
        if (typography == null) return;
        value.setTypeface(typography.typeface());
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, typography.size());
    }

    MarkdownPreview markdownPreview(String text, String empty) {
        return new MarkdownPreview(this, text, empty, typography);
    }

    RichMarkdown richMarkdown(boolean editing, String text, String empty, int max, Choice onChange,
                              Runnable fallback) {
        return new RichMarkdown(this, editing, text, empty, max, typography, onChange, fallback);
    }

    void afterLatest(Runnable action) {
        if (document == null) action.run();
        else document.afterLatest(action);
    }

    void attachDocument(DocumentPane pane) {
        document = pane;
        documentSystemUi = getWindow().getDecorView().getSystemUiVisibility();
    }

    private void detachDocument() {
        if (document == null) return;
        document.close();
        setDocumentFullscreen(false);
        document = null;
    }

    void clearDocumentFocus() {
        hideKeyboard();
        if (root != null) root.requestFocus();
    }

    void setDocumentFullscreen(boolean enabled) {
        View decor = getWindow().getDecorView();
        // Keep adjustResize active for editing in immersive mode.
        int immersive = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        decor.setSystemUiVisibility(enabled ? documentSystemUi | immersive : documentSystemUi);
    }

    private void typographyDialog() {
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(7), dp(22), dp(10));
        android.widget.RadioGroup choices = new android.widget.RadioGroup(this);
        for (int index = 0; index < Typography.STYLES.length; index++) {
            android.widget.RadioButton option = new android.widget.RadioButton(this);
            option.setId(7000 + index);
            boolean custom = index == 3;
            option.setText(custom && typography.hasFont() ? typography.importedName() : Typography.STYLES[index]);
            option.setEnabled(!custom || typography.hasFont());
            choices.addView(option);
        }
        choices.check(7000 + typography.style());
        fields.addView(choices);
        TextView value = text("", 14, JADE, true);
        addSpaced(fields, value, 7);
        android.widget.SeekBar size = new android.widget.SeekBar(this);
        size.setMax(Typography.MAX_SIZE - Typography.MIN_SIZE);
        size.setProgress(typography.size() - Typography.MIN_SIZE);
        size.setContentDescription("字号");
        fields.addView(size);
        TextView sample = text("在这里写下你的故事。\nThe quiet page awaits.", 17, INK, false);
        sample.setLineSpacing(dp(4), 1.14f);
        addSpaced(fields, sample, 5);
        Runnable update = () -> {
            int font = choices.getCheckedRadioButtonId() - 7000;
            int points = size.getProgress() + Typography.MIN_SIZE;
            value.setText("字号  " + points + " sp");
            sample.setTypeface(typography.typefaceFor(font));
            sample.setTextSize(TypedValue.COMPLEX_UNIT_SP, points);
        };
        update.run();
        choices.setOnCheckedChangeListener((group, checked) -> update.run());
        size.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar bar, int progress, boolean fromUser) { update.run(); }
            @Override public void onStartTrackingTouch(android.widget.SeekBar bar) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar bar) {}
        });
        ScrollView scroller = new ScrollView(this);
        scroller.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("字体与排版").setView(scroller)
                .setNegativeButton("取消", null)
                .setNeutralButton("导入字体", (d, w) -> picker(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), FONT))
                .setPositiveButton("应用", (d, w) -> {
                    int selected = choices.getCheckedRadioButtonId() - 7000;
                    int points = size.getProgress() + Typography.MIN_SIZE;
                    work("保存排版", () -> { typography.change(selected, points); return "排版已更新"; }, this::toast);
                }).create();
        dialog.show();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }

    void importManuscript() {
        picker(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), WRITING_IMPORT);
    }

    void exportManuscript(String title, List<Journal.Note> chapters, boolean whole) {
        if (chapters.isEmpty()) { toast("请先为作品添加至少一章"); return; }
        WritingExport manuscript = new WritingExport(title, chapters, whole);
        WritingExport.Format[] formats = WritingExport.Format.values();
        String[] labels = new String[formats.length];
        for (int i = 0; i < labels.length; i++) labels[i] = formats[i].label;
        int[] selected = {(whole ? WritingExport.Format.EPUB : WritingExport.Format.MARKDOWN).ordinal()};
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(whole ? "导出整部作品" : "导出本章")
                .setSingleChoiceItems(labels, selected[0], (d, which) -> selected[0] = which)
                .setNegativeButton("取消", null).setPositiveButton("选择保存位置", (d, which) -> {
                    WritingExport.Format format = formats[selected[0]];
                    pendingManuscript = manuscript;
                    pendingWritingFormat = format;
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(format.mime);
                    intent.putExtra(Intent.EXTRA_TITLE, manuscript.fileName(format));
                    picker(intent, WRITING_EXPORT);
                }).create();
        dialog.show();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }

    private String documentName(Uri uri, String fallback) {
        try (android.database.Cursor cursor = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        } catch (RuntimeException ignored) {}
        return fallback;
    }

    private void exportBackup() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream");
        intent.putExtra(Intent.EXTRA_TITLE, "心事卷轴-" + format(System.currentTimeMillis(), "yyyyMMdd-HHmm") + ".emov");
        picker(intent, EXPORT);
    }

    private void importBackup() {
        picker(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), IMPORT);
    }

    private void picker(Intent intent, int request) {
        try { startActivityForResult(intent.addCategory(Intent.CATEGORY_OPENABLE), request); }
        catch (android.content.ActivityNotFoundException e) { toast("设备没有可用的文件选择器。"); }
    }

    @Override protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        WritingExport manuscript = request == WRITING_EXPORT ? pendingManuscript : null;
        WritingExport.Format format = request == WRITING_EXPORT ? pendingWritingFormat : null;
        if (request == WRITING_EXPORT) {
            pendingManuscript = null;
            pendingWritingFormat = null;
        }
        if (session == null || result != RESULT_OK || intent == null || intent.getData() == null) return;
        Uri uri = intent.getData();
        if (request == SYNC_FOLDER || request == SYNC_BACKUP) {
            saveSyncFolder(request, intent);
        } else if (request == FONT) {
            work("导入字体", () -> {
                String name = documentName(uri, "自定义字体");
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    typography.importFont(name, Transfers.read(in, Typography.MAX_FONT));
                }
                return "字体已导入";
            }, notice -> { show("settings"); toast(notice); typographyDialog(); });
        } else if (request == WRITING_IMPORT && "workspace".equals(page)) {
            work("读取文稿", () -> {
                byte[] bytes;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    bytes = Transfers.read(in, Journal.MAX_CHAPTER * 4 + 3);
                }
                String content = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                if (!content.isEmpty() && content.charAt(0) == 0xfeff) content = content.substring(1);
                if (content.length() > Journal.MAX_CHAPTER || content.indexOf((char) 0) >= 0)
                    throw new java.io.IOException("请使用 UTF-8 Markdown 或纯文本，单章最长 180000 字符");
                String name = documentName(uri, "导入文稿").replaceFirst("(?i)\\.(md|markdown|txt)$", "").trim();
                if (name.isEmpty()) name = "导入文稿";
                if (name.length() > Journal.MAX_TITLE) name = name.substring(0, Journal.MAX_TITLE);
                return new String[]{name, content};
            }, loaded -> writing.addChapter(loaded[0], loaded[1]));
        } else if (request == WRITING_EXPORT && manuscript != null && format != null) {
            work("导出文稿", () -> {
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new java.io.IOException("无法创建文稿文件");
                    manuscript.write(getApplicationContext(), format, out);
                } catch (Exception problem) {
                    try { android.provider.DocumentsContract.deleteDocument(getContentResolver(), uri); }
                    catch (Exception cleanup) { problem.addSuppressed(cleanup); }
                    throw problem;
                }
                return "文稿已导出";
            }, this::toast);
        } else if (request == PHOTO && active != null) {
            Journal.Note note = active;
            work("读取照片", () -> Transfers.photo(getContentResolver(), uri), content -> {
                if (active == null || !active.id.equals(note.id)) return;
                active.photo = content;
                markDirty();
                LinearLayout box = root.findViewWithTag("editor-photo");
                if (box != null) renderPhotoArea(box, active);
            });
        } else if (request == EXPORT) {
            backupPassword("设置备份密码", "恢复时需输入同一个密码。请单独保管。", true, password ->
                    work("导出备份", () -> {
                        try {
                            byte[] bytes = encryptedSnapshot(password);
                            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                                if (out == null) throw new java.io.IOException("无法创建文件");
                                out.write(bytes);
                            }
                            return "加密备份已导出";
                        } finally { java.util.Arrays.fill(password, (char) 0); }
                    }, this::toast));
        } else if (request == IMPORT) {
            new AlertDialog.Builder(this).setTitle("合并备份？")
                    .setMessage("将文件内容合并到当前账号，保留较新的记录。")
                    .setNegativeButton("取消", null).setPositiveButton("合并", (dialog, which) ->
                    work("读取备份", () -> {
                        try (InputStream in = getContentResolver().openInputStream(uri)) {
                            return Transfers.read(in, Journal.MAX_BACKUP + 64);
                        }
                    }, this::importContents)).show();
        }
    }

    private void importContents(byte[] content) {
        if (VaultCrypto.isBackup(content)) {
            backupPassword("输入备份密码", "使用导出时为此文件设置的密码。", false, password ->
                    work("解密并恢复", () -> {
                        byte[] plaintext = null;
                        try {
                            plaintext = VaultCrypto.openBackup(password, content);
                            return data.merge(Journal.parse(new String(plaintext, StandardCharsets.UTF_8)));
                        } finally {
                            java.util.Arrays.fill(password, (char) 0);
                            if (plaintext != null) java.util.Arrays.fill(plaintext, (byte) 0);
                        }
                    }, this::restoreFinished));
            return;
        }
        work("恢复旧备份", () -> {
            try {
                if (content.length > Journal.MAX_BACKUP) throw new java.io.IOException("备份文件超过 32 MB");
                return data.merge(LegacyBackup.isZip(content)
                        ? LegacyBackup.read(getApplicationContext(), content)
                        : Journal.parse(new String(content, StandardCharsets.UTF_8)));
            } finally { java.util.Arrays.fill(content, (byte) 0); }
        }, this::restoreFinished);
    }

    private void restoreFinished(int count) { show("settings"); toast("已更新 " + count + " 条记录"); }

    private void backupPassword(String title, String detail, boolean confirm, Finished<char[]> submit) {
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(8), dp(22), dp(12));
        fields.addView(text(detail, 14, MUTED, false));
        EditText input = secretField("备份密码", LocalAccount.MAX_PASSWORD);
        addSpaced(fields, input, 6);
        EditText check = confirm ? secretField("再次输入备份密码", LocalAccount.MAX_PASSWORD) : null;
        if (check != null) addSpaced(fields, check, 6);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(fields)
                .setNegativeButton("取消", null).setPositiveButton("继续", null).create();
        dialog.setOnShowListener(evt -> {
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (input.length() < (confirm ? 12 : 1)) {
                    input.setError(confirm ? "密码至少需要 12 位" : "请输入备份密码");
                    return;
                }
                if (check != null && !TextUtils.equals(input.getText(), check.getText())) {
                    check.setError("两次密码不一致");
                    return;
                }
                char[] secret = takeSecret(input);
                if (check != null) check.getText().clear();
                dialog.dismiss();
                submit.accept(secret);
            });
        });
        dialog.show();
    }

    private byte[] encryptedSnapshot(char[] password) throws Exception {
        byte[] plaintext = data.snapshot().getBytes(StandardCharsets.UTF_8);
        try { return VaultCrypto.backup(password, plaintext); }
        finally { java.util.Arrays.fill(plaintext, (byte) 0); }
    }

    private static String syncName(String provider) {
        switch (provider) {
            case "dav": return "WebDAV";
            case "onedrive": return "OneDrive";
            case "google": return "Google 云盘";
            default: return "其他同步目录";
        }
    }

    private boolean syncAvailable() {
        if (cloudSync != null) return true;
        notice("无法打开同步设置", "请重新登录后重试。");
        return false;
    }

    private String backupLocation() {
        Uri folder = cloudSync.backupFolder();
        return folder == null ? "尚未设置" : CloudSync.describe(folder);
    }

    private void backupDirectory() {
        if (!syncAvailable()) return;
        new AlertDialog.Builder(this).setTitle("设置下载前的本机备份目录")
                .setMessage("当前目录：" + backupLocation() + "\n请选择设备存储中的目录，用于保存下载前的加密备份。")
                .setNegativeButton("稍后", null)
                .setPositiveButton("选择本机目录", (dialog, which) -> folderPicker(SYNC_BACKUP)).show();
    }

    private void folderPicker(int request) {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        boolean backup = request == SYNC_BACKUP;
        if (backup) pick.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            String saved = backup ? "" : cloudSync.connection("other").optString("folder");
            Uri previous = backup ? cloudSync.backupFolder() : saved.isEmpty() ? null : Uri.parse(saved);
            Uri initial = previous == null
                    ? android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents")
                    : android.provider.DocumentsContract.buildDocumentUriUsingTree(previous, CloudSync.describe(previous));
            pick.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, initial);
        }
        try { startActivityForResult(pick, request); }
        catch (android.content.ActivityNotFoundException error) { notice("目录设置失败", "设备没有可用的目录选择器。"); }
    }

    private void saveSyncFolder(int request, Intent intent) {
        if (!syncAvailable()) return;
        boolean backup = request == SYNC_BACKUP;
        Uri uri = intent.getData();
        Uri syncFolder = Uri.parse(cloudSync.connection("other").optString("folder"));
        int required = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            if (backup && !"com.android.externalstorage.documents".equals(uri.getAuthority())
                    && !"com.android.providers.downloads.documents".equals(uri.getAuthority()))
                throw new java.io.IOException("请选择设备存储中的本机目录。");
            if (CloudSync.sameFolder(uri, backup ? syncFolder : cloudSync.backupFolder()))
                throw new java.io.IOException("请选择两个不同的目录来保存本机备份和同步快照。");
            if ((intent.getFlags() & required) != required) throw new java.io.IOException("选中的目录不可写。");
            getContentResolver().takePersistableUriPermission(uri, required);
            if (backup) cloudSync.setBackupFolder(uri);
            else cloudSync.configure("other", new org.json.JSONObject().put("folder", uri.toString()));
            notice("目录已保存", CloudSync.describe(uri));
        } catch (Exception error) { notice("目录设置失败", CloudSync.message(error)); }
    }

    private void syncPanel(String provider) {
        if (!syncAvailable()) return;
        org.json.JSONObject config = cloudSync.connection(provider);
        boolean dav = "dav".equals(provider), folder = "other".equals(provider);
        boolean ready = config.has(dav ? "address" : folder ? "folder" : "refreshToken");
        String connection = ready ? "已连接" : "请先设置连接";
        if (ready && dav) connection += " · " + config.optString("address");
        if (ready && folder) connection += " · " + CloudSync.describe(Uri.parse(config.optString("folder")));
        LinearLayout fields = column();
        fields.setPadding(dp(16), 0, dp(16), dp(8));
        fields.addView(text(connection + "\n本机备份目录：" + backupLocation(), 14, MUTED, false));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(syncName(provider) + "同步")
                .setView(scroll).setNegativeButton("关闭", null).create();
        action(fields, dav ? "连接设置" : folder ? "选择同步目录" : "浏览器登录", null, () -> {
            dialog.dismiss();
            if (dav) davDialog(config);
            else if (folder) folderPicker(SYNC_FOLDER);
            else cloudLogin(provider, config);
        });
        action(fields, "本机备份目录", null, () -> { dialog.dismiss(); backupDirectory(); });
        if (ready) {
            action(fields, "上传", null, () -> { dialog.dismiss(); transferSync(provider, true); });
            action(fields, "下载", null, () -> { dialog.dismiss(); transferSync(provider, false); });
            if (!dav && !folder) action(fields, "断开连接", null, () -> {
                dialog.dismiss();
                try {
                    cloudSync.configure(provider, new org.json.JSONObject().put("clientId", config.optString("clientId")));
                    syncPanel(provider);
                } catch (Exception error) { notice("断开连接失败", CloudSync.message(error)); }
            });
        }
        dialog.show();
    }

    private void notice(String title, String message) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("关闭", null).show();
    }

    private void syncForm(String title, String detail, String confirm, Runnable submit, EditText... inputs) {
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(8), dp(22), dp(12));
        fields.addView(text(detail, 14, MUTED, false));
        for (EditText input : inputs) addSpaced(fields, input, 8);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton(confirm, (d, w) -> submit.run()).create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private void davDialog(org.json.JSONObject config) {
        EditText address = field("HTTPS 目录地址", config.optString("address"), true, 1000);
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        EditText user = field("WebDAV 用户名（可选）", config.optString("user"), true, 240);
        EditText secret = secretField("WebDAV 密码（留空沿用原连接密码）", 240);
        syncForm("WebDAV 连接设置", "下载前的本机备份目录：" + backupLocation(), "测试并保存", () -> {
            String password = secret.getText().toString();
            secret.getText().clear();
            String url = address.getText().toString().trim(), name = user.getText().toString().trim();
            work("测试连接", () -> cloudSync.configureDav(url, name, password),
                    detail -> notice("WebDAV 连接已保存", detail),
                    error -> notice("WebDAV 连接失败", CloudSync.message(error)));
        }, address, user, secret);
    }

    private void cloudLogin(String provider, org.json.JSONObject config) {
        if (cloudSync.backupFolder() == null) { backupDirectory(); return; }
        EditText client = field("OAuth 客户端 ID", config.optString("clientId"), true, 240);
        EditText secret = "google".equals(provider) ? secretField("OAuth 客户端密钥", 240) : null;
        String name = syncName(provider);
        syncForm(name + "登录", "浏览器登录后会保存授权。\n下载前的本机备份目录：" + backupLocation(), "获取登录验证码", () -> {
            String id = client.getText().toString().trim();
            String key = secret == null ? "" : secret.getText().toString().trim();
            if (secret != null) secret.getText().clear();
            final CloudDrive drive;
            try { drive = new CloudDrive(provider, id, key); }
            catch (Exception error) { notice(name + "登录失败", CloudSync.message(error)); return; }
            work("获取登录验证码", drive::start, flow -> authorizeCloud(provider, id, key, drive, flow),
                    error -> notice(name + "登录失败", CloudSync.message(error)));
        }, secret == null ? new EditText[]{client} : new EditText[]{client, secret});
    }

    private void authorizeCloud(String provider, String id, String key, CloudDrive drive, CloudDrive.Authorization flow) {
        String name = syncName(provider);
        VaultAccounts.Open account = session;
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(name + "浏览器授权")
                .setMessage("在 " + flow.website + " 输入验证码 " + flow.code + " 并确认授权。")
                .setPositiveButton("打开登录网页", null).setNegativeButton("取消", null).create();
        dialog.show();
        Runnable open = () -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, flow.website)); }
            catch (android.content.ActivityNotFoundException error) {
                dialog.dismiss();
                notice(name + "登录失败", "设备没有可用的浏览器。");
            }
        };
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> open.run());
        open.run();
        Runnable poll = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing() || account != session || isDestroyed() || isFinishing()) return;
                jobs.execute(() -> {
                    try {
                        org.json.JSONObject result = drive.poll(flow);
                        runOnUiThread(() -> {
                            if (!dialog.isShowing() || account != session || isDestroyed() || isFinishing()) return;
                            if (result == null) { handler.postDelayed(this, flow.interval); return; }
                            dialog.dismiss();
                            try {
                                cloudSync.configure(provider, new org.json.JSONObject().put("clientId", id)
                                        .put("clientSecret", key).put("refreshToken", result.getString("refresh_token")));
                                notice(name + "已登录", "云端授权已保存。");
                            } catch (Exception error) { notice(name + "登录失败", CloudSync.message(error)); }
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> {
                            if (!dialog.isShowing() || account != session || isDestroyed() || isFinishing()) return;
                            dialog.dismiss();
                            notice(name + "登录失败", CloudSync.message(error));
                        });
                    }
                });
            }
        };
        dialog.setOnDismissListener(d -> handler.removeCallbacks(poll));
        if (dialog.isShowing()) handler.postDelayed(poll, flow.interval);
    }

    private void transferSync(String provider, boolean upload) {
        if (!upload && cloudSync.backupFolder() == null) { backupDirectory(); return; }
        String action = upload ? "上传" : "下载";
        String detail = upload ? ("other".equals(provider) ? "在同步目录创建本机加密快照。" :
                "将本机加密快照设为云端当前备份。") :
                "先在 " + backupLocation() + " 保存本机加密备份，再合并云端记录。备份使用本次输入的密码。";
        backupPassword(syncName(provider) + action, detail, false, password -> {
            if (password.length < 12 || !flush() || (writing != null && !writing.flush())) {
                boolean tooShort = password.length < 12;
                java.util.Arrays.fill(password, (char) 0);
                notice(action + "失败", tooShort ? "同步加密密码至少需要 12 字符。" : "请先保存本机记录。");
                return;
            }
            work(action, () -> {
                try { return cloudSync.transfer(provider, upload, password); }
                finally { java.util.Arrays.fill(password, (char) 0); }
            }, result -> {
                show("settings");
                notice(action + "完成", result);
            }, error -> notice(action + "失败", CloudSync.message(error)));
        });
    }



    private interface Job<T> { T run() throws Exception; }
    private interface Finished<T> { void accept(T value); }
    interface Choice { void choose(String value); }

    private <T> void work(String name, Job<T> job, Finished<T> done) {
        work(name, job, done, error -> toast(name + "失败。 " + CloudSync.message(error)));
    }

    private <T> void work(String name, Job<T> job, Finished<T> done, Finished<Exception> failure) {
        ProgressDialog progress = new ProgressDialog(this);
        progress.setMessage(name + "…");
        progress.setCancelable(false);
        progress.show();
        jobs.execute(() -> {
            try {
                T value = job.run();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        if (value instanceof VaultAccounts.Open) ((VaultAccounts.Open) value).close();
                        return;
                    }
                    progress.dismiss();
                    done.accept(value);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.dismiss();
                    failure.accept(e);
                });
            }
        });
    }


    private HorizontalScrollView moodStrip(String selected, Choice choice) {
        return moodStrip(selected, true, choice);
    }

    private HorizontalScrollView moodStrip(String selected, boolean forFilter, Choice choice) {
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setClipToPadding(false);
        if (forFilter) strip.setPadding(dp(22), dp(3), dp(22), dp(5));
        LinearLayout items = row();
        strip.addView(items, new HorizontalScrollView.LayoutParams(WRAP, WRAP));
        fillMoods(items, selected, forFilter, choice);
        return strip;
    }

    private void fillMoods(LinearLayout row, String selected, boolean forFilter, Choice callback) {
        row.removeAllViews();
        for (String mood : Journal.MOODS) {
            String caption = mood.isEmpty() ? (forFilter ? "全部" : "无") : mood;
            TextView item = button(caption, selected.equals(mood), () -> callback.choose(mood));
            item.setSelected(selected.equals(mood));
            item.setContentDescription((forFilter ? "筛选情绪：" : "情绪：") + caption);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
            lp.rightMargin = dp(6);
            row.addView(item, lp);
        }
    }

    void action(LinearLayout parent, String title, String detail, Runnable open) {
        LinearLayout card = column();
        card.setPadding(dp(16), dp(13), dp(16), dp(13));
        card.setBackground(ripple(WHITE, 15));
        card.setOnClickListener(v -> open.run());
        card.addView(text(title, 17, INK, true));
        if (detail != null) card.addView(text(detail, 14, MUTED, false));
        addSpaced(parent, card, 7);
    }

    void section(LinearLayout parent, String title) {
        TextView text = text(title, 14, JADE, true);
        text.setPadding(dp(1), dp(14), 0, dp(3));
        parent.addView(text);
    }

    void empty(LinearLayout parent, String title, String detail) {
        LinearLayout card = column();
        card.setPadding(dp(19), dp(22), dp(19), dp(22));
        card.setBackground(shape(WHITE, 17, LINE));
        card.addView(text(title, 21, INK, true));
        if (detail != null) {
            TextView subtitle = text(detail, 15, MUTED, false);
            subtitle.setPadding(0, dp(6), 0, 0);
            card.addView(subtitle);
        }
        addSpaced(parent, card, 15);
    }

    private ImageView preview(byte[] photo) {
        ImageView view = new ImageView(this);
        view.setBackground(shape(LINE, 12, 0));
        view.setClipToOutline(true);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(photo, 0, photo.length, options);
        if (options.outWidth > 0 && options.outHeight > 0) {
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 700)
                options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            view.setImageBitmap(BitmapFactory.decodeByteArray(photo, 0, photo.length, options));
        }
        return view;
    }

    LinearLayout scroll(LinearLayout parent) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout content = column();
        content.setPadding(dp(22), 0, dp(22), dp(24));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH, WRAP));
        parent.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        return content;
    }

    void addSpaced(LinearLayout parent, View view, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.topMargin = dp(gap);
        parent.addView(view, lp);
    }

    LinearLayout row() {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.HORIZONTAL);
        return result;
    }

    LinearLayout column() {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    TextView text(String value, int size, int color, boolean bold) {
        TextView result = new TextView(this);
        result.setText(value);
        result.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        result.setTextColor(color);
        if (bold) result.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return result;
    }

    TextView button(String caption, boolean primary, Runnable action) {
        TextView item = text(caption, 14, primary ? Color.WHITE : INK, true);
        item.setGravity(Gravity.CENTER);
        item.setMinHeight(dp(48));
        item.setPadding(dp(12), dp(4), dp(12), dp(4));
        item.setBackground(ripple(primary ? JADE : 0xffe8e9df, 13));
        item.setOnClickListener(v -> action.run());
        item.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        return item;
    }

    EditText field(String hint, String value, boolean singleLine, int max) {
        EditText entry = new EditText(this);
        entry.setSingleLine(singleLine);
        entry.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                (singleLine ? 0 : android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                        android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));
        entry.setMinHeight(dp(48));
        entry.setPadding(dp(13), dp(10), dp(13), dp(10));
        entry.setBackground(shape(WHITE, 13, LINE));
        entry.setTextColor(INK);
        entry.setHintTextColor(MUTED);
        entry.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        entry.setHint(hint);
        entry.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        entry.setText(value);
        return entry;
    }

    void watch(EditText field, Choice listener) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                listener.choose(text.toString());
            }
            @Override public void afterTextChanged(Editable text) {}
        });
    }

    private GradientDrawable shape(int background, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(background);
        drawable.setCornerRadius(dp(radius));
        if (stroke != 0) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private RippleDrawable ripple(int background, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x282c6656), shape(background, radius, 0), null);
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String format(long time, String pattern) {
        return new SimpleDateFormat(pattern, Locale.CHINA).format(new java.util.Date(time));
    }

    void hideKeyboard() {
        if (root != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(root.getWindowToken(), 0);
    }

    void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
}

