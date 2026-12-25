package com.chavaillaz.jakarta.persistence.repository;

import java.util.function.Function;
import java.util.function.Predicate;

import org.jspecify.annotations.Nullable;

/**
 * Pages of a walk given no page size, which grow once the persistence context holds many of its entities.
 * <p>
 * Hibernate looks for changes in every entity it holds before each query, which a walk by small pages repeats so often
 * that its time grows with the square of the number of entities. A walk therefore starts by pages of
 * {@link Cursor#DEFAULT_SIZE}, for a short-circuiting operation to load little more than it needs, and goes on by pages
 * of {@link Cursor#MAX_SIZE} once it holds {@link #MANY_ENTITIES many entities}.
 * <p>
 * A consumer clearing the persistence context along the way keeps the small pages: it counts on their size to clear it
 * at the end of one, the entities left in a page being detached otherwise, and the changes made to them lost.
 *
 * @param <E> The type of the walked entities
 */
final class GrowingPages<E> implements Function<Cursor, CursorResult<E>> {

    /**
     * Page size standing for none, which a {@link Cursor} replaces by {@link Cursor#DEFAULT_SIZE}.
     */
    static final int NO_SIZE = 0;

    /**
     * Number of entities held from which the pages are large: few enough to look for changes in all of them before each
     * small page, and more than a consumer clearing the persistence context usually lets it hold.
     */
    private static final int MANY_ENTITIES = 5 * Cursor.MAX_SIZE;

    private final Function<Cursor, CursorResult<E>> pages;

    /**
     * Tells whether the persistence context holds an entity.
     */
    private final Predicate<? super E> holder;

    /**
     * The first entity walked since the persistence context was cleared, {@code null} until there is one.
     */
    private @Nullable E oldest;

    /**
     * The number of entities walked since then.
     */
    private long held;

    GrowingPages(Function<Cursor, CursorResult<E>> pages, Predicate<? super E> holder) {
        this.pages = pages;
        this.holder = holder;
    }

    @Override
    public CursorResult<E> apply(Cursor cursor) {
        if (oldest != null && !holder.test(oldest)) {
            oldest = null;
            held = 0;
        }

        CursorResult<E> page = pages.apply(held < MANY_ENTITIES ? cursor : Cursor.of(cursor.token(), Cursor.MAX_SIZE, cursor.sort()));
        if (oldest == null && !page.items().isEmpty()) {
            oldest = page.items().getFirst();
        }
        held += page.items().size();
        return page;
    }

}
