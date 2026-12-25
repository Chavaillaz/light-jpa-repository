package com.chavaillaz.jakarta.persistence.repository;

import java.util.Collections;
import java.util.Iterator;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

/**
 * Walk of the pages of a cursor query, fetching a page only once every item of the previous one was handed over.
 *
 * @param <T> The type of the returned items
 * @see Cursors#stream(Function, Sort, int)
 */
final class PageWalk<T> extends Spliterators.AbstractSpliterator<T> {

    private final Function<Cursor, CursorResult<T>> pages;
    private final Sort sort;
    private final int pageSize;

    /**
     * The request of the page to fetch once the items at hand are exhausted, {@code null} when the walk is over.
     */
    private @Nullable Cursor following;

    private Iterator<T> items = Collections.emptyIterator();

    /**
     * The number of tokens the pages handed so far.
     */
    private long tokens;

    /**
     * One of these tokens, {@code null} before the first one, which a walk going round in circles is handed again.
     */
    private @Nullable String remembered;

    PageWalk(Function<Cursor, CursorResult<T>> pages, Sort sort, int pageSize) {
        super(Long.MAX_VALUE, ORDERED | NONNULL);
        this.pages = pages;
        this.sort = sort;
        this.pageSize = pageSize;
        this.following = Cursor.first(pageSize, sort);
    }

    @Override
    public boolean tryAdvance(Consumer<? super T> action) {
        while (!items.hasNext()) {
            if (following == null) {
                return false;
            }
            CursorResult<T> page = pages.apply(following);
            items = page.items().iterator();
            // A page announcing a successor without its token would otherwise restart the walk from the first page
            following = page.hasNext() && page.next() != null ? Cursor.of(requireUnseen(page.next()), pageSize, sort) : null;
        }
        action.accept(items.next());
        return true;
    }

    /**
     * Checks that the walk does not go round in circles, as it would forever once the keys of a token read back as those
     * of an earlier row.
     * <p>
     * A single token is remembered, whatever the length of the walk, and replaced each time their number doubles: it
     * ends up being kept for longer than it takes to go round.
     *
     * @param token The token of the page to fetch
     * @return The very same token
     * @throws IllegalStateException if the page was already fetched
     */
    private String requireUnseen(String token) {
        if (token.equals(remembered)) {
            throw new IllegalStateException("The walk came back to a page it already fetched, whose ordering keys do not read back as they are stored");
        }
        tokens++;
        if (Long.bitCount(tokens) == 1) {
            remembered = token;
        }
        return token;
    }

    @Override
    public @Nullable Spliterator<T> trySplit() {
        // The pages are fetched through an entity manager, which is bound to the thread of its transaction
        return null;
    }

}
