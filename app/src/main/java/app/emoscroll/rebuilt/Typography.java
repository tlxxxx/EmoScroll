package app.emoscroll.rebuilt;

import android.content.Context;
import android.graphics.Typeface;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class Typography {
    static final int MAX_FONT = 24 * 1024 * 1024;
    static final int MIN_SIZE = 14, MAX_SIZE = 28;
    static final String[] STYLES = {"系统字体", "衬线", "等宽", "导入的字体"};
    private final Context context;
    private final Journal store;
    private String importedName = "";
    private Typeface imported;
    private int selection, size = 17;

    Typography(Context context, Journal store) {
        this.context = context.getApplicationContext();
        this.store = store;
    }

    void load() throws Exception {
        byte[] preferences = store.readAppearance(context, "typography");
        if (preferences != null) {
            JSONObject json = new JSONObject(new String(preferences, StandardCharsets.UTF_8));
            int selected = json.optInt("style", 0);
            if (selected >= 0 && selected < STYLES.length) selection = selected;
            size = Math.max(MIN_SIZE, Math.min(MAX_SIZE, json.optInt("size", 17)));
        }
        byte[] packed = store.readAppearance(context, "font");
        if (packed != null) {
            try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(packed))) {
                String name = input.readUTF();
                byte[] bytes = Transfers.read(input, MAX_FONT);
                imported = decode(bytes);
                importedName = name;
            }
        }
    }

    void importFont(String label, byte[] bytes) throws Exception {
        Typeface typeface = decode(bytes);
        String name = label.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) name = "自定义字体";
        if (name.length() > 100) name = name.substring(0, 100);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(bytes.length + 300);
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF(name);
            out.write(bytes);
        }
        store.writeAppearance(context, "font", buffer.toByteArray());
        imported = typeface;
        importedName = name;
        change(3, size);
    }

    void change(int style, int points) throws Exception {
        if (style < 0 || style >= STYLES.length || (style == 3 && imported == null)
                || points < MIN_SIZE || points > MAX_SIZE) throw new IOException("无效的排版设置");
        byte[] value = new JSONObject().put("style", style).put("size", points)
                .toString().getBytes(StandardCharsets.UTF_8);
        store.writeAppearance(context, "typography", value);
        selection = style;
        size = points;
    }

    int style() { return selection == 3 && imported == null ? 0 : selection; }
    int size() { return size; }
    boolean hasFont() { return imported != null; }
    String importedName() { return importedName; }

    byte[] previewFont() {
        if (style() != 3) return null;
        try {
            byte[] packed = store.readAppearance(context, "font");
            if (packed == null) return null;
            try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(packed))) {
                input.readUTF();
                return Transfers.read(input, MAX_FONT);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    Typeface typeface() { return typefaceFor(style()); }

    Typeface typefaceFor(int mode) {
        switch (mode) {
            case 1: return Typeface.SERIF;
            case 2: return Typeface.MONOSPACE;
            case 3: return imported == null ? Typeface.DEFAULT : imported;
            default: return Typeface.DEFAULT;
        }
    }

    private Typeface decode(byte[] bytes) throws IOException {
        if (bytes.length < 12 || bytes.length > MAX_FONT || !fontHeader(bytes))
            throw new IOException("请选择有效的 TTF、OTF 或 TTC 字体文件");
        File file = File.createTempFile("writing-font-", ".font", context.getCacheDir());
        try {
            try (FileOutputStream output = new FileOutputStream(file)) { output.write(bytes); }
            return Typeface.createFromFile(file);
        } catch (RuntimeException error) {
            throw new IOException("Android 无法读取此字体", error);
        } finally { file.delete(); }
    }

    private static boolean fontHeader(byte[] bytes) {
        return bytes[0] == 0 && bytes[1] == 1 && bytes[2] == 0 && bytes[3] == 0
                || bytes[0] == 'O' && bytes[1] == 'T' && bytes[2] == 'T' && bytes[3] == 'O'
                || bytes[0] == 't' && bytes[1] == 't' && bytes[2] == 'c' && bytes[3] == 'f';
    }
}
