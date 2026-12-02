package app.emoscroll.rebuilt;

import org.commonmark.Extension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Heading;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.SourceSpan;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.html.HtmlNodeRendererContext;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.text.TextContentRenderer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class MarkdownText {
    private static final List<Extension> EXTENSIONS = Arrays.asList(
            TablesExtension.create(), StrikethroughExtension.create());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS)
            .includeSourceSpans(IncludeSourceSpans.BLOCKS).build();
    private static final HtmlRenderer HTML = HtmlRenderer.builder().extensions(EXTENSIONS)
            .escapeHtml(true).softbreak("<br />\n").nodeRendererFactory(OfflineMedia::new).build();
    private static final TextContentRenderer LABELS = TextContentRenderer.builder().build();
    private static final int MAX_DEPTH = 60;

    private MarkdownText() {}

    static String html(String markdown) {
        Node document = PARSER.parse(markdown);
        if (tooDeep(document)) return "<pre>" + android.text.TextUtils.htmlEncode(markdown) + "</pre>";
        return HTML.render(document);
    }

    static Node parse(String markdown) { return PARSER.parse(markdown); }

    static String exportHtml(String markdown) {
        Node document = parse(markdown);
        if (tooDeep(document)) return "<pre>" + android.text.TextUtils.htmlEncode(markdown) + "</pre>";
        document.accept(new org.commonmark.node.AbstractVisitor() {
            @Override public void visit(Heading heading) {
                heading.setLevel(Math.min(6, heading.getLevel() + 1));
                visitChildren(heading);
            }
        });
        return HTML.render(document);
    }

    static boolean tooDeep(Node document) {
        int depth = 0;
        for (Node node = document; node != null;) {
            if (depth > MAX_DEPTH) return true;
            if (node.getFirstChild() != null) {
                node = node.getFirstChild();
                depth++;
            } else {
                while (node != null && node.getNext() == null) {
                    node = node.getParent();
                    depth--;
                }
                if (node != null) node = node.getNext();
            }
        }
        return false;
    }

    private static final class OfflineMedia implements NodeRenderer {
        private final HtmlNodeRendererContext context;

        OfflineMedia(HtmlNodeRendererContext context) { this.context = context; }

        @Override public Set<Class<? extends Node>> getNodeTypes() {
            return new HashSet<>(Arrays.asList(Link.class, Image.class));
        }

        @Override public void render(Node node) {
            boolean image = node instanceof Image;
            context.getWriter().tag("span", Collections.singletonMap("class", image ? "image-label" : "link-label"));
            if (image) context.getWriter().text("图片：");
            for (Node child = node.getFirstChild(); child != null; child = child.getNext()) context.render(child);
            context.getWriter().tag("/span");
        }
    }

    static final class HeadingEntry {
        final String title;
        final int offset;

        HeadingEntry(String title, int offset) {
            this.title = title;
            this.offset = offset;
        }
    }

    static List<HeadingEntry> headings(String markdown) {
        ArrayList<HeadingEntry> items = new ArrayList<>();
        ArrayList<Integer> lines = new ArrayList<>();
        lines.add(0);
        for (int index = 0; index < markdown.length(); index++) {
            char ch = markdown.charAt(index);
            if (ch != '\n' && ch != '\r') continue;
            if (ch == '\r' && index + 1 < markdown.length() && markdown.charAt(index + 1) == '\n') index++;
            lines.add(index + 1);
        }
        collectHeadings(PARSER.parse(markdown), items, lines, 0);
        return items;
    }

    private static void collectHeadings(Node node, List<HeadingEntry> items, List<Integer> lines, int depth) {
        if (depth > MAX_DEPTH || items.size() >= 300) return;
        if (node instanceof Heading && !node.getSourceSpans().isEmpty()) {
            StringBuilder label = new StringBuilder();
            for (Node child = node.getFirstChild(); child != null; child = child.getNext())
                label.append(LABELS.render(child));
            int level = ((Heading) node).getLevel();
            String indent = level > 3 ? "　　" : level > 1 ? "　" : "";
            SourceSpan span = node.getSourceSpans().get(0);
            items.add(new HeadingEntry(indent + label.toString().trim(),
                    lines.get(span.getLineIndex()) + span.getColumnIndex()));
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNext())
            collectHeadings(child, items, lines, depth + 1);
    }
}

