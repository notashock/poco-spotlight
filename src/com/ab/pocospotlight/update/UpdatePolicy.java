package com.ab.pocospotlight.update;

/** The rules for in-app updates, with no Android calls so they can be tested on a computer. */
public final class UpdatePolicy {

    public static final String ASSET_NAME = "SpotlightSearch.apk";
    static final String DOWNLOAD_PREFIX = "https://github.com/notashock/poco-spotlight/releases/download/";
    static final long MAX_APK_BYTES = 50L * 1024 * 1024;

    public enum Step {
        /** Already on the newest release. */
        UP_TO_DATE,
        /** Download it and hand it to Android. */
        INSTALL,
        /** Spotlight may not install apps yet: tell the user once. */
        ASK_PERMISSION,
        /** The user was already asked about this release, or it failed: only a tap on Update tries again. */
        WAIT
    }

    /** "v1.4.0" or "1.4" as numbers; null when it is not a plain release number. */
    static int[] parse(String version) {
        if (version == null || !version.matches("v?\\d{1,6}(\\.\\d{1,6}){0,3}")) return null;
        String[] parts = (version.startsWith("v") ? version.substring(1) : version).split("\\.");
        int[] out = new int[4]; // missing parts count as 0, so 1.4 equals 1.4.0
        for (int i = 0; i < parts.length; i++) out[i] = Integer.parseInt(parts[i]);
        return out;
    }

    /** Compared number by number, so 1.10.0 is newer than 1.9.0. Unreadable versions are never newer. */
    public static boolean isNewer(String tag, String installed) {
        int[] a = parse(tag), b = parse(installed);
        if (a == null || b == null) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return a[i] > b[i];
        }
        return false;
    }

    /**
     * manual: the user tapped Update. noticedTag: release the missing permission was already reported for.
     * blockedTag: release that was already offered for confirmation, declined, or failed to install.
     */
    public static Step decide(String tag, String installed, boolean manual, boolean canInstall,
                              String noticedTag, String blockedTag) {
        if (!isNewer(tag, installed)) return Step.UP_TO_DATE;
        if (!canInstall) return !manual && tag.equals(noticedTag) ? Step.WAIT : Step.ASK_PERMISSION;
        return !manual && tag.equals(blockedTag) ? Step.WAIT : Step.INSTALL;
    }

    /** Why a release file must not be downloaded, or null when it is fine. digest is GitHub's "sha256:…". */
    public static String rejectAsset(String url, long size, String digest) {
        if (url == null || !url.startsWith(DOWNLOAD_PREFIX) || url.contains("..")) return "unexpected download address";
        if (size <= 0 || size > MAX_APK_BYTES) return "unexpected file size";
        if (digest == null || !digest.matches("sha256:[0-9a-f]{64}")) return "no checksum on the release";
        return null;
    }

    /** Why a downloaded file must not be installed, or null when it is fine. Android checks the signing key itself. */
    public static String rejectApk(String expectedDigest, String actualSha256, String installedPkg, String apkPkg,
                                   long installedCode, long apkCode) {
        if (!expectedDigest.equals("sha256:" + actualSha256)) return "the download doesn't match its checksum";
        if (!installedPkg.equals(apkPkg)) return "the file is not Spotlight";
        if (apkCode <= installedCode) return "its build " + apkCode + " is not above build " + installedCode;
        return null;
    }

    private UpdatePolicy() {}
}
