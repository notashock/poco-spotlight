package com.ab.pocospotlight.search;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Plain-JVM self-check for LiveSearch: what may be sent to Google, and which links leave the panel. */
public class LiveSearchTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final List<AppEntry> APPS = Arrays.asList(new AppEntry("WhatsApp", "com.whatsapp", null, false),
            new AppEntry("YouTube", "com.google.android.youtube", null, false));

    private static SearchItem row(String title, String subtitle, String badge) {
        SearchItem i = new SearchItem();
        i.title = title;
        i.subtitle = subtitle;
        i.badge = badge;
        return i;
    }

    private static String ask(String typed, SearchItem... found) {
        return LiveSearch.googleQuery(typed, new ArrayList<>(Arrays.asList(found)), APPS);
    }

    public static void main(String[] args) {
        SearchItem whatsapp = row("WhatsApp", "Application", "App");
        SearchItem asha = row("Asha Rao", "98765 43210", "Contact");

        // Nothing on the phone matched.
        check("nothing found", ask("lofi beats"), "lofi beats");
        check("trimmed", ask("  lofi beats "), "lofi beats");
        check("too short", ask("lo"), null);
        check("google first", ask("google lofi beats"), "lofi beats");
        check("in the middle of a sentence", ask("man in black"), "man in black");

        // Found on the phone: stays there.
        check("app", ask("whatsapp", whatsapp), null);
        check("contact", ask("asha", asha), null);
        check("mistyped contact", ask("ashrao", asha), null);
        check("contact found by number", ask("98765", asha), null);
        check("file", ask("offer letter", row("hclofferletter.pdf", "Download/", "File")), null);
        check("setting by its description", ask("wireless network", row("Wi-Fi", "Wireless network & saved networks", "Setting")), null);
        check("math", ask("12*4", row("= 48", "12*4", "Calc")), null);
        check("scattered letters are not a match", ask("lofi", row("Local File Info", "Application", "App")), "lofi");
        check("a past search is not on the phone",
                ask("lofi beats", row("Search in YouTube for \"lofi beats\"", "", "In-App")), "lofi beats");

        // Numbers and commands.
        check("phone number not in contacts", ask("98765 43210"), null);
        check("one-time code", ask("482913"), null);
        check("words with numbers", ask("iphone 17 price"), "iphone 17 price");
        check("open command", ask("open lofi"), null);

        // Google named: asked even when the phone has a match.
        check("on google", ask("asha on google", asha), "asha");
        check("in Google", ask("whatsapp in Google", whatsapp), "whatsapp");
        check("slash", ask("/google asha", asha), "asha");
        check("slash at the end", ask("asha /google", asha), "asha");
        check("slash without words", ask("/google"), null);

        // Another app named, or being typed.
        check("another app", ask("asha on whatsapp"), null);
        check("half an app name", ask("asha on wh"), null);
        check("app not typed yet", ask("asha on"), null);
        check("another app by slash", ask("/youtube cats"), null);
        check("apps still loading", LiveSearch.googleQuery("whatsapp", Collections.emptyList(), null), null);

        // Links in the panel.
        check("results stay", LiveSearch.outsideUrl("https://www.google.com/search?q=a&start=10"), null);
        check("country site stays", LiveSearch.outsideUrl("https://www.google.co.in/search?q=a"), null);
        check("consent stays", LiveSearch.outsideUrl("https://consent.google.com/ml?continue=x"), null);
        check("robot check stays", LiveSearch.outsideUrl("https://www.google.com/sorry/index?q=x"), null);
        check("site leaves", LiveSearch.outsideUrl("https://example.com/a?b=c"), "https://example.com/a?b=c");
        check("redirect unwrapped", LiveSearch.outsideUrl("https://www.google.com/url?sa=t&url=https%3A%2F%2Fexample.com%2Fa%3Fb%3Dc"),
                "https://example.com/a?b=c");
        check("redirect to a script is not unwrapped",
                LiveSearch.outsideUrl("https://www.google.com/url?q=javascript%3Aalert(1)"),
                "https://www.google.com/url?q=javascript%3Aalert(1)");
        check("maps leaves", LiveSearch.outsideUrl("https://www.google.com/maps/place/x"), "https://www.google.com/maps/place/x");
        check("look-alike host leaves", LiveSearch.outsideUrl("https://www.google.com.evil.example/search"),
                "https://www.google.com.evil.example/search");
        check("intent link leaves", LiveSearch.outsideUrl("intent://x#Intent;end"), "intent://x#Intent;end");

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All LiveSearch checks passed");
    }
}
