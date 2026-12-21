package com.ab.pocospotlight.search;

import com.ab.pocospotlight.*;
import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.health.*;

import static com.ab.pocospotlight.search.SearchMatcher.*;
import android.app.SearchManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.ContactsContract;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Android side of search: contact and MediaStore queries, file helpers, and the Intents behind
 * rows that SearchRanker leaves as data ("Search in" and web rows).
 */
public final class DeviceSearch {

    /** Builds the Intent (and web icon) for rows SearchRanker described but did not build. */
    public static void attachIntents(Context ctx, List<SearchItem> items) {
        for (SearchItem item : items) {
            if (item.intent != null || item.searchText == null) continue;
            if (item.searchApp != null) {
                item.intent = buildInAppSearchIntent(item.searchApp, item.searchText);
            } else if ("Web".equals(item.badge)) {
                item.intent = buildGoogleIntent(ctx, item.searchText);
                if (item.icon == null) item.icon = ctx.getDrawable(R.drawable.ic_web);
            }
        }
    }

    public static boolean isInsideAndroidFolder(String relPath, String filePath) {
        if (relPath != null) {
            String r = relPath.toLowerCase(Locale.ROOT);
            if (r.equals("android") || r.startsWith("android/")) {
                return true;
            }
        }
        if (filePath != null) {
            String p = filePath.toLowerCase(Locale.ROOT);
            if (p.contains("/android/") || p.endsWith("/android")) {
                return true;
            }
        }
        return false;
    }

    public static String normalizeFolderKey(String relPath, String filePath) {
        if (relPath != null && !relPath.isEmpty()) {
            return relPath.toLowerCase(Locale.ROOT);
        }
        if (filePath != null) {
            int slash = filePath.lastIndexOf('/');
            if (slash > 0) {
                return filePath.substring(0, slash + 1).toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    public static int pickFileIconRes(String fileName, String mime) {
        String lower = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        String m = mime != null ? mime.toLowerCase(Locale.ROOT) : "";
        if (lower.endsWith(".pdf") || m.equals("application/pdf")) {
            return R.drawable.ic_file_pdf;
        }
        if (m.startsWith("image/") || lower.endsWith(".png") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".gif")) {
            return R.drawable.ic_file_image;
        }
        if (m.startsWith("video/") || lower.endsWith(".mp4") || lower.endsWith(".mkv")
                || lower.endsWith(".mov") || lower.endsWith(".webm")) {
            return R.drawable.ic_file_video;
        }
        if (m.startsWith("audio/") || lower.endsWith(".mp3") || lower.endsWith(".wav")
                || lower.endsWith(".m4a") || lower.endsWith(".flac") || lower.endsWith(".ogg")) {
            return R.drawable.ic_file_audio;
        }
        if (lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z")
                || lower.endsWith(".tar") || lower.endsWith(".gz") || lower.endsWith(".apk")) {
            return R.drawable.ic_file_archive;
        }
        if (m.startsWith("text/") || lower.endsWith(".doc") || lower.endsWith(".docx")
                || lower.endsWith(".xls") || lower.endsWith(".xlsx") || lower.endsWith(".ppt")
                || lower.endsWith(".pptx") || lower.endsWith(".txt") || lower.endsWith(".csv")
                || lower.endsWith(".md") || lower.endsWith(".json")) {
            return R.drawable.ic_file_doc;
        }
        return R.drawable.ic_file_generic;
    }

    public static String resolveMimeType(String fileName, String mediaMime) {
        if (mediaMime != null && !mediaMime.isEmpty() && !"application/octet-stream".equals(mediaMime)) {
            return mediaMime;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot < fileName.length() - 1) {
            String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mapped != null && !mapped.isEmpty()) {
                return mapped;
            }
        }
        return "*/*";
    }

    public static Intent buildFolderIntent(String folderPath) {
        try {
            String extRoot = Environment.getExternalStorageDirectory().getAbsolutePath();
            String rel = folderPath.startsWith(extRoot) ? folderPath.substring(extRoot.length()) : folderPath;
            if (rel.startsWith("/")) rel = rel.substring(1);
            Uri docUri = DocumentsContract.buildDocumentUri(
                    EXTERNAL_DOCUMENTS, "primary:" + rel);
            Intent i = new Intent(Intent.ACTION_VIEW, docUri);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return i;
        } catch (Exception e) {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse("file://" + folderPath), "resource/folder");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return i;
        }
    }

