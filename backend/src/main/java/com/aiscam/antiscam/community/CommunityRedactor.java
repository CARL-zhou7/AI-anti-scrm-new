package com.aiscam.antiscam.community;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * One conservative redaction policy for everything module 2 shows in the community.
 *
 * <p>Private submission text never leaves the backend as-is: direct identifiers are masked, and text that
 * still carries identifying detail (a self-introduced name, an address, a messaging account) or restricted
 * material references is refused. When the policy is uncertain the caller must keep the revision private.</p>
 */
public final class CommunityRedactor {
    public static final String POLICY = "REDACTION_V1";

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)(\\d{4})\\d{8,11}(\\d{4})(?!\\d)");
    private static final Pattern SEPARATED_BANK_CARD = Pattern.compile(
            "(?<!\\d)\\d{4}(?:[ -]\\d{4}){3}(?:[ -]?\\d{1,3})?(?!\\d)");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern URL = Pattern.compile("https?://\\S+|oss://\\S+");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\r\\t]]");

    private static final List<Pattern> IDENTITY = List.of(
            Pattern.compile("我(?:叫|的名字是|名字叫)[\\u4e00-\\u9fa5]{2,6}"),
            Pattern.compile("(?:姓名|名字|真名)\\s*[:：]\\s*[\\u4e00-\\u9fa5]{2,6}"),
            Pattern.compile("(?:住址|家庭住址|现住址|地址|住在|家住)\\s*[:：]?\\s*[\\u4e00-\\u9fa5A-Za-z0-9]{2,}"),
            Pattern.compile("(?:工作单位|单位名称|就读学校|学校)\\s*[:：]\\s*[^\\s，。,.]{2,}"),
            Pattern.compile("(?:微信号|QQ号|微信|QQ)\\s*[:：]?\\s*[A-Za-z0-9_-]{5,}"));

    private CommunityRedactor() {}

    /** A source that is safe to appear next to the admitted version; {@code url} only for public news links. */
    public record Source(String id, String type, String quote, String url) {}

    /** Evidence as stored for the current revision; only the backend sees this shape. */
    public record RawSource(long id, String type, String quote, String locator) {}

    public record Projection(String text, List<Source> sources, boolean safe, String reason) {
        public static Projection unsafe(String reason) {
            return new Projection("", List.of(), false, reason);
        }
    }

    /** Result of sanitizing volunteer-authored or model-generated community text. */
    public record Sanitized(String text, boolean safe, String reason) {
        public static Sanitized unsafe(String reason) {
            return new Sanitized("", false, reason);
        }
    }

    /** Shown instead of text the policy cannot prove safe; the original text is never rendered. */
    public static final String PENDING_DISPLAY = "该内容待安全复核，暂不展示";

    /**
     * Sanitizes volunteer-authored community text (comments, supplements, forwarded comments) and model output
     * before it is stored, rendered or handed to an external model. The masked text is only reported safe when no
     * identifying detail remains; callers must keep unsafe text out of storage, pages and model calls.
     */
    public static Sanitized sanitize(String value) {
        if (value == null || value.isBlank()) {
            return Sanitized.unsafe("EMPTY_TEXT");
        }
        String cleaned = CONTROL.matcher(value).replaceAll("");
        String masked = mask(cleaned);
        if (masked.isBlank() || masked.codePointCount(0, masked.length()) > 16000) {
            return Sanitized.unsafe("TEXT_OUT_OF_RANGE");
        }
        if (!isSafe(masked)) {
            return Sanitized.unsafe("TEXT_IDENTIFYING_DETAIL");
        }
        return new Sanitized(masked, true, "OK");
    }

    /** Render-safe form of stored community text; legacy or unsafe rows degrade to the placeholder. */
    public static String display(String stored) {
        Sanitized sanitized = sanitize(stored);
        return sanitized.safe() ? sanitized.text() : PENDING_DISPLAY;
    }

    public static Projection project(String privateText, List<RawSource> evidence) {
        if (privateText == null || privateText.isBlank()) {
            return Projection.unsafe("EMPTY_TEXT");
        }
        String cleaned = CONTROL.matcher(privateText).replaceAll("");
        String redacted = mask(cleaned);
        List<Source> sources = new ArrayList<>();
        for (RawSource source : evidence) {
            if (source.quote() == null || source.quote().isBlank()) {
                return Projection.unsafe("EMPTY_EVIDENCE_QUOTE");
            }
            String quote = mask(source.quote());
            if (!isSafe(quote)) {
                return Projection.unsafe("EVIDENCE_IDENTIFYING_DETAIL");
            }
            // Only a dedicated LINK evidence locator may surface as a clickable public news link; arbitrary URLs in
            // the text are masked and never become anchors. An unparsable or non-public locator is simply omitted.
            String url = "LINK".equals(source.type()) ? publicUrl(source.locator()) : null;
            sources.add(new Source(Long.toString(source.id()), source.type(), quote, url));
        }
        if (redacted.isBlank() || redacted.codePointCount(0, redacted.length()) > 16000) {
            return Projection.unsafe("TEXT_OUT_OF_RANGE");
        }
        if (!isSafe(redacted)) {
            return Projection.unsafe("TEXT_IDENTIFYING_DETAIL");
        }
        return new Projection(redacted, sources, true, "OK");
    }

    private static String mask(String value) {
        String text = URL.matcher(value).replaceAll("[链接已脱敏]");
        text = EMAIL.matcher(text).replaceAll(CommunityRedactor::maskEmail);
        text = ID_CARD.matcher(text).replaceAll(match -> match.group().substring(0, 6) + "********"
                + match.group().substring(match.group().length() - 4));
        text = SEPARATED_BANK_CARD.matcher(text).replaceAll(CommunityRedactor::maskSeparatedCard);
        text = BANK_CARD.matcher(text).replaceAll(match -> match.group(1) + "********" + match.group(2));
        text = PHONE.matcher(text).replaceAll(match -> match.group().substring(0, 3) + "****"
                + match.group().substring(match.group().length() - 4));
        return text;
    }

    private static String maskSeparatedCard(java.util.regex.MatchResult match) {
        String digits = match.group().replaceAll("[^0-9]", "");
        return digits.substring(0, 4) + " **** **** " + digits.substring(digits.length() - 4);
    }

    private static String maskEmail(java.util.regex.MatchResult match) {
        String value = match.group();
        int at = value.indexOf('@');
        return value.charAt(0) + "***" + value.substring(at);
    }

    /**
     * A conservative public-URL gate: absolute http(s), a dotted host, no credentials, no whitespace and no
     * localhost/private address. Anything uncertain is dropped instead of being rendered as a link.
     */
    public static String publicUrl(String locator) {
        if (locator == null) return null;
        String value = locator.strip();
        if (value.isEmpty() || value.length() > 500 || CONTROL.matcher(value).find()
                || !value.matches("https?://[0-9A-Za-z.-]+(?::[0-9]{1,5})?(?:[/?#][^\\s]*)?")) {
            return null;
        }
        String authority = value.substring(value.indexOf("//") + 2);
        int slash = authority.indexOf('/');
        authority = slash < 0 ? authority : authority.substring(0, slash);
        int colon = authority.indexOf(':');
        String host = (colon < 0 ? authority : authority.substring(0, colon)).toLowerCase(java.util.Locale.ROOT);
        if (authority.contains("@") || host.isEmpty() || !host.contains(".")
                || host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".internal")
                || host.matches("\\d{1,3}(?:\\.\\d{1,3}){3}")) {
            return null;
        }
        return value;
    }

    /** True when no identifying detail remains after masking. */
    public static boolean isSafe(String text) {
        for (Pattern pattern : IDENTITY) {
            if (pattern.matcher(text).find()) {
                return false;
            }
        }
        return true;
    }
}
