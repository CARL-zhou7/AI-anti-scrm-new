package com.aiscam.antiscam.community;

/** Replays only the frozen edit, using its original paragraph as a unique anchor. */
final class CommunityRevisionPatch {
    private CommunityRevisionPatch() {}

    static String apply(String base, String candidate, String head) {
        if (base.equals(head)) return candidate;
        int start = 0;
        int sharedLength = Math.min(base.length(), candidate.length());
        while (start < sharedLength && base.charAt(start) == candidate.charAt(start)) start++;
        int baseEnd = base.length();
        int candidateEnd = candidate.length();
        while (baseEnd > start && candidateEnd > start
                && base.charAt(baseEnd - 1) == candidate.charAt(candidateEnd - 1)) {
            baseEnd--;
            candidateEnd--;
        }
        int anchorStart = base.lastIndexOf('\n', start - 1) + 1;
        int anchorEnd = base.indexOf('\n', baseEnd);
        if (anchorEnd < 0) anchorEnd = base.length();
        String anchor = base.substring(anchorStart, anchorEnd);
        if (anchor.isBlank()) return null;
        int offset = head.indexOf(anchor);
        if (offset < 0 || head.indexOf(anchor, offset + 1) >= 0
                || base.indexOf(anchor) != anchorStart || base.indexOf(anchor, anchorStart + 1) >= 0
                || (offset > 0 && head.charAt(offset - 1) != '\n')
                || (offset + anchor.length() < head.length() && head.charAt(offset + anchor.length()) != '\n')) {
            return null;
        }
        String updated = head.substring(0, offset + start - anchorStart) + candidate.substring(start, candidateEnd)
                + head.substring(offset + baseEnd - anchorStart);
        var safe = CommunityRedactor.sanitize(updated);
        return safe.safe() && updated.equals(safe.text()) && updated.codePointCount(0, updated.length()) <= 16000
                ? updated : null;
    }
}
