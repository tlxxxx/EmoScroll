package app.emoscroll.rebuilt;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.os.Build;
import android.text.Html;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.StyleSpan;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PageMode;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

final class WritingPdf {
    private static final int WIDTH = 595, HEIGHT = 842, SIDE = 57, TOP = 52, BOTTOM = 63;
    private static final int TEXT_HEIGHT = HEIGHT - TOP - BOTTOM;

    private WritingPdf() {}

    static void write(Context context, WritingExport book, OutputStream output) throws Exception {
        File cache = context.getCacheDir();
        File rendered = File.createTempFile("writing-export-", ".pdf", cache);
        try {
            List<Integer> destinations = render(book, rendered);
            PDFBoxResourceLoader.init(context.getApplicationContext());
            MemoryUsageSetting memory = MemoryUsageSetting.setupMixed(16L * 1024 * 1024).setTempDir(cache);
            try (PDDocument pdf = PDDocument.load(rendered, memory)) {
                pdf.getDocumentInformation().setTitle(book.title);
                pdf.getDocumentCatalog().setLanguage("zh-CN");
                PDDocumentOutline outline = new PDDocumentOutline();
                pdf.getDocumentCatalog().setDocumentOutline(outline);
                pdf.getDocumentCatalog().setPageMode(PageMode.USE_OUTLINES);
                for (int i = 0; i < destinations.size(); i++) {
                    PDOutlineItem chapter = new PDOutlineItem();
                    chapter.setTitle(book.chapters.get(i).title);
                    chapter.setDestination(pdf.getPage(destinations.get(i)));
                    outline.addLast(chapter);
                }
                outline.openNode();
                pdf.save(output);
            }
        } finally {
            rendered.delete();
        }
    }

    private static List<Integer> render(WritingExport book, File target) throws Exception {
        List<Integer> destinations = new ArrayList<>();
        PdfDocument pdf = new PdfDocument();
        try {
            TextPaint body = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            body.setTextSize(12);
            body.setColor(Color.rgb(27, 27, 27));
            body.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            Paint footer = new Paint(Paint.ANTI_ALIAS_FLAG);
            footer.setTextSize(9);
            footer.setColor(Color.DKGRAY);
            footer.setTextAlign(Paint.Align.CENTER);
            int pageNumber = 0;
            for (WritingExport.Chapter chapter : book.chapters) {
                destinations.add(pageNumber);
                SpannableStringBuilder text = new SpannableStringBuilder();
                if (book.whole && pageNumber == 0) heading(text, book.title, 26);
                heading(text, chapter.title, 20);
                String html = MarkdownText.exportHtml(chapter.body)
                        .replace("</td>", "&#8195;</td>").replace("</th>", "&#8195;</th>").replace("</tr>", "</tr><br />");
                text.append(Build.VERSION.SDK_INT >= 24 ? Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT) : Html.fromHtml(html));
                while (text.length() > 0 && text.charAt(text.length() - 1) == '\n') text.delete(text.length() - 1, text.length());
                StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), body, WIDTH - 2 * SIDE)
                        .setLineSpacing(3, 1.12f).build();
                int first = 0;
                while (first < layout.getLineCount()) {
                    int top = layout.getLineTop(first), last = first + 1;
                    while (last < layout.getLineCount() && layout.getLineTop(last + 1) - top <= TEXT_HEIGHT) last++;
                    PdfDocument.Page page = pdf.startPage(new PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, ++pageNumber).create());
                    try {
                        Canvas canvas = page.getCanvas();
                        canvas.save();
                        canvas.clipRect(SIDE, TOP, WIDTH - SIDE, TOP + layout.getLineTop(last) - top);
                        canvas.translate(SIDE, TOP - top);
                        layout.draw(canvas);
                        canvas.restore();
                        canvas.drawText(Integer.toString(pageNumber), WIDTH / 2f, HEIGHT - 31, footer);
                    } finally {
                        pdf.finishPage(page);
                    }
                    first = last;
                }
            }
            try (FileOutputStream output = new FileOutputStream(target)) { pdf.writeTo(output); }
            return destinations;
        } finally {
            pdf.close();
        }
    }

    private static void heading(SpannableStringBuilder text, String value, int size) {
        int start = text.length();
        text.append(value);
        text.setSpan(new AbsoluteSizeSpan(size), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append("\n\n");
    }
}