    public static Intent buildInAppSearchIntent(AppEntry app, String query) {
        if (app.searchUrlTemplate != null) {
            Intent i = new Intent(Intent.ACTION_VIEW,
                    Uri.parse(app.searchUrlTemplate.replace("%s", Uri.encode(query))));
            i.setPackage(app.packageName);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return i;
        }
        Intent i = new Intent(app.launchIntent);
        i.putExtra(SearchManager.QUERY, query);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    public static List<SearchItem> searchContactsInMemory(List<ContactBook.Entry> all, String query, String qLower,
                                                    List<String> qVariants, int limit) {
        List<SearchItem> out = new ArrayList<>();
        for (ContactBook.Match m : ContactBook.search(all, query, qVariants)) {
            ContactBook.Entry e = m.shown;
            Uri contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, String.valueOf(e.contactId));
            SearchItem item = new SearchItem();
            item.title = e.displayName;
            item.subtitle = (e.phone != null ? e.phone : "") + (m.numberCount > 1 ? "  \u2022  " + m.numberCount + " numbers" : "");
            item.badge = "Contact";
            item.contactUri = contactUri;
            item.contactPhone = e.phone;
            item.waNumber = m.whatsApp != null ? m.whatsApp.waNumber : null;
            item.waDataId = m.whatsApp != null ? Math.max(0, m.whatsApp.whatsappDataId) : 0;
            item.iconResId = R.drawable.ic_contact;
            item.intent = new Intent(Intent.ACTION_VIEW, contactUri);
            item.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            item.score = computeRankScore(m.score, 200, SearchMemory.learned().contactBoost(qLower, e.displayNameLower, String.valueOf(e.contactId)));
            out.add(item);
        }
        Collections.sort(out, Comparator.comparingInt(a -> a.score));
        if (out.size() > limit) {
            out.subList(limit, out.size()).clear();
        }
        return out;
    }

