package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class GithubGlobMatcherTest {

    @Test
    void matchesExactAndSingleSegmentWildcards() {
        assertThat(GithubGlobMatcher.matches("main", "main")).isTrue();
        assertThat(GithubGlobMatcher.matches("main", "mainline")).isFalse();
        assertThat(GithubGlobMatcher.matches("release/*", "release/1.0.0")).isTrue();
        assertThat(GithubGlobMatcher.matches("release/*", "release/1.0/hotfix")).isFalse();
        assertThat(GithubGlobMatcher.matches("feature/?", "feature/a")).isTrue();
        assertThat(GithubGlobMatcher.matches("feature/?", "feature/ab")).isFalse();
    }

    @Test
    void doubleStarCrossesSegments() {
        assertThat(GithubGlobMatcher.matches("feature/**", "feature/a/b/c")).isTrue();
        assertThat(GithubGlobMatcher.matches("feature/**", "feature/a")).isTrue();
        assertThat(GithubGlobMatcher.matches("**/hotfix", "release/1.0/hotfix")).isTrue();
        assertThat(GithubGlobMatcher.matches("**/hotfix", "release/1.0")).isFalse();
        assertThat(GithubGlobMatcher.matches("release/**/fix", "release/a/b/fix")).isTrue();
    }

    @Test
    void refusesNullAndLiteralsWithRegexCharacters() {
        assertThat(GithubGlobMatcher.matches(null, "main")).isFalse();
        assertThat(GithubGlobMatcher.matches("main", null)).isFalse();
        assertThat(GithubGlobMatcher.matches("ma[in]", "main")).isFalse();
        assertThat(GithubGlobMatcher.matches("ma.in", "main")).isFalse();
    }

    @Test
    void matchesAnyPattern() {
        List<String> patterns = List.of("main", "release/*");
        assertThat(GithubGlobMatcher.matchesAny(patterns, "release/2.0")).isTrue();
        assertThat(GithubGlobMatcher.matchesAny(patterns, "feature/x")).isFalse();
        assertThat(GithubGlobMatcher.matchesAny(List.of(), "main")).isFalse();
    }
}
