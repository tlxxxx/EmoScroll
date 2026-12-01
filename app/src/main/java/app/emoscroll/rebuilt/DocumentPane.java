package app.emoscroll.rebuilt;

import android.app.AlertDialog;
import android.graphics.Rect;
import android.text.Editable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class DocumentPane extends LinearLayout {
    enum Mode {
        RICH("即时渲染"), SOURCE("源码编辑"), PREVIEW("Markdown 预览");

        final String label;
        Mode(String label) { this.label = label; }
    }

    private final MainActivity host;
    private final FrameLayout page;
    final EditText editor;
    private final TextView modeButton, toolsButton;
    private final HorizontalScrollView toolbar;
    private final TextView exit;
    private final String emptyPreview, editorHint;
    private final int maximum;
    private final List<View> chrome = new ArrayList<>();
    private final Rect visibleFrame = new Rect();
    private final ViewTreeObserver.OnGlobalLayoutListener keyboardObserver = this::updateChrome;
    private MarkdownPreview reading;
    private RichMarkdown rich;
    private Mode mode;
    private View details, formatToolbar;
    private int viewportHeight;
    private Runnable modeChanged;
    private boolean compact, fullscreen, detailsOpen, changingMode;
    private boolean toolsVisible = true;

    DocumentPane(MainActivity host, String hint, String body, int max, String emptyPreview,
                 Mode initialMode) {
        super(host);
        this.host = host;
        this.emptyPreview = emptyPreview;
        this.editorHint = hint;
        this.maximum = max;
        setOrientation(VERTICAL);
        editor = host.field(hint, body, false, max);

        LinearLayout actions = host.row();
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(host.dp(12), host.dp(4), host.dp(12), host.dp(4));
        modeButton = host.button("", false, this::chooseMode);
        actions.addView(modeButton);
        actions.addView(host.button("语法提示", false, () -> MarkdownSyntax.show(host, this::insertExample)));
        toolsButton = host.button("隐藏工具", false, () -> {
            if (!toolsVisible) {
                compact = false;
                host.clearDocumentFocus();
            } else {
                compact = true;
                if (!editingFocused()) host.clearDocumentFocus();
            }
            updateChrome();
        });
        actions.addView(toolsButton);
        actions.addView(host.button("正文全屏", false, () -> setFullscreen(true)));
        toolbar = new HorizontalScrollView(host);
        toolbar.setHorizontalScrollBarEnabled(false);
        toolbar.addView(actions);
        addView(toolbar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        exit = host.button("退出全屏", false, this::exitFullscreen);
        LayoutParams exitLayout = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        exitLayout.gravity = Gravity.END;
        exitLayout.setMargins(0, host.dp(4), host.dp(8), host.dp(4));
        exit.setVisibility(GONE);
        addView(exit, exitLayout);

        page = new FrameLayout(host);
        addView(page, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setHorizontallyScrolling(false);
        editor.setVerticalScrollBarEnabled(true);
        int imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN;
        if (Build.VERSION.SDK_INT >= 26) imeOptions |= EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        editor.setImeOptions(imeOptions);
        editor.setLineSpacing(host.dp(5), 1.16f);
        editor.setPadding(host.dp(16), host.dp(14), host.dp(16), host.dp(18));
        host.applyTypography(editor);
        page.addView(editor, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        editor.setOnFocusChangeListener((view, focused) -> updateChrome());
        displayMode(initialMode);
        updateMargins();
    }

    void hideWithTools(View... views) {
        Collections.addAll(chrome, views);
        updateChrome();
    }

    void setDetails(View view) {
        details = view;
        updateChrome();
    }

    boolean toggleDetails() {
        detailsOpen = !detailsOpen;
        if (!detailsOpen) host.clearDocumentFocus();
        updateChrome();
        return detailsOpen;
    }

    void setFormatToolbar(View toolbar) {
        formatToolbar = toolbar;
        addView(toolbar, indexOfChild(page), new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        updateChrome();
    }

    void onModeChanged(Runnable action) { modeChanged = action; }


    Mode mode() { return mode; }

    private void chooseMode() {
        Mode[] options = Mode.values();
        String[] labels = new String[options.length];
        for (int index = 0; index < options.length; index++) labels[index] = options[index].label;
        AlertDialog dialog = new AlertDialog.Builder(host).setTitle("Markdown")
                .setSingleChoiceItems(labels, mode.ordinal(), (current, index) -> {
                    current.dismiss();
                    changeMode(options[index], null);
                }).setNegativeButton("关闭", null).create();
        dialog.show();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }

    void showSource(Runnable after) { changeMode(Mode.SOURCE, after); }

    private void changeMode(Mode next, Runnable after) {
        if (changingMode) return;
        if (mode == next) {
            if (after != null) after.run();
            return;
        }
        changingMode = true;
        afterLatest(() -> {
            changingMode = false;
            host.clearDocumentFocus();
            displayMode(next);
            if (after != null) after.run();
        });
    }

    private void displayMode(Mode next) {
        disposePreview();
        mode = next;
        modeButton.setText(next.label + " ▾");
        editor.setVisibility(next == Mode.SOURCE ? VISIBLE : GONE);
        if (next != Mode.SOURCE) {
            boolean editing = next == Mode.RICH;
            rich = host.richMarkdown(editing, editor.getText().toString(), editing ? editorHint : emptyPreview,
                    maximum, value -> {
                        if (value.length() <= maximum && !value.contentEquals(editor.getText())) editor.setText(value);
                    }, this::onRichUnavailable);
            rich.setOnFocusChangeListener((view, focused) -> updateChrome());
            page.addView(rich, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        updateChrome();
        if (modeChanged != null) modeChanged.run();
    }

    private void onRichUnavailable() {
        disposePreview();
        if (mode == Mode.PREVIEW) {
            reading = host.markdownPreview(editor.getText().toString(), emptyPreview);
            page.addView(reading, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        } else {
            host.toast("即时渲染加载失败，已打开源码编辑。");
            displayMode(Mode.SOURCE);
        }
    }

    void afterLatest(Runnable action) {
        if (rich != null && mode == Mode.RICH) rich.afterLatest(action);
        else action.run();
    }

    private void insertExample(String snippet) {
        if (mode == Mode.PREVIEW) {
            changeMode(Mode.RICH, () -> insertExample(snippet));
        } else if (mode == Mode.RICH) {
            rich.insert("\n\n" + snippet + "\n\n");
        } else {
            Editable text = editor.getText();
            int start = editor.getSelectionStart(), end = editor.getSelectionEnd();
            int from = start < 0 ? text.length() : Math.min(start, end);
            int to = end < 0 ? text.length() : Math.max(start, end);
            String prefix = from == 0 ? "" : "\n\n";
            String insertion = prefix + snippet + "\n\n";
            if (text.length() - (to - from) + insertion.length() > maximum) {
                host.toast("已达到正文字符上限。");
                return;
            }
            text.replace(from, to, insertion);
            editor.requestFocus();
            editor.setSelection(from + insertion.length());
        }
    }

    boolean exitFullscreen() {
        if (!fullscreen) return false;
        compact = false;
        host.clearDocumentFocus();
        setFullscreen(false);
        return true;
    }

    private void setFullscreen(boolean next) {
        fullscreen = next;
        host.setDocumentFullscreen(next);
        toolbar.setVisibility(next ? GONE : VISIBLE);
        exit.setVisibility(next ? VISIBLE : GONE);
        updateMargins();
        updateChrome();
    }

    private void updateMargins() {
        int horizontal = fullscreen ? 0 : host.dp(14);
        LayoutParams layout = (LayoutParams) page.getLayoutParams();
        layout.setMargins(horizontal, 0, horizontal, fullscreen ? 0 : host.dp(8));
        page.setLayoutParams(layout);
    }

    private void updateChrome() {
        toolsVisible = !fullscreen && !compact && !(editingFocused() && imeVisible());
        int visibility = toolsVisible ? VISIBLE : GONE;
        for (View view : chrome) if (view != null) view.setVisibility(visibility);
        if (details != null) details.setVisibility(toolsVisible && detailsOpen ? VISIBLE : GONE);
        if (formatToolbar != null) formatToolbar.setVisibility(toolsVisible && mode == Mode.SOURCE ? VISIBLE : GONE);
        if (rich != null) rich.setToolbarVisible(!fullscreen && !compact && toolsVisible);
        String caption = toolsVisible ? "隐藏工具" : "显示工具";
        if (!caption.contentEquals(toolsButton.getText())) toolsButton.setText(caption);
    }

    private boolean editingFocused() {
        return mode == Mode.RICH ? rich != null && rich.hasFocus() : mode == Mode.SOURCE && editor.hasFocus();
    }

    void measureViewport(int height) {
        if (viewportHeight == height) return;
        viewportHeight = height;
        // Give the body space before a short window measures its fixed toolbars.
        updateChrome();
    }

    private boolean imeVisible() {
        WindowInsets insets = getRootWindowInsets();
        if (Build.VERSION.SDK_INT >= 30 && insets != null)
            return insets.isVisible(WindowInsets.Type.ime());
        if (insets != null && insets.getSystemWindowInsetBottom() - insets.getStableInsetBottom() > host.dp(72))
            return true;
        int fullHeight = getRootView().getHeight();
        if (viewportHeight > 0 && fullHeight - viewportHeight > host.dp(100)) return true;
        getWindowVisibleDisplayFrame(visibleFrame);
        return fullHeight - visibleFrame.height() > host.dp(100);
    }

    State state() {
        return new State(compact, fullscreen, editor.getSelectionStart(), editor.getSelectionEnd(),
                editor.getScrollY(), reading != null ? reading.getScrollY() : rich != null && mode == Mode.PREVIEW
                        ? rich.getScrollY() : 0, editor.hasFocus());
    }

    void restore(State state) {
        compact = state.compact;
        setFullscreen(state.fullscreen);
        if (state.start >= 0 && state.end >= 0)
            editor.setSelection(Math.min(state.start, editor.length()), Math.min(state.end, editor.length()));
        if (state.focused && mode == Mode.SOURCE) editor.requestFocus();
        editor.post(() -> {
            if (editor.getLayout() == null || !isAttachedToWindow()) return;
            int maximum = editor.getLayout().getHeight() + editor.getTotalPaddingTop()
                    + editor.getTotalPaddingBottom() - editor.getHeight();
            editor.scrollTo(0, Math.min(state.editScroll, Math.max(0, maximum)));
        });
        if (reading != null) reading.restoreScroll(state.previewScroll);
        if (rich != null && mode == Mode.PREVIEW) rich.restoreScroll(state.previewScroll);
    }

    static final class State {
        final boolean compact, fullscreen, focused;
        final int start, end, editScroll, previewScroll;

        State(boolean compact, boolean fullscreen, int start, int end, int editScroll, int previewScroll,
              boolean focused) {
            this.compact = compact;
            this.fullscreen = fullscreen;
            this.start = start;
            this.end = end;
            this.editScroll = editScroll;
            this.previewScroll = previewScroll;
            this.focused = focused;
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalLayoutListener(keyboardObserver);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(keyboardObserver);
        super.onDetachedFromWindow();
    }

    void close() { disposePreview(); }

    private void disposePreview() {
        if (rich != null) {
            RichMarkdown old = rich;
            rich = null;
            page.removeView(old);
            old.release();
        }
        if (reading != null) {
            page.removeView(reading);
            reading.release();
            reading = null;
        }
    }
}

