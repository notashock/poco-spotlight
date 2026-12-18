package com.ab.pocospotlight.index;

import com.ab.pocospotlight.search.*;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * spotlight_index.db, app-private: the saved copy of the search index, so a cold start has
 * apps, contacts and files at once instead of rebuilding them. Only IndexSync writes it.
 *
 * shortcut: no FTS table. Search matches substrings and initials ("%r%s%m%"), which FTS cannot
 * express, and FTS5 is missing from some phones' SQLite; add one if matching moves to word prefixes.
 */
public final class IndexDatabase extends SQLiteOpenHelper {

    public static final String TYPE_APP = "APP";
    public static final String TYPE_APP_SEARCH = "APP_SEARCH";
    public static final String TYPE_CONTACT = "CONTACT";
    public static final String TYPE_FILE = "FILE";
    public static final String TYPE_FOLDER = "FOLDER";

    private static final String NAME = "spotlight_index.db";
    private static final int VERSION = 1;
    private static volatile IndexDatabase sInstance;

    public static IndexDatabase get(Context ctx) {
        if (sInstance == null) {
            synchronized (IndexDatabase.class) {
                if (sInstance == null) sInstance = new IndexDatabase(ctx.getApplicationContext());
            }
        }
        return sInstance;
    }

    private IndexDatabase(Context ctx) {
        super(ctx, NAME, null, VERSION);
        setWriteAheadLoggingEnabled(true); // search reads while the writer syncs
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE items ("
                + "doc_id TEXT PRIMARY KEY,"
                + "type TEXT NOT NULL,"
                + "title TEXT NOT NULL,"
                + "title_lower TEXT NOT NULL,"
                + "compact_title TEXT,"
                + "initials TEXT,"
                + "subtitle TEXT,"
                + "intent_uri TEXT,"
                + "extra_json TEXT,"
                + "modified_at INTEGER NOT NULL DEFAULT 0,"
                + "generation_modified INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX items_type_modified ON items(type, modified_at DESC)");
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // A cache only: rebuild from the system on any schema change.
        db.execSQL("DROP TABLE IF EXISTS items");
        db.execSQL("DROP TABLE IF EXISTS meta");
        onCreate(db);
    }

