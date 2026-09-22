package dev.magrathea.registry.api.adapter;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The parsed outcome of an HTTP {@code Range} request against a stored document of a
 * known length (REQ-PAC-001, REQ-MVN-001).
 *
 * <p>The three routes that serve stored content share the same RFC 9110 arithmetic: an
 * open-ended range ({@code bytes=N-}) is the suffix a client uses to resume a partially
 * transferred download, a bounded range ({@code bytes=X-Y}) is an inclusive byte span, a
 * suffix range ({@code bytes=-N}) is the last N bytes, a range whose first byte lies at
 * or beyond the stored length is unsatisfiable, and a syntactically invalid value is
 * ignored so the whole document is served. This helper turns a header value and a stored
 * length into one of those outcomes and renders the two response headers that name them;
 * it holds no state, performs no I/O and carries no repository rule.</p>
 *
 * <p>Package-private: the streaming routes of the Registry are the only callers, and the
 * outcome is a value, not a policy — whether a route answers ranges at all stays with the
 * route.</p>
 */
record ByteRange(Outcome outcome, long start, long length, long total) {

    enum Outcome {
        /** Serve the whole document. */
        FULL,
        /** Serve the requested span with {@code 206 Partial Content}. */
        PARTIAL,
        /** Answer {@code 416} with the total length and no body. */
        UNSATISFIABLE
    }

    private static final Pattern RANGE = Pattern.compile("^bytes=(\\d*)-(\\d*)$");

    /**
     * Interprets {@code header} against a document of {@code total} bytes. A null or
     * malformed header yields {@link Outcome#FULL}, and a range that cannot be satisfied
     * yields {@link Outcome#UNSATISFIABLE}.
     */
    static ByteRange of(String header, long total) {
        if (header == null) {
            return new ByteRange(Outcome.FULL, 0L, total, total);
        }
        Matcher matcher = RANGE.matcher(header.trim());
        if (!matcher.matches()) {
            // A syntactically invalid Range is ignored per RFC 9110.
            return new ByteRange(Outcome.FULL, 0L, total, total);
        }
        String first = matcher.group(1);
        String last = matcher.group(2);
        if (first.isEmpty() && last.isEmpty()) {
            return new ByteRange(Outcome.FULL, 0L, total, total);
        }
        long start;
        long end;
        if (first.isEmpty()) {
            // bytes=-N: the last N bytes of the document.
            long suffix = Long.parseLong(last);
            if (suffix == 0L) {
                return new ByteRange(Outcome.UNSATISFIABLE, 0L, 0L, total);
            }
            start = Math.max(0L, total - suffix);
            end = total - 1L;
        } else if (last.isEmpty()) {
            // bytes=N-: the suffix from byte N, which is how a client resumes a
            // partially transferred download.
            start = Long.parseLong(first);
            end = total - 1L;
        } else {
            start = Long.parseLong(first);
            end = Math.min(Long.parseLong(last), total - 1L);
        }
        if (start > end) {
            return new ByteRange(Outcome.UNSATISFIABLE, 0L, 0L, total);
        }
        return new ByteRange(Outcome.PARTIAL, start, end - start + 1L, total);
    }

    /** The {@code Content-Range} value naming the served span of the whole document. */
    String contentRange() {
        return "bytes " + start + "-" + (start + length - 1L) + "/" + total;
    }

    /** The {@code Content-Range} value of an unsatisfiable request: the total only. */
    String unqualifiedTotal() {
        return "bytes */" + total;
    }
}
