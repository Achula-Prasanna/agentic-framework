package io.github.achulaprasanna.agentic.abc.gateway;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * One page of a list request. The cursor is opaque to callers (and to the LLM): it is whatever the previous
 * {@link Page#nextCursor()} returned.
 *
 * @param limit  items per page, 1 to {@link #MAX_LIMIT}
 * @param offset index of the first item
 */
public record PageRequest(int limit, int offset) {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 50;

    public PageRequest {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be >= 0");
        }
    }

    /**
     * @param limit  requested page size, or {@code null} for {@link #DEFAULT_LIMIT}
     * @param cursor a {@link Page#nextCursor()} value, or {@code null}/blank for the first page
     * @throws IllegalArgumentException for a limit out of range or a cursor this API didn't issue
     */
    public static PageRequest of(Integer limit, String cursor) {
        return new PageRequest(limit == null ? DEFAULT_LIMIT : limit, decode(cursor));
    }

    public static PageRequest first(int limit) {
        return new PageRequest(limit, 0);
    }

    /** The cursor of the page that starts at {@code offset}. */
    public static String cursorAt(int offset) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("o:" + offset).getBytes(StandardCharsets.UTF_8));
    }

    private static int decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            String text = new String(Base64.getUrlDecoder().decode(cursor.strip()), StandardCharsets.UTF_8);
            if (text.startsWith("o:")) {
                return Integer.parseInt(text.substring(2));
            }
        } catch (IllegalArgumentException e) {
            // falls through: NumberFormatException is an IllegalArgumentException too
        }
        throw new IllegalArgumentException("unknown cursor '" + cursor + "': pass the nextCursor of the previous"
                + " result unchanged, or omit it for the first page");
    }
}
