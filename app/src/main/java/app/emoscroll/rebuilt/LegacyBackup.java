package app.emoscroll.rebuilt;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class LegacyBackup {
    private LegacyBackup() {}

    static boolean isZip(byte[] bytes) {
        return bytes.length >= 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4;
    }

    static List<Journal.Note> read(Context context, byte[] bytes) throws IOException {
        File dbFile = File.createTempFile("journal-import-", ".db", context.getCacheDir());
        try {
            Map<String, byte[]> photos = new HashMap<>();
            int remaining = Journal.MAX_BACKUP;
            boolean foundDatabase = false;
            long exportTime = 0;
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
                ZipEntry entry;
                int entries = 0;
                while ((entry = zip.getNextEntry()) != null) {
                    if (++entries > 50000) throw new IOException("原版备份项目过多");
                    byte[] content = Transfers.read(zip, remaining);
                    remaining -= content.length;
                    String name = entry.getName();
                    if (!entry.isDirectory() && "app_database".equals(name)) {
                        if (foundDatabase) throw new IOException("原版备份包含多个数据库");
                        writeDatabase(dbFile, content);
                        foundDatabase = true;
                        long archiveTime = entry.getTime();
                        if (archiveTime > 0 && archiveTime < 253402300799999L) exportTime = archiveTime;
                    } else if (!entry.isDirectory() && name.startsWith("images/")) {
                        String fileName = name.substring("images/".length());
                        if (fileName.matches("[a-zA-Z0-9_-]{1,100}(?:\\.[a-zA-Z0-9]+)?"))
                            photos.put(fileName.replaceFirst("\\.[^.]+$", ""), content);
                    }
                    zip.closeEntry();
                }
            }
            if (!foundDatabase) throw new IOException("未找到原版备份数据库");
            List<Journal.Note> notes = new ArrayList<>();
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
                Map<String, String> songs = songs(db);
                Map<String, byte[]> notePhotos = photos(db, photos);
                try (Cursor rows = db.rawQuery("SELECT emoId, emotion, content, createTime, isRecycled FROM Emo", null)) {
                    while (rows.moveToNext()) {
                        if (notes.size() == 50000) throw new IOException("原版备份记录过多");
                        Journal.Note note = new Journal.Note();
                        note.id = rows.getString(0).toLowerCase(Locale.ROOT);
                        note.mood = mood(rows.getString(1));
                        note.body = rows.getString(2);
                        note.created = rows.getLong(3);
                        note.updated = Math.max(note.created, exportTime);
                        note.state = rows.getInt(4) == 0 ? Journal.LIVE : Journal.TRASH;
                        note.song = songs.containsKey(note.id) ? songs.get(note.id) : "";
                        note.photo = notePhotos.get(note.id);
                        if (!note.id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                                || note.created <= 0 || note.created > 253402300799999L
                                || note.body == null || note.body.length() > Journal.MAX_BODY)
                            throw new IOException("原版备份中有无效或过长的记录");
                        notes.add(note);
                    }
                }
            } catch (android.database.sqlite.SQLiteException ex) {
                throw new IOException("无法读取此版本的原版备份数据库", ex);
            }
            return notes;
        } finally {
            dbFile.delete();
        }
    }

    private static void writeDatabase(File file, byte[] bytes) throws IOException {
        byte[] header = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
        if (bytes.length < header.length) throw new IOException("原版数据库不完整");
        for (int index = 0; index < header.length; index++) {
            if (bytes[index] != header[index]) throw new IOException("原版数据库格式无效");
        }
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(bytes); }
    }

    private static Map<String, String> songs(SQLiteDatabase db) throws IOException {
        Map<String, String> result = new HashMap<>();
        try (Cursor rows = db.rawQuery("SELECT x.emoId, s.title, s.artist FROM EmoSongCrossRef x "
                + "JOIN Song s ON x.songId = s.songId ORDER BY x.emoId, s.title", null)) {
            while (rows.moveToNext()) {
                String id = rows.getString(0).toLowerCase(Locale.ROOT);
                String artist = rows.getString(2);
                String song = rows.getString(1) + (artist.isEmpty() ? "" : " · " + artist);
                if (result.containsKey(id)) song = result.get(id) + " / " + song;
                if (song.length() > Journal.MAX_SONG) throw new IOException("原版备份包含过长的歌曲资料");
                result.put(id, song);
            }
        }
        return result;
    }

    private static Map<String, byte[]> photos(SQLiteDatabase db, Map<String, byte[]> files) throws IOException {
        Map<String, byte[]> result = new HashMap<>();
        try (Cursor rows = db.rawQuery("SELECT imageId, emoId FROM Image ORDER BY emoId, `order`", null)) {
            while (rows.moveToNext()) {
                String id = rows.getString(1).toLowerCase(Locale.ROOT);
                byte[] file = files.get(rows.getString(0));
                if (file == null || result.containsKey(id)) continue;
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(file, 0, file.length, options);
                if (options.outWidth <= 0 || options.outHeight <= 0) continue;
                options.inSampleSize = 1;
                while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1400)
                    options.inSampleSize *= 2;
                options.inJustDecodeBounds = false;
                Bitmap image = BitmapFactory.decodeByteArray(file, 0, file.length, options);
                if (image != null) {
                    try { result.put(id, Transfers.jpeg(image)); }
                    finally { image.recycle(); }
                }
            }
        }
        return result;
    }

    private static String mood(String original) {
        switch (original) {
            case "JOY": return "喜";
            case "ANGER": return "怒";
            case "WORRY": return "忧";
            case "THOUGHT": return "思";
            case "SADNESS": return "悲";
            case "FEAR": return "恐";
            case "SURPRISE": return "惊";
            default: return "";
        }
    }
}
