package com.promanage.github;

import org.springframework.util.StringUtils;

/**
 * Cleans attacker-controlled GitHub text (PR titles, branch names, commit counts) before it is
 * stored or shown. Control characters are removed, whitespace is collapsed and the value is
 * truncated. Rendering stays plain text.
 */
public final class GithubTextSanitizer {

    public static final int MAX_TITLE_LENGTH = 300;
    public static final int MAX_REF_LENGTH = 200;
    public static final int MAX_SUMMARY_LENGTH = 4000;

    private GithubTextSanitizer() {}

    public static String sanitize(String value, int maxLength) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        StringBuilder cleaned = new StringBuilder(value.length());
        boolean lastWasSpace = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                if (!lastWasSpace) {
                    cleaned.append(' ');
                    lastWasSpace = true;
                }
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (!lastWasSpace) {
                    cleaned.append(' ');
                    lastWasSpace = true;
                }
                continue;
            }
            cleaned.append(c);
            lastWasSpace = false;
        }
        String result = cleaned.toString().trim();
        if (result.isEmpty()) {
            return null;
        }
        return result.length() <= maxLength ? result : result.substring(0, maxLength);
    }

    public static String title(String value) {
        return sanitize(value, MAX_TITLE_LENGTH);
    }

    public static String ref(String value) {
        return sanitize(value, MAX_REF_LENGTH);
    }

    public static String summary(String value) {
        return sanitize(value, MAX_SUMMARY_LENGTH);
    }

    /** Builds a GitHub URL from trusted parts, never from payload {@code html_url}. */
    public static String repoUrl(String repoFullName, String suffix) {
        if (!StringUtils.hasText(repoFullName) || !repoFullName.matches("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")) {
            return null;
        }
        String base = "https://github.com/" + repoFullName;
        return suffix == null || suffix.isBlank() ? base : base + suffix;
    }
}
