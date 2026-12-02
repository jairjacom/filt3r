package com.bridge.filt3r.core.util;

/** Finds the link to import in text the user pasted or shared to the app. */
public final class SharedLinks {

    private SharedLinks() {
    }

    /**
     * The first ss:// link in the text, else the first trojan:// one, else the first vless:// one, else the first vmess:// one, else the first https:// one, else
     * null. A node link wins because a chat post often has a channel link before it. Quotes, brackets and
     * sentence punctuation around the link are cut off.
     */
    public static String firstLink(CharSequence text) {
        if (text == null) {
            return null;
        }
        String s = text.toString();
        String link = linkAfter(s, "ss://");
        if (link == null) {
            link = linkAfter(s, "trojan://");
        }
        if (link == null) {
            link = linkAfter(s, "vless://");
        }
        if (link == null) {
            link = linkAfter(s, "vmess://");
        }
        return link != null ? link : linkAfter(s, "https://");
    }

    private static String linkAfter(String text, String scheme) {
        // Match per char, never on a lowercased copy: lowercasing can change the length (a dotted capital I
        // becomes two chars), which would shift every offset below.
        int start = indexOfIgnoreCase(text, scheme, 0);
        // "ss://" also sits inside "vless://" and "vmess://": only a match that starts a word counts.
        while (start > 0 && isSchemeChar(text.charAt(start - 1))) {
            start = indexOfIgnoreCase(text, scheme, start + 1);
        }
        if (start < 0) {
            return null;
        }
        int end = start;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) {
            end++;
        }
        while (end > start + scheme.length() && ".,;:!?)]}>\"'".indexOf(text.charAt(end - 1)) >= 0) {
            end--;
        }
        return end > start + scheme.length() ? text.substring(start, end) : null;
    }

    private static int indexOfIgnoreCase(String text, String scheme, int from) {
        for (int i = Math.max(from, 0); i + scheme.length() <= text.length(); i++) {
            if (text.regionMatches(true, i, scheme, 0, scheme.length())) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isSchemeChar(char c) {
        return Character.isLetterOrDigit(c) || c == '+' || c == '-' || c == '.';
    }
}
