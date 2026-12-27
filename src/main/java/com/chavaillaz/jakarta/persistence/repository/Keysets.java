package com.chavaillaz.jakarta.persistence.repository;

import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Selection;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;

/**
 * Keyset helpers of the cursor pagination, building the {@code ORDER BY} clause, the seek predicate and the
 * boundary keys of a query from a {@link EntityOrdering#resolveSort(RepositoryContext, Sort) resolved ordering},
 * the attribute paths being resolved by {@link AttributePaths}.
 * <p>
 * The seek predicate is the lexicographic comparison of the ordering keys, each one deciding between the rows sharing
 * the keys before it:
 * <pre>k1 &gt;= v1 AND (k1 &lt;&gt; v1 OR (k2 &lt;= v2 AND (k2 &lt;&gt; v2 OR id &gt; v3)))</pre>
 * It bounds the leading key on its own, which an index scan can start from, and compares each key twice at most, a
 * subquery with its own joins standing for each value once the rows are compared with the stored boundary row.
 * A row value comparison {@code (k1, k2, id) > (v1, v2, v3)} would be shorter, but the criteria API cannot express
 * it, not every database supports it, and it requires every key to share the same direction.
 */
public final class Keysets {

    private Keysets() {
        // This utility class should not be instantiated
    }

    /**
     * Builds the ordering of a cursor query.
     *
     * @param criteriaBuilder The builder to use
     * @param root            The root entity of the query
     * @param sort            The resolved ordering, already reversed when walking backwards
     * @return The ordering to apply
     */
    public static List<Order> toOrders(CriteriaBuilder criteriaBuilder, From<?, ?> root, Sort sort) {
        return sort.criteria().stream()
                .map(criterion -> criterion.ascending()
                        ? criteriaBuilder.asc(AttributePaths.path(root, criterion.property()))
                        : criteriaBuilder.desc(AttributePaths.path(root, criterion.property())))
                .toList();
    }

    /**
     * Builds the predicate keeping only the rows coming strictly after the boundary one, compared with the given values.
     * <p>
     * They are a copy of its keys, which the database does not always compare as it orders the column, such as the
     * {@code Float} read from a decimal one: rows are then missed or returned again, which
     * {@link EntityQueries#scroll} avoids by comparing them with the stored row.
     *
     * @param criteriaBuilder The builder to use
     * @param root            The root entity of the query
     * @param sort            The resolved ordering, already reversed when walking backwards
     * @param values          The textual keys of the boundary row, in the ordering order
     * @param codec           The codec parsing the textual keys back into the Java type of their attribute
     * @return The corresponding predicate
     * @throws IllegalArgumentException if the ordering is empty, if the keys do not match it, or if a key type is
     *                                  not supported by the given codec
     */
    public static Predicate seek(CriteriaBuilder criteriaBuilder, From<?, ?> root, Sort sort, List<String> values, CursorKeyCodec codec) {
        return seek(criteriaBuilder, boundsOf(root, sort, values, codec).stream()
                .map(bound -> bound.compare(criteriaBuilder))
                .toList());
    }

    /**
     * Builds the predicate keeping only the rows coming strictly after the boundary one.
     *
     * @param criteriaBuilder The builder to use
     * @param keys            The comparisons of each ordering key with the one of the boundary row, in the ordering
     *                        order
     * @return The corresponding predicate
     */
    static Predicate seek(CriteriaBuilder criteriaBuilder, List<Comparison> keys) {
        Predicate seek = keys.getLast().after();
        for (Comparison key : keys.reversed().subList(1, keys.size())) {
            // Bounds the key before telling the boundary row apart: an index scan starts from a bound, but not from the
            // choice "after, or the same and ...", which makes Oracle read and sort every row left to walk
            seek = criteriaBuilder.and(key.atOrAfter(), criteriaBuilder.or(key.different(), seek));
        }
        return seek;
    }

