package app.emoscroll.rebuilt;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class MarkdownSyntax {
    private static final String[][] EXAMPLES = {
            {"标题", "# 章节标题\n## 小节标题"},
            {"粗体、斜体、删除线、高亮", "**粗体**  *斜体*  ~~删去~~  ==重点=="},
            {"引用", "> 把值得记下的话放在这里。"},
            {"无序列表", "- 散步\n- 读书"},
            {"有序列表", "1. 起笔\n2. 整理"},
            {"任务列表", "- [x] 写好提纲\n- [ ] 完成初稿"},
            {"分割线", "---"},
            {"行内代码", "`print()`"},
            {"代码块", "```text\n这里是原样显示的文字\n```"},
            {"链接", "[链接文字](https://example.com)"},
            {"图片写法", "![图片说明](https://example.com/image.png)"},
            {"表格", "| 章节 | 进度 |\n| --- | --- |\n| 序章 | 草稿 |"},
            {"脚注", "给这段话加一条注释。[^note]\n\n[^note]: 这里是脚注内容。"},
            {"目录", "[toc]"},
            {"数学公式", "行内公式 $a^2+b^2=c^2$。\n\n$$\n\\frac{1}{2}\n$$"},
            {"Mermaid 流程图（新版 WebView）", "```mermaid\ngraph LR\n    A[灵感] --> B[初稿]\n```"}
    };

    private MarkdownSyntax() {}

    static void show(MainActivity host, MainActivity.Choice insert) {
        LinearLayout entries = host.column();
        entries.setPadding(host.dp(18), host.dp(6), host.dp(18), host.dp(12));
        TextView hint = host.text("轻触「插入」试用示例。块级格式前后各留一空行。", 14, MainActivity.MUTED, false);
        host.addSpaced(entries, hint, 4);
        ScrollView scroll = new ScrollView(host);
        scroll.addView(entries);
        AlertDialog dialog = new AlertDialog.Builder(host).setTitle("Markdown 语法速查")
                .setView(scroll).setPositiveButton("关闭", null).create();
        for (String[] example : EXAMPLES) {
            LinearLayout row = host.row();
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.addView(host.text(example[0], 16, MainActivity.INK, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            row.addView(host.button("插入", false, () -> {
                dialog.dismiss();
                insert.choose(example[1]);
            }));
            host.addSpaced(entries, row, 8);
            TextView syntax = host.text(example[1], 14, MainActivity.JADE, false);
            syntax.setTypeface(Typeface.MONOSPACE);
            syntax.setTextIsSelectable(true);
            host.addSpaced(entries, syntax, 2);
        }
        dialog.show();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
}

