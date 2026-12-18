package com.ab.pocospotlight;

import java.util.List;

/**
 * One consistent, never-modified view of everything search runs over. Each shard is swapped
 * whole (SearchIndex.update), so a query reads it without locks. A null shard is not loaded yet.
 */
final class IndexSnapshot {

    static final IndexSnapshot EMPTY = new IndexSnapshot(null, null, null, null, null, null, false);

    final List<AppEntry> apps;
    final List<AppEntry> searchable;
    final List<ContactBook.Entry> contacts;
    final List<SettingEntry> settings;
    final List<ActionEntry> actions;
    /** Newest first. Null while not built, or when the corpus is over FileIndex.MEMORY_LIMIT. */
    final List<FileIndex.Entry> files;
    /** Too many files to hold: search queries the index database instead. */
    final boolean filesInDatabase;

    IndexSnapshot(List<AppEntry> apps, List<AppEntry> searchable,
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

    IndexSnapshot withApps(List<AppEntry> apps, List<AppEntry> searchable) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    IndexSnapshot withContacts(List<ContactBook.Entry> contacts) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    IndexSnapshot withSettings(List<SettingEntry> settings) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    IndexSnapshot withActions(List<ActionEntry> actions) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    IndexSnapshot withFiles(List<FileIndex.Entry> files, boolean filesInDatabase) {
        return new IndexSnapshot(apps, searchable, contacts, settings, actions, files, filesInDatabase);
    }

    /** Ready for an instant file search (from memory or the database). */
    boolean filesReady() {
        return files != null || filesInDatabase;
    }
}
