package com.chavaillaz.jakarta.persistence.repository;

import static jakarta.persistence.QueryFlushMode.NO_FLUSH;
import static java.util.stream.Collectors.toUnmodifiableSet;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Selection;
import jakarta.persistence.criteria.Subquery;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import org.hibernate.dialect.OracleDialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;

import com.chavaillaz.jakarta.persistence.repository.Keysets.Bound;
import com.chavaillaz.jakarta.persistence.repository.Keysets.Comparison;

/**
 * Boundary row of a requested page, which every row of the page is compared with.
 * <p>
 * The keys a token carries are a copy of the ones the database ordered that row on, which went through the driver and
 * Java on their way: a {@code Float} holds fewer digits than the decimal column it reads, SQL Server compares a
 * {@code datetime} with more digits than it returns, and a text by the rules of the type it is sent as rather than by
 * those of its column. A page compared with such a copy silently misses rows, or returns some of them again.
 * <p>
 * The rows are therefore compared with the stored row, found by its identifier, for as long as it reads as the token
 * says. Once that row was deleted, or its keys changed, the copy is all that is left to tell where the walk stands. A
 * key that {@link AttributePaths#isExact(Path) reads back as it is stored} is always compared with the copy, so that a
 * walk ordered on such keys alone reads nothing but its pages, and so is one that is not in a
 * {@link AttributePaths#isSingleColumn(Path) single column}.
 * <p>
 * Oracle orders the texts by the rules of a language, which its driver takes from the locale of the JVM, but compares
 * them by the codes of their characters. They are then compared through {@code nlssort}, which returns what it orders
 * them on.
 *
 * @param <E> The type of the managed entity
 */
final class BoundaryRow<E> {

    private final RepositoryContext<E> context;

    private final Class<E> entityType;

    private final CursorPosition position;

    /**
     * The attributes identifying the row, each of them being a key of the ordering.
     */
    private final Set<String> identifiers;

    /**
     * The keys of the ordering, compared in the direction of the walk.
     */
    private final List<Bound<?>> keys;

    /**
     * Whether the texts are ordered by the rules of a language.
     */
    private final boolean linguistic;

    /**
     * Creates the boundary row of a requested page, parsing its keys at once, so that a forged token is refused before
     * anything reaches the database.
     *
     * @param context      The repository the query is written for
     * @param ordering     The ordering rules of the entity type
     * @param resolvedSort The resolved ordering of the query
     * @param position     The requested position
     * @throws IllegalArgumentException if the keys do not match the ordering or the types of its attributes
     */
    BoundaryRow(RepositoryContext<E> context, EntityOrdering<E> ordering, Sort resolvedSort, CursorPosition position) {
        this.context = context;
        this.entityType = ordering.entityType;
        this.position = position;

        // Only the names and the types of the attributes are read from it, so a throwaway root is enough
        Root<E> root = context.entityManager().getCriteriaBuilder().createQuery(entityType).from(entityType);
        this.identifiers = ordering.getIdPaths(context, root).map(EntityOrdering::nameOf).collect(toUnmodifiableSet());
        this.keys = Keysets.boundsOf(root, Cursors.direction(resolvedSort, position), position.values(), context.cursorKeyCodec());
        this.linguistic = keys.stream().anyMatch(key -> AttributePaths.isText(key.path())) && isLinguistic(context.entityManager());
    }

    /**
     * Builds the predicate keeping only the rows coming strictly after the stored row.
     *
     * @param criteriaBuilder The builder to use
     * @param query           The query being built, to create the subqueries reading the stored row from
     * @param root            The root entity of the query
     * @return The corresponding predicate, which is only right for as long as the row {@link #isUnchanged() is unchanged}
     */
    Predicate seek(CriteriaBuilder criteriaBuilder, CommonAbstractCriteria query, Root<E> root) {
        return Keysets.seek(criteriaBuilder, keys.stream().map(key -> compare(criteriaBuilder, query, key.on(root), true)).toList());
    }

    /**
     * Builds the predicate keeping only the rows coming strictly after the keys the token carries.
     *
     * @param criteriaBuilder The builder to use
     * @param query           The query being built, to create the subqueries the copy takes its types from
     * @param root            The root entity of the query
     * @return The corresponding predicate
     */
    Predicate seekCopy(CriteriaBuilder criteriaBuilder, CommonAbstractCriteria query, Root<E> root) {
        return Keysets.seek(criteriaBuilder, keys.stream().map(key -> compare(criteriaBuilder, query, key.on(root), false)).toList());
    }

    /**
     * Checks that the stored row still is the one the token was issued for, reading it unless every key was compared
     * with the copy.
     *
     * @return {@code true} if a page compared with the stored row is the requested one, {@code false} if that row was
     * deleted or if its keys changed
     */
    boolean isUnchanged() {
        if (keys.stream().noneMatch(key -> isComparedAsStored(key.path()))) {
            return true;
        }

        CriteriaBuilder criteriaBuilder = context.entityManager().getCriteriaBuilder();
        CriteriaQuery<Tuple> query = criteriaBuilder.createTupleQuery();
        Root<E> row = query.from(entityType);
        query.select(criteriaBuilder.tuple(keys.stream().<Selection<?>>map(key -> key.on(row).path()).toList()));

        return context.entityManager()
                .createQuery(query.where(isIdentified(criteriaBuilder, row)))
                // Nothing is left to flush, the page having just been read, and a walk in a single transaction would
                // look for changes in every entity it returned so far once more per page
                .setQueryFlushMode(NO_FLUSH)
                .getResultList()
                .stream()
                .anyMatch(stored -> Cursors.isBoundary(position, () -> IntStream.range(0, keys.size())
                        .mapToObj(index -> format(keys.get(index), stored.get(index)))
                        .toList()));
    }

