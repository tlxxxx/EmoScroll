package app.emoscroll.rebuilt;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

final class Journal extends SQLiteOpenHelper {
    static final int LIVE = 0, TRASH = 1, DELETED = 2;
    static final int MAX_TITLE = 120, MAX_BODY = 24000, MAX_SONG = 240, MAX_PHOTO = 750000;
    static final int MAX_BACKUP = 32 * 1024 * 1024;
    static final int MAX_CHAPTER = 180000;
    static final String NOTE = "note", BOOK = "book", CHAPTER = "chapter";
    static final String[] MOODS = {"", "喜", "怒", "忧", "思", "悲", "恐", "惊"};
    private static final String[] SUMMARY = {"id", "content", "photo IS NOT NULL AS has_photo"};
    private static final String[] FULL = {"id", "content", "photo"};
    private final String accountId;
    private byte[] key;

    Journal(Context context, String accountId, byte[] key) {
        super(context, databaseName(accountId), null, 1);
        this.accountId = accountId;
        this.key = key.clone();
    }

    static String databaseName(String id) { return "vault-" + id + ".db"; }

    @Override public synchronized void close() {
        super.close();
        if (key != null) Arrays.fill(key, (byte) 0);
        key = null;
    }

    static final class Note {
        String id = UUID.randomUUID().toString();
        long created = System.currentTimeMillis();
        long updated = created;
        int state = LIVE;
        String title = "", body = "", mood = "", song = "";
        String kind = NOTE, parent = "";
        int position;
        byte[] photo;
        boolean hasPhoto;

        boolean empty() {
            return title.trim().isEmpty() && body.trim().isEmpty() && mood.isEmpty()
                    && song.trim().isEmpty() && photo == null;
        }