    /** The full row (call and WhatsApp buttons) of one contact from the in-memory list, or null. */
    static SearchItem contactRow(List<ContactBook.Entry> all, String contactId) {
        List<ContactBook.Entry> numbers = ContactBook.withId(all, contactId);
        if (numbers.isEmpty()) return null;
        String name = numbers.get(0).displayName, lower = numbers.get(0).displayNameLower;
        List<SearchItem> rows = searchContactsInMemory(numbers, name, lower, Collections.singletonList(lower), 1);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public static String contactId(SearchItem item) {
        Uri uri = item.contactUri != null ? item.contactUri : item.intent != null ? item.intent.getData() : null;
        return uri != null ? uri.getLastPathSegment() : null;
    }

    /**
     * The row for something opened earlier, or null when it is gone. Contacts get their current name and buttons.
     * Removed apps are already out of the recents (RemovedApps).
     */
    static SearchItem currentRow(RecentItems.Entry r, SearchItem saved, List<ContactBook.Entry> contacts) {
        // Not loaded yet, or no permission: nothing to check against, so keep the saved row.
        if (r.isContact()) return contacts == null || contacts.isEmpty() ? saved : contactRow(contacts, contactId(saved));
        return !r.isFile() || fileStillThere(saved.intent) ? saved : null;
    }

    /** The newest file (not a folder or hidden) in the in-memory index, or null. Never scans storage. */
    static SearchItem newestFile(List<FileIndex.Entry> newestFirst) {
        if (newestFirst == null) return null;
        for (FileIndex.Entry e : newestFirst.subList(0, Math.min(FileIndex.CANDIDATES, newestFirst.size()))) {
            if (e.isDir || e.name.startsWith(".")) continue;
            List<SearchItem> row = fileItems(Collections.singletonList(e), "", Collections.singletonList(""), 1, true);
            if (!row.isEmpty()) return row.get(0);
        }
        return null;
    }

    /** False when a saved file row points at a file that is gone. Links that carry no path count as present. */
    static boolean fileStillThere(Intent open) {
        Uri uri = open.getData();
        if (uri == null) return true;
        String path = null;
        if (SpotlightFileProvider.AUTHORITY.equals(uri.getAuthority())) path = uri.getQueryParameter("path");
        else if ("file".equals(uri.getScheme())) path = uri.getPath();
        else if (EXTERNAL_DOCUMENTS.equals(uri.getAuthority())) {
            path = folderPath(uri.getLastPathSegment(), Environment.getExternalStorageDirectory().getPath());
        }
        return path == null || new File(path).exists();
    }

    private static final String EXTERNAL_DOCUMENTS = "com.android.externalstorage.documents";

    /** "primary:Download/x" (see buildFolderIntent) to its path; null when it is not on the main storage. */
    static String folderPath(String documentId, String storageRoot) {
        if (documentId == null || !documentId.startsWith("primary:") || documentId.startsWith("primary:storage/")) return null;
        return storageRoot + "/" + documentId.substring("primary:".length());
    }

    public static List<SearchItem> queryContacts(Context ctx, String query, String qLower, List<String> qVariants, int limit) {
        List<SearchItem> out = new ArrayList<>();
        Set<String> seenContacts = new HashSet<>();
        Cursor c = null;
        try {
            // Build OR clause across number-word variants + phone number (including stripped digits)
            StringBuilder where = new StringBuilder();
            List<String> args = new ArrayList<>();
            for (String v : qVariants) {
                if (where.length() > 0) where.append(" OR ");
                where.append(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME).append(" LIKE ?");
                args.add(buildLikePattern(v));
            }
            String digitsOnly = stripDigitsAndSpaces(query);
            if (!digitsOnly.isEmpty()) {
                where.append(" OR ").append(ContactsContract.CommonDataKinds.Phone.NUMBER).append(" LIKE ?");
                args.add(buildLikePattern(digitsOnly));
            } else {
                where.append(" OR ").append(ContactsContract.CommonDataKinds.Phone.NUMBER).append(" LIKE ?");
                args.add("%" + query + "%");
            }

            c = ctx.getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    where.toString(),
                    args.toArray(new String[0]),
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            );
            if (c != null) {
                // Rank every row: the loose LIKE plus A-Z order would otherwise drop the best matches.
                while (c.moveToNext()) {
                    long contactId = c.getLong(0);
                    String name = c.getString(1);
                    String number = c.getString(2);
                    if (name == null) continue;
                    String numDigits = stripDigitsAndSpaces(number);
                    String dedupeKey = contactId + "|" + numDigits;
                    if (!seenContacts.add(dedupeKey)) continue;

                    String nameLower = name.toLowerCase(Locale.ROOT);
                    int s = scoreMatchVariants(nameLower, extractInitials(nameLower), qVariants);
                    if (s < 0 && !digitsOnly.isEmpty() && numDigits.contains(digitsOnly)) {
                        s = numDigits.startsWith(digitsOnly) ? 1 : 2;
                    }
                    if (s < 0) s = 4;

                    Uri contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, String.valueOf(contactId));
                    SearchItem item = new SearchItem();
                    item.title = name;
                    item.subtitle = number != null ? number : "";
                    item.badge = "Contact";
                    item.contactUri = contactUri;
                    item.contactPhone = number;
                    item.iconResId = R.drawable.ic_contact;
                    item.intent = new Intent(Intent.ACTION_VIEW, contactUri);
                    item.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    item.score = computeRankScore(s, 200, SearchMemory.learned().contactBoost(qLower, nameLower, String.valueOf(contactId)));
                    out.add(item);
                }
            }
            Collections.sort(out, Comparator.comparingInt(a -> a.score));
            if (out.size() > limit) {
                out.subList(limit, out.size()).clear();
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    /**
     * Files matching the query, best first. Rows come from the local index (memory, or its database
     * for big libraries) when it is on and loaded, else from MediaStore as before; scoring is the same.
     */
    public static List<SearchItem> queryStorageFiles(Context ctx, String query, String qLower, List<String> qVariants, int limit,
                                               android.os.CancellationSignal cancel) {
        long t0 = android.os.SystemClock.uptimeMillis();
        List<String> patterns = new ArrayList<>(qVariants.size());
        for (String v : qVariants) patterns.add(buildFileLikePattern(v));
        List<FileIndex.Entry> rows = null;
        int source = 2;
        if (IndexSync.isActive()) {
            try {
                IndexSnapshot snap = SearchIndex.snap();
                if (snap.files != null) {
                    rows = FileIndex.candidates(snap.files, patterns, FileIndex.CANDIDATES);
                    source = 0;
                } else if (snap.filesInDatabase) {
                    rows = IndexDatabase.get(ctx).searchFiles(patterns, FileIndex.CANDIDATES);
                    source = 1;
                }
            } catch (Throwable t) {
                DebugLog.e("search", "index file search failed, using MediaStore", t);
                rows = null;
                source = 2;
            }
        }
        if (rows == null) rows = mediaStoreFiles(ctx, patterns, cancel);
        List<SearchItem> out = fileItems(rows, qLower, qVariants, limit, source != 2);
        IndexSync.noteFileSearch(source, android.os.SystemClock.uptimeMillis() - t0);
        return out;
    }

    /** The newest 24 matching rows straight from MediaStore (the pre-index path). */
    private static List<FileIndex.Entry> mediaStoreFiles(Context ctx, List<String> patterns,
                                                         android.os.CancellationSignal cancel) {
        List<FileIndex.Entry> out = new ArrayList<>();
        Cursor c = null;
        final int queryLimit = FileIndex.CANDIDATES;
        try {
            Uri filesUri = MediaStore.Files.getContentUri("external");
            String[] projection = new String[]{
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.MIME_TYPE,
                    MediaStore.Files.FileColumns.RELATIVE_PATH,
                    MediaStore.Files.FileColumns.DATA
            };
            StringBuilder nameOr = new StringBuilder("(");
            List<String> selArgsList = new ArrayList<>();
            for (int i = 0; i < patterns.size(); i++) {
                if (i > 0) nameOr.append(" OR ");
                nameOr.append(MediaStore.Files.FileColumns.DISPLAY_NAME).append(" LIKE ?");
                selArgsList.add(patterns.get(i));
            }
            nameOr.append(") AND (")
                    .append(MediaStore.Files.FileColumns.RELATIVE_PATH).append(" IS NULL OR ")
                    .append(MediaStore.Files.FileColumns.RELATIVE_PATH).append(" NOT LIKE ?)");
            selArgsList.add("Android/%");
            String selection = nameOr.toString();
            String[] selArgs = selArgsList.toArray(new String[0]);

            if (Build.VERSION.SDK_INT >= 30) {
                Bundle args = new Bundle();
                args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection);
                args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selArgs);
                args.putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,
                        new String[]{MediaStore.Files.FileColumns.DATE_MODIFIED});
                args.putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,
                        ContentResolver.QUERY_SORT_DIRECTION_DESCENDING);
                args.putInt(ContentResolver.QUERY_ARG_LIMIT, queryLimit);
                c = ctx.getContentResolver().query(filesUri, projection, args, cancel);
            } else {
                c = ctx.getContentResolver().query(
                        filesUri, projection, selection, selArgs,
                        MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC LIMIT " + queryLimit, cancel);
            }
            if (c != null) {
                while (c.moveToNext()) {
                    String name = c.getString(1);
                    if (name == null || name.isEmpty()) continue;
                    String filePath = c.getString(4);
                    boolean isDir = filePath != null && !filePath.isEmpty() && new File(filePath).isDirectory();
                    out.add(new FileIndex.Entry(c.getLong(0), name, c.getString(2), c.getString(3), filePath, isDir, 0, 0));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    // fromIndex: rows may be up to a few seconds stale, so a file deleted since the last sync is skipped.
    private static List<SearchItem> fileItems(List<FileIndex.Entry> rows, String qLower, List<String> qVariants, int limit,
                                              boolean fromIndex) {
        List<SearchItem> out = new ArrayList<>();
        try {
            Uri filesUri = MediaStore.Files.getContentUri("external");
            List<String> recentFolders = SearchMemory.recentFolders();
            for (FileIndex.Entry row : rows) {
                long id = row.mediaId;
                String name = row.name;
                String mime = row.mime;
                String relPath = row.relPath;
                String filePath = row.path;
                if (isInsideAndroidFolder(relPath, filePath)) continue;

                File localFile = (filePath != null && !filePath.isEmpty()) ? new File(filePath) : null;
                boolean isDir = row.isDir;
                if (fromIndex && localFile != null && !localFile.exists()) continue;

                Uri mediaUri = ContentUris.withAppendedId(filesUri, id);
                Intent viewIntent;
                int iconRes;
                String badge;
                if (isDir) {
                    badge = "Folder";
                    iconRes = R.drawable.ic_folder;
                    viewIntent = buildFolderIntent(filePath);
                } else {
                    String resolvedMime = resolveMimeType(name, mime);
                    Uri openUri;
                    if (localFile != null && localFile.canRead()) {
                        openUri = SpotlightFileProvider.getUriForPath(filePath);
                    } else if (resolvedMime.startsWith("image/")) {
                        openUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                    } else if (resolvedMime.startsWith("video/")) {
                        openUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                    } else if (resolvedMime.startsWith("audio/")) {
                        openUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
                    } else {
                        openUri = mediaUri;
                    }
                    viewIntent = new Intent(Intent.ACTION_VIEW);
                    viewIntent.setDataAndType(openUri, resolvedMime);
                    viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    iconRes = pickFileIconRes(name, resolvedMime);
                    badge = null;
                }

                String folderKey = normalizeFolderKey(relPath, filePath);
                String nameLower = name.toLowerCase(Locale.ROOT);
                int s = scoreMatchVariants(nameLower, "", qVariants);
                int matchScore = (s >= 0) ? s : 5;
                int recentIdx = (recentFolders != null && folderKey != null) ? recentFolders.indexOf(folderKey) : -1;
                if (badge == null) {
                    badge = (recentIdx == 0) ? "Recent" : "File";
                }
                int learned = SearchMemory.learned().boost(qLower, nameLower, badge);

                SearchItem item = new SearchItem();
                item.title = name;
                item.subtitle = (relPath != null && !relPath.isEmpty()) ? relPath : (isDir ? filePath : "Storage");
                item.badge = badge;
                item.folderKey = folderKey;
                item.filePath = filePath;
                item.mediaUri = mediaUri;
                item.isDirectory = isDir;
                item.iconResId = iconRes;
                item.intent = viewIntent;
                int catWeight = (recentIdx >= 0) ? (400 + recentIdx * 10) : (isDir ? 480 : 500);
                item.score = computeRankScore(matchScore, catWeight, learned);
                out.add(item);
            }
            Collections.sort(out, Comparator.comparingInt(a -> a.score));
            if (out.size() > limit) {
                out.subList(limit, out.size()).clear();
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static Intent buildGoogleIntent(Context ctx, String query) {
        Intent googleApp = new Intent(Intent.ACTION_WEB_SEARCH);
        googleApp.setPackage("com.google.android.googlequicksearchbox");
        googleApp.putExtra(SearchManager.QUERY, query);
        googleApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (ctx.getPackageManager().resolveActivity(googleApp, 0) != null) {
            return googleApp;
        }
        Uri uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(query));
        Intent i = new Intent(Intent.ACTION_VIEW, uri);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    private DeviceSearch() {}
}