    /**
     * Formats a key of the stored row as the token carries it.
     * <p>
     * The driver of PostgreSQL reads a {@code Double} over a {@code real} column from its text at first, such as 11.3,
     * then from its binary value once the statement ran a few times, 11.300000190734863: either stands for the other.
     *
     * @param copy   The key the token carries
     * @param stored The value the key was read with
     * @return The textual key, the one of the token when both are the same
     */
    private String format(Bound<?> copy, Object stored) {
        boolean same = copy.value() instanceof Double carried && stored instanceof Double read && textOf(carried).equals(textOf(read));
        return context.cursorKeyCodec().format(copy.criterion().property(), same ? copy.value() : stored);
    }

    private static String textOf(Double value) {
        return value == value.floatValue() ? Float.toString(value.floatValue()) : value.toString();
    }

    /**
     * Checks if a key is compared with the stored row rather than with the copy.
     * <p>
     * One spread over several columns is not: Oracle and SQL Server cannot order them against those a subquery returns,
     * and what Hibernate sends instead keeps the rows coming before the stored one.
     *
     * @param path The path to the key
     * @return {@code true} if the key is compared with the stored row, {@code false} if it is with the copy
     */
    private static boolean isComparedAsStored(Path<?> path) {
        return AttributePaths.isSingleColumn(path) && !AttributePaths.isExact(path);
    }

    /**
     * Compares a key with the one of the boundary row.
     *
     * @param <Y>             The type of the key
     * @param criteriaBuilder The builder to use
     * @param query           The query being built, to create the subquery from
     * @param key             The key to compare
     * @param stored          {@code true} to compare it with the stored row, {@code false} with the copy
     * @return The corresponding comparisons
     */
    private <Y extends Comparable<? super Y>> Comparison compare(CriteriaBuilder criteriaBuilder, CommonAbstractCriteria query, Bound<Y> key, boolean stored) {
        boolean collated = linguistic && AttributePaths.isText(key.path());
        if (!isComparedAsStored(key.path()) || !stored && !collated) {
            return key.compare(criteriaBuilder);
        }

        Subquery<Y> subquery = query.subquery(AttributePaths.javaTypeOf(key.path()));
        Root<E> row = subquery.from(entityType);
        subquery.select(key.on(row).path()).where(stored ? isIdentified(criteriaBuilder, row) : criteriaBuilder.disjunction());

        boolean ascending = key.criterion().ascending();
        if (!collated) {
            return Comparison.of(criteriaBuilder, key.path(), subquery, ascending);
        }
        // A parameter is sent as the type of the column it is compared with, which the function hides: the copy takes it
        // from the subquery on that column, which finds no row
        Expression<Y> boundary = stored ? subquery : criteriaBuilder.coalesce(subquery, key.value());
        return Comparison.of(criteriaBuilder, collationKey(criteriaBuilder, key.path()), collationKey(criteriaBuilder, boundary), ascending);
    }

    /**
     * Gets what Oracle orders a text on, declared as a text for the criteria to compare it.
     *
     * @param criteriaBuilder The builder to use
     * @param text            The text to order
     * @return The corresponding expression
     */
    private static Expression<String> collationKey(CriteriaBuilder criteriaBuilder, Expression<?> text) {
        return criteriaBuilder.function("nlssort", String.class, text);
    }

    /**
     * Checks if the texts are ordered by the rules of a language they are not compared by, which only Oracle does.
     *
     * @param entityManager The entity manager to read the setting of the session with
     * @return {@code true} if the texts are to be compared through {@code nlssort}, {@code false} otherwise
     */
    private static boolean isLinguistic(EntityManager entityManager) {
        SessionFactoryImplementor sessionFactory = entityManager.getEntityManagerFactory().unwrap(SessionFactoryImplementor.class);
        if (!(sessionFactory.getJdbcServices().getDialect() instanceof OracleDialect)) {
            return false;
        }
        return !"BINARY".equals(entityManager
                .createNativeQuery("select sys_context('USERENV', 'NLS_SORT') from dual", String.class)
                .setQueryFlushMode(NO_FLUSH)
                .getSingleResult());
    }

    /**
     * Builds the predicate finding the stored row by its identifier.
     *
     * @param criteriaBuilder The builder to use
     * @param row             The root to find the row on
     * @return The corresponding predicate
     */
    private Predicate isIdentified(CriteriaBuilder criteriaBuilder, Root<E> row) {
        return criteriaBuilder.and(keys.stream()
                .filter(key -> identifiers.contains(key.criterion().property()))
                .map(key -> criteriaBuilder.equal(key.on(row).path(), key.value()))
                .toArray(Predicate[]::new));
    }

}
