package com.ab.pocospotlight.index;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.CallLog;
import android.provider.ContactsContract;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads the address book, WhatsApp's contact rows and the call log into ContactBook entries. */
public final class ContactDirectory {

    public static List<ContactBook.Entry> load(Context ctx) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return new ArrayList<>();
        }
        ContentResolver cr = ctx.getContentResolver();
        ContactBook.Builder book = new ContactBook.Builder();
        try (Cursor c = cr.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                },
                null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
            while (c != null && c.moveToNext()) book.addPhone(c.getLong(0), c.getString(1), c.getString(2));
        } catch (Exception ignored) {
        }
        try (Cursor c = cr.query(
                ContactsContract.Data.CONTENT_URI,
                new String[]{
                        ContactsContract.Data._ID,
                        ContactsContract.Data.CONTACT_ID,
                        ContactsContract.Data.DISPLAY_NAME,
                        ContactsContract.Data.DATA1
                },
                ContactsContract.Data.MIMETYPE + " = ?",
                new String[]{"vnd.android.cursor.item/vnd.com.whatsapp.profile"},
                null)) {
            while (c != null && c.moveToNext()) {
                book.addWhatsApp(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3));
            }
        } catch (Exception ignored) {
        }
        return book.build(lastDialed(ctx));
    }

    // Most recent outgoing call per number; empty without call-log access.
    private static Map<String, Long> lastDialed(Context ctx) {
        Map<String, Long> out = new HashMap<>();
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return out;
        try (Cursor c = ctx.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls.NUMBER, CallLog.Calls.DATE},
                CallLog.Calls.TYPE + " = " + CallLog.Calls.OUTGOING_TYPE, null,
                CallLog.Calls.DATE + " DESC")) {
            int n = 0;
            while (c != null && c.moveToNext() && n++ < 3000) {
                out.putIfAbsent(ContactBook.phoneTail(c.getString(0)), c.getLong(1));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private ContactDirectory() {}
}
