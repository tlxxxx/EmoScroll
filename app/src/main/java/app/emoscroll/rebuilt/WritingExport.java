package app.emoscroll.rebuilt;

import android.content.Context;

import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.node.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class WritingExport {
    enum Format {
        TXT("txt", "TXT 纯文本", "text/plain"),
        MARKDOWN("md", "Markdown 文本", "text/markdown"),
        EPUB("epub", "EPUB 电子书", "application/epub+zip"),
        PDF("pdf", "PDF 文档", "application/pdf"),
        WORD("docx", "Word 文档", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

        final String extension, label, mime;

        Format(String extension, String label, String mime) {
            this.extension = extension;
            this.label = label;
            this.mime = mime;
        }
    }

    static final class Chapter {
        final String title, body;

        Chapter(String title, String body) {
            this.title = title;
            this.body = body;
        }
    }

    final String title;
    final boolean whole;
    final List<Chapter> chapters = new ArrayList<>();
    private static final String XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
    private static final Pattern INVALID_XML =
            Pattern.compile("[^\\x09\\x0A\\x0D\\x20-\\uD7FF\\uE000-\\uFFFD\\x{10000}-\\x{10FFFF}]");
    private static final Pattern CHAPTER_NUMBER = Pattern.compile("^第[ \t]*[0-9０-９零〇一二三四五六七八九十百千万两]+[ \t]*[章节回卷集部篇]");
    private static final Pattern MARKDOWN_TITLE_CHARACTERS = Pattern.compile("([\\\\*_{}\\[\\]()<>#!&~|"+(char)96+"])");
    private static final Pattern ATX = Pattern.compile("^ {0,3}#{1,6}(?=[ \t]|$)");

    WritingExport(String title, List<Journal.Note> notes, boolean whole) {
        this.whole = whole;
        for (Journal.Note note : notes) {
            String label = title(note.title, "第" + (chapters.size() + 1) + "章");
            chapters.add(new Chapter(label, note.body));
        }
        this.title = whole || chapters.isEmpty() ? title(title, "未命名作品") : chapters.get(0).title;
    }

    private static String title(String text, String fallback) {
        String value = clean(text).replaceAll("[\\s\\p{Zs}]+", " ").trim();
        return value.isEmpty() ? fallback : value;
    }

    String fileName(Format format) {
        String basename = title.replaceAll("[\\\\/:*?\"<>|]", "_").replaceFirst("[. ]+$", "");
        int length = Math.min(basename.codePointCount(0, basename.length()), 60);
        return (basename.isEmpty() ? "文稿" : basename.substring(0, basename.offsetByCodePoints(0, length))) + "." + format.extension;
    }

    void write(Context context, Format format, OutputStream output) throws Exception {
        if (chapters.isEmpty()) throw new IOException("请先为作品添加至少一章");
        switch (format) {
            case TXT:
            case MARKDOWN:
                writeText(output, format);
                break;
            case EPUB:
                epub(context, output);
                break;
            case PDF:
                WritingPdf.write(context, this, output);
                break;
            case WORD:
                docx(context, output);
                break;
        }
    }

    private static String markdownTitle(String text) {
        return MARKDOWN_TITLE_CHARACTERS.matcher(text).replaceAll("\\\\$1");
    }

    private void writeText(OutputStream output, Format format) throws IOException {
        boolean markdown = format == Format.MARKDOWN;
        Writer writer = new OutputStreamWriter(output, StandardCharsets.UTF_8);
        if (whole) writer.write((markdown ? "# " + markdownTitle(title) : title) + "\n\n");
        for (int i = 0; i < chapters.size(); i++) {
            Chapter chapter = chapters.get(i);
            if (i > 0) writer.write("\n\n");
            if (markdown) {
                writer.write((whole ? "## " : "# ") + markdownTitle(chapter.title) + "\n\n");
                writer.write(whole ? demoteHeadings(chapter.body) : chapter.body);
            } else {
                boolean number = whole && !CHAPTER_NUMBER.matcher(chapter.title).find();
                writer.write((number ? "第" + (i + 1) + "章 " : "") + chapter.title + "\n\n");
                List<Paragraph> paragraphs = paragraphs(chapter.body);
                for (int j = 0; j < paragraphs.size(); j++) {
                    if (j > 0) writer.write("\n\n");
                    for (Run run : paragraphs.get(j).runs) writer.write(run.text);
                }
            }
        }
        writer.write('\n');
        writer.flush();
    }

    private static String demoteHeadings(String body) {
        List<String> lines = new ArrayList<>(Arrays.asList(body.split("\\r\\n?|\\n", -1)));
        Node document = MarkdownText.parse(body);
        for (Node node = document.getLastChild(); node != null; node = node.getPrevious()) {
            List<SourceSpan> spans = node.getSourceSpans();
            if (spans.isEmpty()) continue;
            int start = spans.get(0).getLineIndex();
            int end = spans.get(spans.size() - 1).getLineIndex();
            if (node instanceof Heading) {
                String marker = repeated('#', Math.min(6, ((Heading) node).getLevel() + 2));
                String first = lines.get(start);
                if (ATX.matcher(first).find()) {
                    lines.set(start, ATX.matcher(first).replaceFirst(marker));
                } else if (end > start) {
                    StringBuilder heading = new StringBuilder(marker);
                    for (int i = start; i < end; i++) heading.append(' ').append(lines.get(i).trim());
                    lines.subList(start, end + 1).clear();
                    lines.add(start, heading.toString());
                }
            } else if (node instanceof FencedCodeBlock && node.getNext() == null) {
                FencedCodeBlock fence = (FencedCodeBlock) node;
                String marker = repeated(fence.getFenceChar(), fence.getFenceLength());
                String pattern = "^ {0,3}" + fence.getFenceChar() + "{" + fence.getFenceLength() + ",}[ \t]*$";
                if (start == end || !lines.get(end).matches(pattern)) lines.add(marker);
            }
        }
        return android.text.TextUtils.join("\n", lines);
    }

    private static String repeated(char value, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, value);
        return new String(chars);
    }

    static String clean(String text) {
        return INVALID_XML.matcher(text).replaceAll("");
    }

    private static String escape(String text) {
        return clean(text).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static void asset(Context context, ZipOutputStream zip, String name, String source) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        try (InputStream input = context.getAssets().open("writing/" + source)) {
            zip.write(Transfers.read(input, 64 * 1024));
        }
        zip.closeEntry();
    }

    private static String xhtml(String heading, String content) {
        return XML + "<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" "
                + "xml:lang=\"zh-CN\" lang=\"zh-CN\"><head><title>" + heading
                + "</title><link rel=\"stylesheet\" type=\"text/css\" href=\"book.css\"/></head><body>"
                + content + "</body></html>";
    }

    private void epub(Context context, OutputStream output) throws IOException {
        String id = "urn:uuid:" + UUID.randomUUID(), name = escape(title);
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            byte[] mime = "application/epub+zip".getBytes(StandardCharsets.US_ASCII);
            CRC32 crc = new CRC32();
            crc.update(mime);
            ZipEntry mimetype = new ZipEntry("mimetype");
            mimetype.setMethod(ZipEntry.STORED);
            mimetype.setSize(mime.length);
            mimetype.setCrc(crc.getValue());
            zip.putNextEntry(mimetype);
            zip.write(mime);
            zip.closeEntry();
            entry(zip, "META-INF/container.xml", XML + "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">"
                    + "<rootfiles><rootfile full-path=\"EPUB/book.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>");
            asset(context, zip, "EPUB/book.css", "book.css");
            StringBuilder items = new StringBuilder(), order = new StringBuilder(), toc = new StringBuilder(), ncx = new StringBuilder();
            for (int i = 0; i < chapters.size(); i++) {
                Chapter chapter = chapters.get(i);
                String key = "chapter-" + (i + 1), file = key + ".xhtml", label = escape(chapter.title);
                items.append("<item id=\"").append(key).append("\" href=\"").append(file).append("\" media-type=\"application/xhtml+xml\"/>");
                order.append("<itemref idref=\"").append(key).append("\"/>");
                toc.append("<li><a href=\"").append(file).append("\">").append(label).append("</a></li>");
                ncx.append("<navPoint id=\"").append(key).append("\" playOrder=\"").append(i + 1)
                        .append("\"><navLabel><text>").append(label).append("</text></navLabel><content src=\"")
                        .append(file).append("\"/></navPoint>");
                entry(zip, "EPUB/" + file, xhtml(label, "<section epub:type=\"chapter\"><h1>" + label + "</h1>"
                        + clean(MarkdownText.exportHtml(chapter.body)) + "</section>"));
            }
            entry(zip, "EPUB/nav.xhtml", xhtml(name, "<h1>" + name
                    + "</h1><nav epub:type=\"toc\" id=\"toc\"><h2>目录</h2><ol>" + toc + "</ol></nav>"));
            entry(zip, "EPUB/toc.ncx", XML + "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><head>"
                    + "<meta name=\"dtb:uid\" content=\"" + id + "\"/><meta name=\"dtb:depth\" content=\"1\"/>"
                    + "<meta name=\"dtb:totalPageCount\" content=\"0\"/><meta name=\"dtb:maxPageNumber\" content=\"0\"/>"
                    + "</head><docTitle><text>" + name + "</text></docTitle><navMap>" + ncx + "</navMap></ncx>");
            SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
            date.setTimeZone(TimeZone.getTimeZone("UTC"));
            entry(zip, "EPUB/book.opf", XML + "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"pub-id\">"
                    + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"pub-id\">" + id
                    + "</dc:identifier><dc:title>" + name + "</dc:title><dc:language>zh-CN</dc:language><meta property=\"dcterms:modified\">"
                    + date.format(new Date()) + "</meta></metadata><manifest>"
                    + "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>"
                    + "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>"
                    + "<item id=\"css\" href=\"book.css\" media-type=\"text/css\"/>" + items
                    + "</manifest><spine toc=\"ncx\"><itemref idref=\"nav\"/>" + order + "</spine></package>");
        }
    }

    private static final class Run {
        final String text;
        final int marks;

        Run(String text, int marks) {
            this.text = text;
            this.marks = marks;
        }
    }

    private static final class Paragraph {
        final String style;
        final List<Run> runs = new ArrayList<>();

        Paragraph(String style) { this.style = style; }

        Paragraph(String style, String text) {
            this(style);
            runs.add(new Run(text, 0));
        }
    }

    private static List<Paragraph> paragraphs(String body) {
        ArrayList<Paragraph> paragraphs = new ArrayList<>();
        Node document = MarkdownText.parse(body);
        if (MarkdownText.tooDeep(document)) paragraphs.add(new Paragraph("Normal", body));
        else collect(document, paragraphs, false, 0);
        return paragraphs;
    }

    private static void collect(Node root, List<Paragraph> result, boolean quote, int depth) {
        if (depth > 60) return;
        for (Node node = root.getFirstChild(); node != null; node = node.getNext()) {
            if (node instanceof org.commonmark.node.Paragraph || node instanceof Heading || node instanceof TableRow) {
                Paragraph row = new Paragraph(node instanceof Heading ? "Heading2" : quote ? "Quote" : "Normal");
                if (node instanceof TableRow) {
                    for (Node cell = node.getFirstChild(); cell != null; cell = cell.getNext()) {
                        if (cell != node.getFirstChild()) row.runs.add(new Run("\t", 0));
                        runs(cell, row.runs, 0, depth + 1);
                    }
                } else runs(node, row.runs, 0, depth + 1);
                result.add(row);
            } else if (node instanceof ListBlock) {
                int number = node instanceof OrderedList ? ((OrderedList) node).getStartNumber() : 0;
                for (Node item = node.getFirstChild(); item != null; item = item.getNext()) {
                    int index = result.size();
                    collect(item, result, quote, depth + 1);
                    if (index == result.size()) result.add(new Paragraph("Normal"));
                    String prefix = node instanceof OrderedList ? number++ + ". " : "• ";
                    result.get(index).runs.add(0, new Run(prefix, 0));
                }
            } else if (node instanceof FencedCodeBlock || node instanceof IndentedCodeBlock) {
                String code = node instanceof FencedCodeBlock ? ((FencedCodeBlock) node).getLiteral() : ((IndentedCodeBlock) node).getLiteral();
                result.add(new Paragraph("Code", code.replaceFirst("\\n$", "")));
            } else if (node instanceof ThematicBreak) {
                result.add(new Paragraph("Normal", "⁂"));
            } else if (node instanceof HtmlBlock) {
                result.add(new Paragraph("Normal", ((HtmlBlock) node).getLiteral()));
            } else {
                collect(node, result, quote || node instanceof BlockQuote, depth + 1);
            }
        }
    }

    private static void runs(Node root, List<Run> result, int marks, int depth) {
        if (depth > 60) return;
        for (Node node = root.getFirstChild(); node != null; node = node.getNext()) {
            if (node instanceof Text) result.add(new Run(((Text) node).getLiteral(), marks));
            else if (node instanceof Code) result.add(new Run(((Code) node).getLiteral(), marks | 8));
            else if (node instanceof SoftLineBreak || node instanceof HardLineBreak) result.add(new Run("\n", marks));
            else if (node instanceof HtmlInline) result.add(new Run(((HtmlInline) node).getLiteral(), marks));
            else {
                if (node instanceof Image) result.add(new Run("图片：", marks));
                int next = node instanceof StrongEmphasis ? 1 : node instanceof Emphasis ? 2 : node instanceof Strikethrough ? 4 : 0;
                runs(node, result, marks | next, depth + 1);
            }
        }
    }

    private static final String WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";

    private static String relationship(String type, String target) {
        return XML + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/"
                + type + "\" Target=\"" + target + "\"/></Relationships>";
    }

    private static void wordParagraph(Writer out, Paragraph paragraph, boolean pageBreak) throws IOException {
        out.write("<w:p><w:pPr><w:pStyle w:val=\"" + paragraph.style + "\"/>");
        if (pageBreak) out.write("<w:pageBreakBefore/>");
        out.write("</w:pPr>");
        for (Run run : paragraph.runs) {
            out.write("<w:r>");
            if (run.marks != 0) {
                out.write("<w:rPr>");
                if ((run.marks & 8) != 0) out.write("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\"/>");
                if ((run.marks & 1) != 0) out.write("<w:b/>");
                if ((run.marks & 2) != 0) out.write("<w:i/>");
                if ((run.marks & 4) != 0) out.write("<w:strike/>");
                out.write("</w:rPr>");
            }
            int start = 0;
            String text = run.text.replace("\r\n", "\n").replace('\r', '\n');
            for (int i = 0; i <= text.length(); i++) {
                if (i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\t') continue;
                if (i > start) out.write("<w:t xml:space=\"preserve\">" + escape(text.substring(start, i)) + "</w:t>");
                if (i < text.length()) out.write(text.charAt(i) == '\t' ? "<w:tab/>" : "<w:br/>");
                start = i + 1;
            }
            out.write("</w:r>");
        }
        out.write("</w:p>");
    }

    private void docx(Context context, OutputStream output) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            entry(zip, "[Content_Types].xml", XML + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                    + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                    + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                    + "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/></Types>");
            entry(zip, "_rels/.rels", relationship("officeDocument", "word/document.xml"));
            entry(zip, "word/_rels/document.xml.rels", relationship("styles", "styles.xml"));
            asset(context, zip, "word/styles.xml", "word-styles.xml");
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            Writer out = new OutputStreamWriter(zip, StandardCharsets.UTF_8);
            out.write(XML + "<w:document xmlns:w=\"" + WORD_NS + "\"><w:body>");
            if (whole) wordParagraph(out, new Paragraph("Title", title), false);
            for (int i = 0; i < chapters.size(); i++) {
                Chapter chapter = chapters.get(i);
                wordParagraph(out, new Paragraph("Heading1", chapter.title), i > 0);
                for (Paragraph paragraph : paragraphs(chapter.body)) wordParagraph(out, paragraph, false);
            }
            out.write("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1260\" w:bottom=\"1260\" w:left=\"1440\""
                    + " w:right=\"1440\" w:header=\"540\" w:footer=\"540\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>");
            out.flush();
            zip.closeEntry();
        }
    }
}