    /**
     * Parses the keys of the boundary row, once each, a number taking a time growing with the square of its length to
     * parse.
     *
     * @param root   The root entity of the query
     * @param sort   The resolved ordering, already reversed when walking backwards
     * @param values The textual keys of the boundary row, in the ordering order
     * @param codec  The codec parsing the textual keys back into the Java type of their attribute
     * @return The corresponding keys, in the ordering order
     * @throws IllegalArgumentException if the ordering is empty, if the keys do not match it, or if a key type is
     *                                  not supported by the given codec
     */
    static List<Bound<?>> boundsOf(From<?, ?> root, Sort sort, List<String> values, CursorKeyCodec codec) {
        List<SortCriterion> criteria = sort.criteria();
        if (criteria.isEmpty()) {
            // Nothing would tell the boundary row from the others
            throw new IllegalArgumentException("Cannot seek without an ordering to compare the boundary row against");
        }
        if (criteria.size() != values.size()) {
            throw new IllegalArgumentException("The cursor does not match the requested ordering");
        }
        return IntStream.range(0, criteria.size())
                .<Bound<?>>mapToObj(index -> Bound.parse(root, criteria.get(index), values.get(index), codec))
                .toList();
    }

    /**
     * Selects the root entity followed by the keys of the ordering, so that a token carries the values the
     * database ordered on rather than what the accessors of the entity return.
     *
     * @param criteriaBuilder The builder to use
     * @param query           The cursor query being built
     * @param root            The root entity of the query, selected first
     * @param sort            The resolved ordering, whose keys follow the entity in the ordering order
     * @see #selectedValuesOf(Tuple, Sort, CursorKeyCodec)
     */
    public static void selectAlongside(CriteriaBuilder criteriaBuilder, CriteriaQuery<Tuple> query, From<?, ?> root, Sort sort) {
        List<Selection<?>> selections = new ArrayList<>(sort.criteria().size() + 1);
        selections.add(root);
        sort.criteria().forEach(criterion -> selections.add(AttributePaths.path(root, criterion.property())));
        query.select(criteriaBuilder.tuple(selections));
    }

    /**
     * Formats the ordering keys a row {@link #selectAlongside(CriteriaBuilder, CriteriaQuery, From, Sort) selected}
     * after its entity, which become the position of the cursor.
     *
     * @param row   The fetched row, whose first element is the entity and whose others are the keys
     * @param sort  The resolved ordering the keys were selected for
     * @param codec The codec formatting each key into its textual representation
     * @return The textual keys, in the ordering order
     * @throws IllegalArgumentException if one of the keys is {@code null}, of a type the codec does not support or not
     *                                  comparable
     */
    public static List<String> selectedValuesOf(Tuple row, Sort sort, CursorKeyCodec codec) {
        List<SortCriterion> criteria = sort.criteria();
        return IntStream.range(0, criteria.size())
                .mapToObj(index -> format(codec, criteria.get(index).property(), row.get(index + 1)))
                .toList();
    }

    /**
     * Reads the ordering keys of the given entity, which become the position of the cursor, for a query selecting
     * the entity alone.
     * <p>
     * Prefer {@link #selectAlongside(CriteriaBuilder, CriteriaQuery, From, Sort) selecting the keys}: an accessor is
     * free to return something else than the column it maps, and the token would then carry a key the database never
     * ordered on.
     *
     * @param entity The entity of the boundary row of the page
     * @param sort   The resolved ordering
     * @param codec  The codec formatting each key into its textual representation
     * @return The textual keys, in the ordering order
     * @throws IllegalArgumentException if one of the keys is {@code null}, of a type the codec does not support, not
     *                                  comparable, or cannot be read on the entity
     * @throws IllegalStateException    if the accessor of a cursor key cannot be invoked
     */
    public static List<String> valuesOf(Object entity, Sort sort, CursorKeyCodec codec) {
        return sort.criteria().stream()
                .map(criterion -> format(codec, criterion.property(), AttributePaths.read(entity, criterion.property())))
                .toList();
    }

