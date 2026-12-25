package com.ab.pocospotlight.update;

import com.ab.pocospotlight.update.UpdatePolicy.Step;

public class UpdatePolicyTest {
    private static final String SHA = "7fa7ab194224a51d54b48a441c8f0c9f1e74ff0253dd18589773a3d40c436045";
    private static final String URL = UpdatePolicy.DOWNLOAD_PREFIX + "v1.4.0/SpotlightSearch.apk";
    private static final String PKG = "com.ab.pocospotlight";

    public static void main(String[] args) {
        // Versions compare as numbers, not text.
        expect("1.4.0 over 1.3.1", UpdatePolicy.isNewer("v1.4.0", "1.3.1"), true);
        expect("1.10 over 1.9", UpdatePolicy.isNewer("v1.10.0", "1.9.0"), true);
        expect("same", UpdatePolicy.isNewer("v1.3.1", "1.3.1"), false);
        expect("older", UpdatePolicy.isNewer("v1.3.0", "1.3.1"), false);
        expect("1.4 equals 1.4.0", UpdatePolicy.isNewer("v1.4", "1.4.0"), false);
        for (String odd : new String[]{null, "", "nightly", "v2.0.0-beta", "v", "2..0", "v99999999999"}) {
            expect("odd tag " + odd, UpdatePolicy.isNewer(odd, "1.3.1"), false);
        }

        // decide(tag, installed, manual, canInstall, noticed, blocked)
        expect("up to date", UpdatePolicy.decide("v1.3.1", "1.3.1", true, true, null, null), Step.UP_TO_DATE);
        expect("automatic", UpdatePolicy.decide("v1.4.0", "1.3.1", false, true, null, null), Step.INSTALL);
        expect("no permission", UpdatePolicy.decide("v1.4.0", "1.3.1", false, false, null, null), Step.ASK_PERMISSION);
        expect("told once", UpdatePolicy.decide("v1.4.0", "1.3.1", false, false, "v1.4.0", null), Step.WAIT);
        expect("told, now allowed", UpdatePolicy.decide("v1.4.0", "1.3.1", false, true, "v1.4.0", null), Step.INSTALL);
        expect("declined", UpdatePolicy.decide("v1.4.0", "1.3.1", false, true, null, "v1.4.0"), Step.WAIT);
        expect("declined, then tapped", UpdatePolicy.decide("v1.4.0", "1.3.1", true, true, null, "v1.4.0"), Step.INSTALL);
        expect("declined, next release", UpdatePolicy.decide("v1.4.1", "1.3.1", false, true, null, "v1.4.0"), Step.INSTALL);

        expect("asset fine", UpdatePolicy.rejectAsset(URL, 234_628, "sha256:" + SHA), null);
        expect("other repo", UpdatePolicy.rejectAsset("https://github.com/x/y/releases/download/v1/SpotlightSearch.apk",
                234_628, "sha256:" + SHA), "unexpected download address");
        expect("plain http", UpdatePolicy.rejectAsset(URL.replace("https", "http"), 234_628, "sha256:" + SHA),
                "unexpected download address");
        expect("path trick", UpdatePolicy.rejectAsset(UpdatePolicy.DOWNLOAD_PREFIX + "../../a.apk", 234_628, "sha256:" + SHA),
                "unexpected download address");
        expect("empty file", UpdatePolicy.rejectAsset(URL, 0, "sha256:" + SHA), "unexpected file size");
        expect("huge file", UpdatePolicy.rejectAsset(URL, UpdatePolicy.MAX_APK_BYTES + 1, "sha256:" + SHA), "unexpected file size");
        expect("no digest", UpdatePolicy.rejectAsset(URL, 234_628, null), "no checksum on the release");

        expect("apk fine", UpdatePolicy.rejectApk("sha256:" + SHA, SHA, PKG, PKG, 94, 95), null);
        expect("damaged", UpdatePolicy.rejectApk("sha256:" + SHA, SHA.replace('7', '8'), PKG, PKG, 94, 95),
                "the download doesn't match its checksum");
        expect("not an apk", UpdatePolicy.rejectApk("sha256:" + SHA, SHA, PKG, null, 94, 0), "the file is not Spotlight");
        expect("same build", UpdatePolicy.rejectApk("sha256:" + SHA, SHA, PKG, PKG, 94, 94), "its build 94 is not above build 94");
        System.out.println("UpdatePolicyTest: all checks passed");
    }

    private static void expect(String name, Object got, Object want) {
        if (!java.util.Objects.equals(got, want)) throw new AssertionError(name + ": got " + got + ", want " + want);
        System.out.println("  ok  " + name);
    }
}
