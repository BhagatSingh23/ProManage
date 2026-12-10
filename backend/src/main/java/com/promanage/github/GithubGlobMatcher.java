package com.promanage.github;

/**
 * Branch glob matcher. Supports {@code *} (within a path segment), {@code **} (across
 * segments) and {@code ?} (one character). It does not use regular expressions, so a
 * hostile pattern cannot cause catastrophic backtracking.
 */
public final class GithubGlobMatcher {

    private GithubGlobMatcher() {}

    public static boolean matches(String pattern, String branchName) {
        if (pattern == null || branchName == null) {
            return false;
        }
        return matchSegments(pattern.split("/", -1), 0, branchName.split("/", -1), 0);
    }

    public static boolean matchesAny(Iterable<String> patterns, String branchName) {
        for (String pattern : patterns) {
            if (matches(pattern, branchName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchSegments(String[] pattern, int pi, String[] name, int ni) {
        if (pi == pattern.length) {
            return ni == name.length;
        }
        if ("**".equals(pattern[pi])) {
            for (int k = ni; k <= name.length; k++) {
                if (matchSegments(pattern, pi + 1, name, k)) {
                    return true;
                }
            }
            return false;
        }
        if (ni >= name.length) {
            return false;
        }
        return matchSegment(pattern[pi], name[ni]) && matchSegments(pattern, pi + 1, name, ni + 1);
    }

    private static boolean matchSegment(String pattern, String value) {
        int p = 0;
        int v = 0;
        int starIndex = -1;
        int matchIndex = 0;
        while (v < value.length()) {
            if (p < pattern.length() && (pattern.charAt(p) == '?' || pattern.charAt(p) == value.charAt(v))) {
                p++;
                v++;
            } else if (p < pattern.length() && pattern.charAt(p) == '*') {
                starIndex = p;
                matchIndex = v;
                p++;
            } else if (starIndex != -1) {
                p = starIndex + 1;
                matchIndex++;
                v = matchIndex;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') {
            p++;
        }
        return p == pattern.length();
    }
}