    /**
     * Formats an ordering key, refusing one that is not comparable even though the codec supports it, since the next page
     * could not be {@link Bound sought} from it.
     *
     * @param codec    The codec formatting the key into its textual representation
     * @param property The property the key belongs to
     * @param value    The key to format
     * @return The textual key
     * @throws IllegalArgumentException if the key is {@code null}, of a type the codec does not support or not comparable
     */
    private static String format(CursorKeyCodec codec, String property, @Nullable Object value) {
        String key = codec.format(property, value);
        if (value != null && !(value instanceof Comparable<?>)) {
            throw new IllegalArgumentException("Cannot build a cursor on property %s: %s is not comparable".formatted(property, value.getClass().getName()));
        }
        return key;
    }

    /**
     * Ordering key of the boundary row, parsed back into the Java type of its attribute.
     * <p>
     * The type variable ties the path and the parsed value to the same comparable {@code Y}, inferred when the key
     * is parsed, so that the compiler checks what {@link CriteriaBuilder#greaterThan} requires instead of the check
     * being silenced.
     *
     * @param <Y>       The type of the ordering key, which must be comparable to be sought on
     * @param criterion The criterion the key belongs to
     * @param path      The path to the attribute of the key
     * @param value     The key of the boundary row
     */
    record Bound<Y extends Comparable<? super Y>>(SortCriterion criterion, Path<Y> path, Y value) {

        /**
         * Parses the textual key of the boundary row for the given criterion.
         *
         * @param <Y>       The type of the ordering key
         * @param root      The root entity of the query
         * @param criterion The ordering criterion the key belongs to
         * @param value     The textual key of the boundary row
         * @param codec     The codec parsing the textual key back into the Java type of its attribute
         * @return The corresponding key
         * @throws IllegalArgumentException if the type of the attribute is not supported by the given codec
         */
        static <Y extends Comparable<? super Y>> Bound<Y> parse(From<?, ?> root, SortCriterion criterion, String value, CursorKeyCodec codec) {
            Path<Y> path = AttributePaths.path(root, criterion.property());
            return new Bound<>(criterion, path, codec.parse(value, AttributePaths.javaTypeOf(path)));
        }

        /**
         * Gets the same key for another query, already parsed.
         *
         * @param root The root entity of the other query
         * @return The corresponding key
         */
        Bound<Y> on(From<?, ?> root) {
            return new Bound<>(criterion, AttributePaths.path(root, criterion.property()), value);
        }

        /**
         * Compares the ordering key with the value of the boundary row.
         *
         * @param builder The builder to use
         * @return The corresponding comparisons
         */
        Comparison compare(CriteriaBuilder builder) {
            return criterion.ascending()
                    ? new Comparison(builder.notEqual(path, value), builder.greaterThan(path, value), builder.greaterThanOrEqualTo(path, value))
                    : new Comparison(builder.notEqual(path, value), builder.lessThan(path, value), builder.lessThanOrEqualTo(path, value));
        }

    }

    /**
     * Comparisons of an ordering key with the one of the boundary row, in the direction of its criterion.
     *
     * @param different The predicate keeping the rows not sharing the key of the boundary row
     * @param after     The predicate keeping the rows whose key comes strictly after it
     * @param atOrAfter The predicate keeping the rows whose key comes after it or is the same
     */
    record Comparison(Predicate different, Predicate after, Predicate atOrAfter) {

        /**
         * Compares an ordering key with an expression.
         *
         * @param <Y>       The type of the ordering key
         * @param builder   The builder to use
         * @param key       The ordering key
         * @param boundary  The key of the boundary row
         * @param ascending The direction of the criterion the key belongs to
         * @return The corresponding comparisons
         */
        static <Y extends Comparable<? super Y>> Comparison of(CriteriaBuilder builder, Expression<Y> key, Expression<Y> boundary, boolean ascending) {
            return ascending
                    ? new Comparison(builder.notEqual(key, boundary), builder.greaterThan(key, boundary), builder.greaterThanOrEqualTo(key, boundary))
                    : new Comparison(builder.notEqual(key, boundary), builder.lessThan(key, boundary), builder.lessThanOrEqualTo(key, boundary));
        }

    }

}
