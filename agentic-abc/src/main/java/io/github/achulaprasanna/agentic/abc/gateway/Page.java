package io.github.achulaprasanna.agentic.abc.gateway;

import java.util.List;
import java.util.function.Function;

/**
 * One page of results.
 *
 * @param items      this page
 * @param total      all matching items
 * @param nextCursor the cursor of the next page, or {@code null} on the last page
 */
public record Page<T>(List<T> items, int total, String nextCursor) {

    public Page {
        items = List.copyOf(items);
    }

    /** Cuts one page out of a full, already filtered and ordered list. */
    public static <T> Page<T> of(List<T> all, PageRequest request) {
        int from = Math.min(request.offset(), all.size());
        int to = Math.min(from + request.limit(), all.size());
        String next = to < all.size() ? PageRequest.cursorAt(to) : null;
        return new Page<>(all.subList(from, to), all.size(), next);
    }

    public <R> Page<R> map(Function<T, R> mapper) {
        return new Page<>(items.stream().map(mapper).toList(), total, nextCursor);
    }
}
