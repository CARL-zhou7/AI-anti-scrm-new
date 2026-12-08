package com.aiscam.antiscam.volunteer.submission;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Conservative best-effort masking for the read-only governance view. It removes common direct
 * identifiers; it is not a replacement for the separate redacted-copy workflow.
 */
final class AdminRedactor {
    private static final String MASK = "[已脱敏]";
    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("(?<![0-9A-Za-z])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}(?![0-9A-Za-z])"),
            Pattern.compile("(?<![0-9A-Za-z])[0-9]{17}[0-9Xx](?![0-9A-Za-z])"),
            Pattern.compile("(?<!\\d)0\\d{2,3}[- ]?\\d{7,8}(?!\\d)"),
            Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)"),
            Pattern.compile("(?<!\\d)\\d{16,19}(?!\\d)"));

    private AdminRedactor() {}

    static String text(String value) {
        if (value == null || value.isEmpty()) return value;
        String redacted = value;
        for (var pattern : PATTERNS) redacted = pattern.matcher(redacted).replaceAll(MASK);
        return redacted;
    }

    static List<String> texts(List<String> values) {
        return values == null ? List.of() : values.stream().map(AdminRedactor::text).toList();
    }
}