        String displayTitle() {
            if (!title.trim().isEmpty()) return title.trim();
            String first = body.trim().split("\\R", 2)[0];
            if (!first.isEmpty()) {
                if (first.codePointCount(0, first.length()) <= 28) return first;
                return first.substring(0, first.offsetByCodePoints(0, 28)) + "…";
            }
            if (!song.trim().isEmpty()) return song.trim();
            return "无标题记录";
        }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, content BLOB NOT NULL, photo BLOB)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException("Unsupported journal schema");
    }

    synchronized List<Note> list(int state) {
        return collect(state, NOTE, "");
    }

    synchronized List<Note> books() { return collect(LIVE, BOOK, ""); }

    synchronized List<Note> chapters(String bookId) { return collect(LIVE, CHAPTER, bookId); }

    private List<Note> collect(int state, String kind, String parent) {
        requireOpen();
        List<Note> notes = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("notes", SUMMARY, null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                Note note = read(cursor, false);
                if (note.state == state && note.kind.equals(kind) && note.parent.equals(parent)) notes.add(note);
            }
        }
        java.util.Collections.sort(notes, (first, second) -> {
            int byDate = CHAPTER.equals(kind) ? Integer.compare(first.position, second.position)
                    : Long.compare(second.created, first.created);
            return byDate == 0 ? first.id.compareTo(second.id) : byDate;
        });
        return notes;
    }

    synchronized Note find(String id) {
        requireOpen();
        try (Cursor cursor = getReadableDatabase().query("notes", FULL, "id=?",
                new String[]{id}, null, null, null)) {
            return cursor.moveToFirst() ? read(cursor, true) : null;
        }
    }

    private Note read(Cursor cursor, boolean includePhoto) {
        requireOpen();
        String id = cursor.getString(0);
        byte[] clear = null;
        try {
            clear = VaultCrypto.decrypt(key, purpose(id, "content"), cursor.getBlob(1));
            JSONObject row = new JSONObject(new String(clear, StandardCharsets.UTF_8));
            Note note = new Note();
            note.id = id;
            note.created = row.getLong("created");
            note.updated = row.getLong("updated");
            note.state = row.getInt("state");
            note.title = row.getString("title");
            note.body = row.getString("body");
            note.mood = row.getString("mood");
            note.song = row.getString("song");
            readWritingFields(row, note);
            note.hasPhoto = includePhoto ? !cursor.isNull(2) : cursor.getInt(2) != 0;
            if (includePhoto && note.hasPhoto)
                note.photo = VaultCrypto.decrypt(key, purpose(id, "photo"), cursor.getBlob(2));
            return note;
        } catch (GeneralSecurityException | JSONException e) {
            throw new IllegalStateException("无法解密记录", e);
        } finally { if (clear != null) Arrays.fill(clear, (byte) 0); }
    }

    synchronized void migratePlain(Context context) {
        SQLiteDatabase target = getWritableDatabase();
        target.beginTransaction();
        try (SQLiteDatabase source = SQLiteDatabase.openDatabase(context.getDatabasePath("journal.db").getPath(),
                null, SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
             Cursor cursor = source.rawQuery("SELECT id,created,updated,state,title,body,mood,song,photo FROM notes", null)) {
            while (cursor.moveToNext()) {
                Note n = new Note();
                n.id = cursor.getString(0);
                n.created = cursor.getLong(1);
                n.updated = cursor.getLong(2);
                n.state = cursor.getInt(3);
                n.title = cursor.getString(4);
                n.body = cursor.getString(5);
                n.mood = cursor.getString(6);
                n.song = cursor.getString(7);
                if (!cursor.isNull(8)) n.photo = cursor.getBlob(8);
                put(target, n);
            }
            target.setTransactionSuccessful();
        } finally { target.endTransaction(); }
    }

    synchronized void save(Note note) {
        note.updated = Math.max(note.updated + 1, System.currentTimeMillis());
        put(getWritableDatabase(), note);
    }

    synchronized void saveTogether(List<Note> notes) {
        requireOpen();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Note note : notes) save(note);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    synchronized void changeState(Note note, int state) {
        note.state = state;
        if (state == DELETED) {
            note.title = note.body = note.mood = note.song = "";
            note.photo = null;
        }
        save(note);
    }

    private void put(SQLiteDatabase db, Note n) {
        requireOpen();
        byte[] clear = null;
        try {
            ContentValues values = new ContentValues();
            values.put("id", n.id);
            clear = metadata(n).toString().getBytes(StandardCharsets.UTF_8);
            values.put("content", VaultCrypto.encrypt(key, purpose(n.id, "content"), clear));
            if (n.photo != null) values.put("photo", VaultCrypto.encrypt(key, purpose(n.id, "photo"), n.photo));
            else values.putNull("photo");
            if (db.insertWithOnConflict("notes", null, values, SQLiteDatabase.CONFLICT_REPLACE) == -1)
                throw new IllegalStateException("无法写入记录");
        } catch (GeneralSecurityException | JSONException e) {
            throw new IllegalStateException("无法加密记录", e);
        } finally { if (clear != null) Arrays.fill(clear, (byte) 0); }
    }

    synchronized byte[] readAppearance(android.content.Context context, String name) throws Exception {
        requireOpen();
        android.util.AtomicFile file = appearanceFile(context, name);
        if (!file.getBaseFile().exists() && !new java.io.File(file.getBaseFile().getPath() + ".bak").exists())
            return null;
        return VaultCrypto.decrypt(key, purpose(name, "appearance"), file.readFully());
    }

    synchronized void writeAppearance(android.content.Context context, String name, byte[] clear) throws Exception {
        requireOpen();
        android.util.AtomicFile file = appearanceFile(context, name);
        byte[] encrypted = VaultCrypto.encrypt(key, purpose(name, "appearance"), clear);
        java.io.FileOutputStream output = file.startWrite();
        try {
            output.write(encrypted);
            output.getFD().sync();
            file.finishWrite(output);
        } catch (java.io.IOException | RuntimeException error) {
            file.failWrite(output);
            throw error;
        }
    }

    private android.util.AtomicFile appearanceFile(android.content.Context context, String name) {
        return new android.util.AtomicFile(new java.io.File(context.getFilesDir(), "vault-" + accountId + "-" + name));
    }

    private void requireOpen() {
        if (key == null) throw new IllegalStateException("记录空间已锁定");
    }

    private String purpose(String id, String type) { return "journal-v1:" + accountId + ":" + id + ":" + type; }

    synchronized String snapshot() throws JSONException {
        requireOpen();
        List<Note> notes = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("notes", FULL, null, null, null, null, "id")) {
            while (cursor.moveToNext()) notes.add(read(cursor, true));
        }
        return snapshot(notes);
    }

    static String snapshot(java.util.Collection<Note> notes) throws JSONException {
        if (notes.size() > 50000) throw new JSONException("备份记录过多");
        JSONArray items = new JSONArray();
        int estimatedBytes = 64;
        boolean hasWriting = false;
        List<Note> ordered = new ArrayList<>(notes);
        java.util.Collections.sort(ordered, (a, b) -> a.id.compareTo(b.id));
        for (Note n : ordered) {
            hasWriting |= !NOTE.equals(n.kind);
            JSONObject row = toJson(n);
            estimatedBytes += row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
            if (estimatedBytes > MAX_BACKUP) throw new JSONException("备份文件超过 32 MB");
            items.put(row);
        }
        return new JSONObject().put("format", "emoscroll-rebuilt").put("version", hasWriting ? 2 : 1)
                .put("notes", items).toString();
    }

    static List<Note> parse(String data) throws JSONException {
        JSONObject json = new JSONObject(data);
        int version = json.getInt("version");
        if (!"emoscroll-rebuilt".equals(json.getString("format")) || (version != 1 && version != 2))
            throw new JSONException("备份格式不受支持");
        JSONArray items = json.getJSONArray("notes");
        if (items.length() > 50000) throw new JSONException("备份记录过多");
        List<Note> notes = new ArrayList<>();
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (int index = 0; index < items.length(); index++) {
            JSONObject row = items.getJSONObject(index);
            Note n = new Note();
            n.id = row.getString("id");
            n.created = row.getLong("created");
            n.updated = row.getLong("updated");
            n.state = row.getInt("state");
            if (!n.id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}") || !ids.add(n.id)
                    || n.created <= 0 || n.updated < n.created || n.updated > 253402300799999L
                    || n.state < LIVE || n.state > DELETED) throw new JSONException("备份记录无效");
            n.title = bounded(row, "title", MAX_TITLE);
            if (version == 2) readWritingFields(row, n);
            n.body = bounded(row, "body", CHAPTER.equals(n.kind) ? MAX_CHAPTER : MAX_BODY);
            n.song = bounded(row, "song", MAX_SONG);
            n.mood = bounded(row, "mood", 1);
            if (!java.util.Arrays.asList(MOODS).contains(n.mood)) throw new JSONException("情绪字段无效");
            if (!row.isNull("photo")) {
                String encoded = bounded(row, "photo", 4 * ((MAX_PHOTO + 2) / 3));
                try { n.photo = Base64.decode(encoded, Base64.NO_WRAP); }
                catch (IllegalArgumentException ex) { throw new JSONException("备份图片无效"); }
                if (n.photo.length > MAX_PHOTO) throw new JSONException("备份图片过大");
            }
            if (!NOTE.equals(n.kind) && (n.photo != null || !n.song.isEmpty() || !n.mood.isEmpty()))
                throw new JSONException("写作记录字段无效");
            if (n.state == DELETED && !n.empty()) throw new JSONException("已删除的记录包含内容");
            notes.add(n);
        }
        return notes;
    }

    private static void readWritingFields(JSONObject row, Note note) throws JSONException {
        note.kind = row.optString("kind", NOTE);
        note.parent = row.optString("parent", "");
        note.position = row.optInt("position", 0);
        boolean writingChapter = CHAPTER.equals(note.kind);
        if (writingChapter) {
            if (note.position < 1 || note.position > 1000000 ||
                    !note.parent.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
                throw new JSONException("章节编号或作品引用无效");
        } else if ((!NOTE.equals(note.kind) && !BOOK.equals(note.kind)) ||
                !note.parent.isEmpty() || note.position != 0) {
            throw new JSONException("记录类型无效");
        }
    }

    private static String bounded(JSONObject row, String key, int max) throws JSONException {
        Object value = row.get(key);
        if (!(value instanceof String) || ((String) value).length() > max)
            throw new JSONException("备份字段无效：" + key);
        return (String) value;
    }

    static JSONObject toJson(Note n) throws JSONException {
        return metadata(n).put("id", n.id)
                .put("photo", n.photo == null ? JSONObject.NULL : Base64.encodeToString(n.photo, Base64.NO_WRAP));
    }

    private static JSONObject metadata(Note n) throws JSONException {
        JSONObject row = new JSONObject().put("created", n.created).put("updated", n.updated)
                .put("state", n.state).put("title", n.title).put("body", n.body)
                .put("mood", n.mood).put("song", n.song);
        if (!NOTE.equals(n.kind)) row.put("kind", n.kind).put("parent", n.parent).put("position", n.position);
        return row;
    }

    synchronized int merge(List<Note> notes) throws JSONException {
        requireOpen();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        int count = 0;
        try {
            for (Note incoming : notes) {
                Note local = find(incoming.id);
                if (local == null || compare(incoming, local) > 0) {
                    put(db, incoming);
                    count++;
                }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        return count;
    }

    static int compare(Note a, Note b) {
        int order = Long.compare(a.updated, b.updated);
        if (order != 0) return order;
        order = Integer.compare(a.state, b.state);
        if (order != 0) return order;
        order = Long.compare(a.created, b.created);
        if (order != 0) return order;
        order = a.kind.compareTo(b.kind);
        if (order != 0) return order;
        order = a.parent.compareTo(b.parent);
        if (order != 0) return order;
        order = Integer.compare(a.position, b.position);
        if (order != 0) return order;
        String[] left = {a.title, a.body, a.mood, a.song, encodedPhoto(a)};
        String[] right = {b.title, b.body, b.mood, b.song, encodedPhoto(b)};
        for (int i = 0; i < left.length; i++) {
            order = left[i].compareTo(right[i]);
            if (order != 0) return order;
        }
        return 0;
    }

    private static String encodedPhoto(Note note) {
        return note.photo == null ? "" : Base64.encodeToString(note.photo, Base64.NO_WRAP);
    }
}
