package com.ab.pocospotlight.index;

import com.ab.pocospotlight.search.*;

import java.util.List;

/**
 * One consistent, never-modified view of everything search runs over. Each shard is swapped
 * whole (SearchIndex.update), so a query reads it without locks. A null shard is not loaded yet.
 */
public final class IndexSnapshot {

    public static final IndexSnapshot EMPTY = new IndexSnapshot(null, null, null, null, null, null, false);

    public final List<AppEntry> apps;
    public final List<AppEntry> searchable;
    public final List<ContactBook.Entry> contacts;
    public final List<SettingEntry> settings;
    public final List<ActionEntry> actions;
    /** Newest first. Null while not built, or when the corpus is over FileIndex.MEMORY_LIMIT. */
    public final List<FileIndex.Entry> files;
    /** Too many files to hold: search queries the index database instead. */
    public final boolean filesInDatabase;

    public IndexSnapshot(List<AppEntry> apps, List<AppEntry> searchable,
                  List<ContactBook.Entry> contacts, List<SettingEntry> settings, List<ActionEntry> actions,
                  List<FileIndex.Entry> files, boolean filesInDatabase) {
        this.apps = apps;
        this.searchable = searchable;
        this.contacts = contacts;
        this.settings = settings;
        this.actions = actions;
        this.files = files;
        this.filesInDatabase = filesInDatabase;
    }

    public IndexSnapshot withApps(List<AppEntry> apps, List<AppEntry> searchable) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    public IndexSnapshot withContacts(List<ContactBook.Entry> contacts) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    public IndexSnapshot withSettings(List<SettingEntry> settings) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    public IndexSnapshot withActions(List<ActionEntry> actions) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    public IndexSnapshot withFiles(List<FileIndex.Entry> files, boolean filesInDatabase) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    /** Ready for an instant file search (from memory or the database). */
    public boolean filesReady() {
        return files != null || filesInDatabase;
    }
}