    @Override
    public void onDowngrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onUpgrade(db, oldVersion, newVersion);
    }

    // ---- meta ----

    public String meta(String key) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT value FROM meta WHERE key=?", new String[]{key})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    public long metaLong(String key) {
        String v = meta(key);
        if (v == null) return 0;
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public void putMeta(String key, String value) {
        ContentValues v = new ContentValues();
        v.put("key", key);
        v.put("value", value);
        getWritableDatabase().insertWithOnConflict("meta", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public long count(String... types) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM items WHERE type IN (");
        for (int i = 0; i < types.length; i++) sql.append(i == 0 ? "?" : ",?");
        sql.append(')');
        return DatabaseUtils.longForQuery(getReadableDatabase(), sql.toString(), types);
    }

    // ---- apps ----

    /** Replaces the three app lists in one transaction. */
    public void replaceApps(List<AppEntry> apps, List<AppEntry> searchable) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("items", "type IN (?,?,?)", new String[]{TYPE_APP, TYPE_APP_SEARCH, "APP_MEDIA"}); // APP_MEDIA: rows saved by 8.9
            insertApps(db, TYPE_APP, apps);
            insertApps(db, TYPE_APP_SEARCH, searchable);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static void insertApps(SQLiteDatabase db, String type, List<AppEntry> list) {
        if (list == null) return;
        int i = 0;
        for (AppEntry a : list) {
            ContentValues v = new ContentValues();
            String intentUri = a.launchIntent != null ? a.launchIntent.toUri(Intent.URI_INTENT_SCHEME) : null;
            // Position keeps the builder's order (priority / alphabetical); doc_id must be unique per row.
            v.put("doc_id", type + ":" + i + ":" + a.packageName);
            v.put("type", type);
            v.put("title", a.title);
            v.put("title_lower", a.titleLower);
            v.put("initials", a.initials);
            v.put("subtitle", a.packageName);
            v.put("intent_uri", intentUri);
            try {
                JSONObject x = new JSONObject();
                x.put("u", a.canUninstall);
                if (a.searchUrlTemplate != null) x.put("t", a.searchUrlTemplate);
                v.put("extra_json", x.toString());
            } catch (Exception ignored) {
            }
            v.put("modified_at", i++);
            db.insert("items", null, v);
        }
    }

    /** One saved app list, or null if none was saved. An unreadable row drops the whole list (rebuilt anyway). */
    public List<AppEntry> loadApps(String type) throws Exception {
        List<AppEntry> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT title, subtitle, intent_uri, extra_json FROM items WHERE type=? ORDER BY modified_at",
                new String[]{type})) {
            while (c.moveToNext()) {
                String uri = c.getString(2);
                Intent intent = uri != null ? Intent.parseUri(uri, Intent.URI_INTENT_SCHEME) : null;
                JSONObject x = new JSONObject(c.isNull(3) ? "{}" : c.getString(3));
                out.add(new AppEntry(c.getString(0), c.getString(1), intent, x.optBoolean("u"),
                        x.has("t") ? x.getString("t") : null));
            }
        }
        return out.isEmpty() ? null : out;
    }

    // ---- contacts ----

    public void replaceContacts(List<ContactBook.Entry> contacts) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("items", "type=?", new String[]{TYPE_CONTACT});
            int i = 0;
            for (ContactBook.Entry e : contacts) {
                ContentValues v = new ContentValues();
                v.put("doc_id", "contact:" + i + ":" + e.contactId);
                v.put("type", TYPE_CONTACT);
                v.put("title", e.displayName);
                v.put("title_lower", e.displayNameLower);
                v.put("initials", e.initials);
                v.put("subtitle", e.phone);
                try {
                    JSONObject x = new JSONObject();
                    x.put("c", e.contactId);
                    x.put("w", e.whatsappDataId);
                    if (e.waNumber != null) x.put("n", e.waNumber);
                    x.put("d", e.lastDialed);
                    v.put("extra_json", x.toString());
                } catch (Exception ignored) {
                }
                v.put("modified_at", i++);
                db.insert("items", null, v);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public List<ContactBook.Entry> loadContacts() throws Exception {
        List<ContactBook.Entry> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT title, subtitle, extra_json FROM items WHERE type=? ORDER BY modified_at",
                new String[]{TYPE_CONTACT})) {
            while (c.moveToNext()) {
                JSONObject x = new JSONObject(c.isNull(2) ? "{}" : c.getString(2));
                ContactBook.Entry e = new ContactBook.Entry(x.getLong("c"), c.getString(0),
                        c.isNull(1) ? "" : c.getString(1), x.optLong("w"));
                e.waNumber = x.has("n") ? x.getString("n") : null;
                e.lastDialed = x.optLong("d");
                out.add(e);
            }
        }
        return out;
    }

    // ---- files ----

    private static final String FILE_COLS = "doc_id, title, subtitle, extra_json, modified_at, generation_modified, type";

    /** Inserts or replaces files and deletes the given MediaStore ids, in one transaction. */
    public void writeFiles(Collection<FileIndex.Entry> changed, Collection<Long> deleted) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (FileIndex.Entry e : changed) {
                ContentValues v = new ContentValues();
                v.put("doc_id", "file:" + e.mediaId);
                v.put("type", e.isDir ? TYPE_FOLDER : TYPE_FILE);
                v.put("title", e.name);
                v.put("title_lower", e.nameLower);
                v.put("compact_title", SearchMatcher.stripSeparators(e.nameLower));
                v.put("subtitle", e.relPath);
                try {
                    JSONObject x = new JSONObject();
                    if (e.mime != null) x.put("m", e.mime);
                    if (e.path != null) x.put("p", e.path);
                    v.put("extra_json", x.toString());
                } catch (Exception ignored) {
                }
                v.put("modified_at", e.dateModified);
                v.put("generation_modified", e.generation);
                db.insertWithOnConflict("items", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            if (deleted != null) {
                for (Long id : deleted) db.delete("items", "doc_id=?", new String[]{"file:" + id});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void clearFiles() {
        getWritableDatabase().delete("items", "type IN (?,?)", new String[]{TYPE_FILE, TYPE_FOLDER});
    }

    /** Every saved MediaStore id. */
    public List<Long> fileIds() {
        List<Long> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT doc_id FROM items WHERE type IN (?,?)", new String[]{TYPE_FILE, TYPE_FOLDER})) {
            while (c.moveToNext()) out.add(Long.parseLong(c.getString(0).substring(5)));
        }
        return out;
    }

    /** All saved files, newest first. */
    public List<FileIndex.Entry> loadFiles() throws Exception {
        return readFiles(getReadableDatabase().rawQuery(
                "SELECT " + FILE_COLS + " FROM items WHERE type IN (?,?) ORDER BY modified_at DESC",
                new String[]{TYPE_FILE, TYPE_FOLDER}));
    }

    /** Large-library search: the newest files whose name matches any LIKE pattern. */
    public List<FileIndex.Entry> searchFiles(List<String> likePatterns, int limit) throws Exception {
        StringBuilder sql = new StringBuilder("SELECT " + FILE_COLS + " FROM items WHERE type IN (?,?) AND (");
        List<String> args = new ArrayList<>();
        args.add(TYPE_FILE);
        args.add(TYPE_FOLDER);
        for (int i = 0; i < likePatterns.size(); i++) {
            sql.append(i == 0 ? "" : " OR ").append("title_lower LIKE ?");
            args.add(likePatterns.get(i).toLowerCase(java.util.Locale.ROOT));
        }
        sql.append(") ORDER BY modified_at DESC LIMIT ").append(limit);
        return readFiles(getReadableDatabase().rawQuery(sql.toString(), args.toArray(new String[0])));
    }

    private static List<FileIndex.Entry> readFiles(Cursor c) throws Exception {
        List<FileIndex.Entry> out = new ArrayList<>();
        try {
            while (c.moveToNext()) {
                JSONObject x = new JSONObject(c.isNull(3) ? "{}" : c.getString(3));
                out.add(new FileIndex.Entry(
                        Long.parseLong(c.getString(0).substring(5)),
                        c.getString(1),
                        x.has("m") ? x.getString("m") : null,
                        c.isNull(2) ? null : c.getString(2),
                        x.has("p") ? x.getString("p") : null,
                        TYPE_FOLDER.equals(c.getString(6)),
                        c.getLong(4),
                        c.getLong(5)));
            }
        } finally {
            c.close();
        }
        return out;
    }

    /** Idle upkeep: lets SQLite refresh its query statistics. */
    public void optimize() {
        // rawQuery, not execSQL: some SQLite builds return a row from PRAGMA, which execSQL rejects.
        try (Cursor c = getWritableDatabase().rawQuery("PRAGMA optimize", null)) {
            c.moveToFirst();
        }
    }
}
