package com.ab.pocospotlight.index;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Plain-JVM self-check for ContactBook: merging rows and picking the number to show. */
public class ContactBookTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static List<ContactBook.Match> find(List<ContactBook.Entry> all, String q) {
        return ContactBook.search(all, q, Arrays.asList(q));
    }

    public static void main(String[] args) {
        check("tail strips country code", ContactBook.phoneTail("+91 98765-43210"), "9876543210");
        check("tail keeps short", ContactBook.phoneTail("100"), "100");

        // Same number twice keeps the +country spelling; WhatsApp number joins by tail.
        ContactBook.Builder b = new ContactBook.Builder();
        b.addPhone(1, "Asha Rao", "09876543210");
        b.addPhone(1, "Asha Rao", "+919876543210");
        b.addPhone(1, "Asha Rao", "0801234567");
        b.addWhatsApp(77, 1, "Asha Rao", "919876543210@s.whatsapp.net");
        List<ContactBook.Entry> all = b.build(new HashMap<>());
        check("deduped numbers", all.size(), 2);
        check("kept + spelling", all.get(0).phone, "+919876543210");
        check("wa joined", all.get(0).waNumber, "919876543210");
        check("other number not on wa", all.get(1).waNumber, null);

        // One row per person; with nothing dialled the WhatsApp number is shown.
        List<ContactBook.Match> m = find(all, "asha");
        check("one row", m.size(), 1);
        check("count", m.get(0).numberCount, 2);
        check("shows wa number", m.get(0).shown.phone, "+919876543210");

        // Last dialled beats WhatsApp; the WhatsApp row is still offered.
        Map<String, Long> dialed = new HashMap<>();
        dialed.put("0801234567", 500L);
        ContactBook.Builder b2 = new ContactBook.Builder();
        b2.addPhone(1, "Asha Rao", "+919876543210");
        b2.addPhone(1, "Asha Rao", "0801234567");
        b2.addWhatsApp(77, 1, "Asha Rao", "919876543210@s.whatsapp.net");
        m = find(b2.build(dialed), "asha");
        check("shows last dialled", m.get(0).shown.phone, "0801234567");
        check("wa from other number", m.get(0).whatsApp.waNumber, "919876543210");

        // A typed number wins over everything.
        m = find(b2.build(dialed), "98765");
        check("typed number shown", m.get(0).shown.phone, "+919876543210");

        // WhatsApp-only number is still listed.
        ContactBook.Builder b3 = new ContactBook.Builder();
        b3.addPhone(2, "Ravi", "0801111111");
        b3.addWhatsApp(9, 2, "Ravi", "447700900123@s.whatsapp.net");
        check("wa-only listed", b3.build(new HashMap<>()).size(), 2);

        check("no match", find(all, "zzz").size(), 0);

        check("deleted contact: no numbers", ContactBook.withId(all, "999999").size(), 0);

        List<ContactBook.Entry> calls = java.util.Arrays.asList(new ContactBook.Entry(1, "A", "1", 0),
                new ContactBook.Entry(2, "B", "2", 0), new ContactBook.Entry(3, "C", "3", 0));
        check("nobody called", ContactBook.lastCalled(calls) == null, true);
        check("found by id", ContactBook.withId(calls, "2").get(0).displayName, "B");
        calls.get(1).lastDialed = 200;
        calls.get(2).lastDialed = 100;
        check("last called", ContactBook.lastCalled(calls).displayName, "B");

        if (failures > 0) {
            System.out.println(failures + " ContactBook check(s) failed");
            System.exit(1);
        }
        System.out.println("All ContactBook checks passed");
    }
}
