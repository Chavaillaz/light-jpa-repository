package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.Pageables.toPage;
import static jakarta.persistence.LockModeType.PESSIMISTIC_FORCE_INCREMENT;
import static jakarta.persistence.LockModeType.PESSIMISTIC_READ;
import static jakarta.persistence.LockModeType.PESSIMISTIC_WRITE;
import static java.lang.Math.min;
import static java.util.Objects.requireNonNull;
import static org.hibernate.query.restriction.Restriction.unrestricted;
import static org.hibernate.query.sqm.tree.spi.SqmJoinType.LEFT;

import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockScope;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaDelete;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.hibernate.Hibernate;
import org.hibernate.LockMode;
import org.hibernate.Timeouts;
import org.hibernate.engine.spi.EntityEntry;
import org.hibernate.engine.spi.PersistenceContext;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.query.SelectionQuery;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaCriteriaQuery;
import org.hibernate.query.restriction.Restriction;
import org.hibernate.query.specification.SelectionSpecification;
import org.hibernate.query.sqm.tree.spi.SqmCopyContext;
import org.hibernate.query.sqm.tree.spi.from.SqmAttributeJoin;
import org.hibernate.query.sqm.tree.spi.from.SqmFrom;
import org.hibernate.query.sqm.tree.spi.from.SqmJoin;
import org.hibernate.query.sqm.tree.spi.from.SqmRoot;
import org.hibernate.query.sqm.tree.spi.select.SqmSelectStatement;
import org.jspecify.annotations.Nullable;

/**
 * Typed queries of an entity type, built from the Hibernate {@link Restriction restrictions}, checked at compile
 * time against the static metamodel, and from the additional {@link Criteria criteria}, which express what the
 * restrictions cannot, such as the correlated subqueries.
 * <p>
 * One instance is shared by every repository over the same entity, what belongs to a repository travelling with
 * the {@link RepositoryContext} of each call. The total number of matching items is always derived from the very
 * same query as the results, so that the two cannot drift apart.
 *
 * @param <E> The type of the managed entity
 */
public class EntityQueries<E> {

    /**
     * The queries of each entity type, held in a {@link ClassValue} rather than in a map keyed by the class, so
     * that the cache cannot keep a class loader alive after a redeployment.
     */
    private static final ClassValue<EntityQueries<?>> QUERIES = new ClassValue<>() {

        @Override
        protected EntityQueries<?> computeValue(Class<?> type) {
            return create(type);
        }

    };

    /**
     * The number of entities whose fetched associations are loaded by a single query, few enough for an identifier of
     * ten columns to stay below the 2100 parameters SQL Server binds.
     */
    private static final int FETCH_BATCH_SIZE = 200;

    /**
     * The type of the managed entity.
     */
    protected final Class<E> entityType;

    /**
     * The ordering rules of the entity type.
     */
    protected final EntityOrdering<E> ordering;

    /**
     * Creates the queries of an entity type.
     * <p>
     * Prefer {@link #of(Class)}, which shares one instance per entity type.
     *
     * @param entityType The type of the managed entity
     * @param ordering   The ordering rules of the entity type
     */
    public EntityQueries(Class<E> entityType, EntityOrdering<E> ordering) {
        this.entityType = entityType;
        this.ordering = ordering;
    }

    /**
     * Gets the queries of the given entity type, shared by every repository over that entity.
     *
     * @param <E>        The type of the managed entity
     * @param entityType The type of the managed entity
     * @return The corresponding queries
     */
    @SuppressWarnings("unchecked")
    public static <E> EntityQueries<E> of(Class<E> entityType) {
        // A ClassValue loses the link between a class and the value computed from it, which holds by construction
        return (EntityQueries<E>) QUERIES.get(entityType);
    }

    /**
     * Creates the queries of an entity type, its type parameter being captured so that the entity type and its
     * ordering rules agree.
     *
     * @param <T>        The type of the managed entity
     * @param entityType The type of the managed entity
     * @return The corresponding queries
     */
    private static <T> EntityQueries<T> create(Class<T> entityType) {
        return new EntityQueries<>(entityType, EntityOrdering.of(entityType));
    }

    /**
     * Appends a predicate to the restriction of a query, the existing one being possibly absent.
     *
     * @param criteriaBuilder The builder to combine the predicates with
     * @param query           The query to restrict
     * @param predicate       The predicate to append
     */
    protected static void restrict(CriteriaBuilder criteriaBuilder, CriteriaQuery<?> query, Predicate predicate) {
        query.where(and(criteriaBuilder, query.getRestriction(), predicate));
    }

    /**
     * Combines two predicates, the first one being possibly absent.
     *
     * @param criteriaBuilder The builder to combine the predicates with
     * @param existing        The predicate to combine with, or {@code null}
     * @param predicate       The predicate to append
     * @return The combined predicate
     */
    protected static Predicate and(CriteriaBuilder criteriaBuilder, @Nullable Predicate existing, Predicate predicate) {
        return existing == null ? predicate : criteriaBuilder.and(existing, predicate);
    }

    /**
     * Checks that a criteria returned a predicate: without one a query would match every entity, all of which a bulk
     * deletion would delete.
     *
     * @param predicate The predicate the criteria returned
     * @return The very same predicate
     * @throws NullPointerException if the criteria returned none
     */
    static Predicate required(@Nullable Predicate predicate) {
        return requireNonNull(predicate, "The criteria returned no predicate: return criteriaBuilder.conjunction() to match every entity");
    }

    /**
     * Checks if the given root joins what may match several rows per entity, directly or through another join or a
     * treat: a to-many association, or a join following no association at all, such as an entity join. The entity
     * is otherwise duplicated in the results once per matching row, which also breaks the pagination and the count.
     *
     * @param from The root or join to inspect
     * @return {@code true} if the joins may produce duplicated rows, {@code false} otherwise
     */
    protected static boolean hasCollectionJoin(From<?, ?> from) {
        // A fetched collection is left out, Hibernate listing each entity once whatever the size of it
        return joinsOf(from).anyMatch(join -> !(join instanceof SqmAttributeJoin<?, ?>) || isCollection(join) && !isFetched(join));
    }

    /**
     * Gets the joins of the given root at any depth, the fetched ones included. They are read from the Hibernate query
     * tree, since {@link From#getJoins()} leaves out every join but the attribute ones, and a join made through a
     * treat belongs to that treat rather than to the from it downcasts.
     *
     * @param from The root or join to inspect
     * @return The corresponding joins
     */
    private static Stream<SqmJoin<?, ?>> joinsOf(From<?, ?> from) {
        SqmFrom<?, ?> sqmFrom = (SqmFrom<?, ?>) from;
        return Stream.concat(
                sqmFrom.getSqmJoins().stream().flatMap(EntityQueries::withJoins),
                sqmFrom.getSqmTreats().stream().flatMap(EntityQueries::joinsOf));
    }

    private static Stream<SqmJoin<?, ?>> withJoins(SqmJoin<?, ?> join) {
        return Stream.concat(Stream.of(join), joinsOf(join));
    }

    private static boolean isFetched(SqmJoin<?, ?> join) {
        return join instanceof SqmAttributeJoin<?, ?> attributeJoin && attributeJoin.isFetched();
    }

    private static boolean isCollection(SqmJoin<?, ?> join) {
        return join instanceof SqmAttributeJoin<?, ?> attributeJoin && attributeJoin.getAttribute().isCollection();
    }

    /**
     * Gets the Hibernate session behind the entity manager, which a container may inject as a proxy implementing
     * nothing but the JPA interface, such as the transaction scoped one of WildFly.
     *
     * @param context The repository to get the session of
     * @return The session behind the entity manager of the repository
     */
    static SessionImplementor sessionOf(RepositoryContext<?> context) {
        // Unwraps the persistence context and not the session, a client proxy of Weld giving itself back in its place
        return (SessionImplementor) context.entityManager().unwrap(PersistenceContext.class).getSession();
    }

    /**
     * Builds the selection query matching the given restriction and additional criteria, ordered by the requested
     * criteria or by the default ones.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, {@code null} or {@link Restriction#unrestricted()} to match all
     *                    the entities
     * @param criteria    The additional criteria to apply, or {@code null}
     * @param sort        The requested ordering, {@link Sort#NONE} to apply the default ordering of the repository
     * @return The corresponding query
     * @throws IllegalArgumentException if the ordering refers to an unknown property or to a collection
     */
    public SelectionQuery<E> createQuery(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria, Sort sort) {
        boolean semiJoined = joinsCollection(context, restriction, criteria);

        return SelectionSpecification.create(entityType)
                // A restriction moved into the semi join must not join the root a second time
                .restrict(restriction == null || semiJoined ? unrestricted() : restriction)
                .augment((criteriaBuilder, query, selected) -> {
                    Root<E> root = exactly(selected);
                    if (semiJoined) {
                        restrict(criteriaBuilder, query, semiJoin(criteriaBuilder, query, root, restriction, criteria));
                    } else if (criteria != null) {
                        restrict(criteriaBuilder, query, required(criteria.toPredicate(criteriaBuilder, query, root)));
                    }
                    query.orderBy(ordering.buildOrders(context, root, sort));
                })
                .createQuery(sessionOf(context));
    }

    /**
     * Gets the root of a specification as the one of the entity it was created for, as it is for every query of this
     * class. Hibernate types it as the root of a possible subtype, which only a specification created from a query may
     * select.
     *
     * @param <T>  The type of the entity
     * @param root The root an augmentation is given
     * @return The same root
     */
    @SuppressWarnings("unchecked")
    private static <T> Root<T> exactly(Root<? extends T> root) {
        return (Root<T>) root;
    }

    /**
     * Checks whether the given restriction and criteria join what may duplicate the root entity, see
     * {@link #hasCollectionJoin(From)}.
     * <p>
     * What they join is only known once they are applied, so they are applied to a throwaway root, which issues
     * no query.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to inspect, or {@code null}
     * @param criteria    The criteria to inspect, or {@code null}
     * @return {@code true} if applying them to a root would duplicate it, {@code false} otherwise
     */
    protected boolean joinsCollection(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria) {
        return (restriction != null || criteria != null) && hasCollectionJoin(rootOf(applied(context, restriction, criteria)));
    }

    /**
     * Gets the criteria a query to limit or to count is written with: the given one, unless it fetches a to-many
     * association. Hibernate lists each entity once then, but the rows a database limits and counts are the ones of
     * the association, so that the entities are selected without it, and completed by
     * {@link #loadFetched(RepositoryContext, Criteria, Criteria, List)}.
     *
     * @param context  The repository the query is written for
     * @param criteria The criteria of the query, or {@code null}
     * @return The very same criteria when it fetches no to-many association, or when it joins one as well, being moved
     * into a semi join anyway
     */
    private @Nullable Criteria<E> limitable(RepositoryContext<E> context, @Nullable Criteria<E> criteria) {
        if (criteria == null) {
            return null;
        }

        CriteriaQuery<E> applied = applied(context, null, criteria);
        SqmRoot<?> root = rootOf(applied);
        if (hasCollectionJoin(root) || joinsOf(root).noneMatch(EntityQueries::isCollection)) {
            return criteria;
        }

        // An outer fetch nothing refers to selects nothing, which a database is not able to tell
        List<SqmJoin<?, ?>> leftOut = leaveOutCollections(root);
        if (joinsOf(root).noneMatch(EntityQueries::isCollection)
                && leftOut.stream().allMatch(join -> join.getSqmJoinType() == LEFT)
                && !refersTo(applied, leftOut)) {
            return (criteriaBuilder, query, limited) -> {
                Predicate predicate = criteria.toPredicate(criteriaBuilder, query, limited);
                leaveOutCollections((SqmRoot<E>) limited);
                return predicate;
            };
        }
        return (criteriaBuilder, query, limited) -> semiJoin(criteriaBuilder, query, limited, null, criteria);
    }

    /**
     * Gets the criteria a query to count is written with: the given one, unless what it fetches with an outer join
     * decides which entities match. Hibernate leaves such a fetch and the joins behind it out of a count, and would
     * reach what the criteria refers to there through an inner join: they are then turned into plain joins, which it
     * keeps.
     * <p>
     * A root treated as a subtype has to be selected, see {@link #isTreated(Root)}, which Hibernate only does to count
     * distinct entities.
     *
     * @param context   The repository the query is written for
     * @param limitable The criteria of the query, see {@link #limitable(RepositoryContext, Criteria)}
     * @return The very same criteria when it matches the same entities without what it fetches
     */
    private @Nullable Criteria<E> countable(RepositoryContext<E> context, @Nullable Criteria<E> limitable) {
        if (limitable == null) {
            return null;
        }

        CriteriaQuery<E> applied = applied(context, null, limitable);
        SqmRoot<?> root = rootOf(applied);
        if (isTreated(root)) {
            return (criteriaBuilder, query, counted) -> {
                ((AbstractQuery<?>) query).distinct(true);
                return limitable.toPredicate(criteriaBuilder, query, counted);
            };
        }

        List<SqmJoin<?, ?>> leftOut = joinsOf(root)
                .filter(join -> isFetched(join) && join.getSqmJoinType() == LEFT)
                .flatMap(EntityQueries::withJoins)
                .toList();
        root.removeLeftFetchJoins();
        if (leftOut.isEmpty() || leftOut.stream().allMatch(join -> join.getSqmJoinType() == LEFT) && !refersTo(applied, leftOut)) {
            return limitable;
        }
        return (criteriaBuilder, query, counted) -> {
            Predicate predicate = limitable.toPredicate(criteriaBuilder, query, counted);
            joinsOf(counted).filter(EntityQueries::isFetched).forEach(join -> ((SqmAttributeJoin<?, ?>) join).clearFetched());
            return predicate;
        };
    }

    /**
     * Checks whether a criteria treats the entity as a subtype, to read an attribute of that subtype. Hibernate then
     * reads the root as if it held nothing else, unless the query selects it.
     *
     * @param root The root the criteria was applied to
     * @return {@code true} if the root is treated as a subtype, {@code false} otherwise
     */
    private static boolean isTreated(Root<?> root) {
        return !((SqmRoot<?>) root).getSqmTreats().isEmpty();
    }

    /**
     * Leaves out of a root the collections it fetches with an outer join, and whatever is joined behind them. The
     * associations to a single entity it fetches stay, as plain joins, since they multiply no row.
     *
     * @param root The root to select without its collections
     * @return The joins left out
     */
    private static List<SqmJoin<?, ?>> leaveOutCollections(SqmRoot<?> root) {
        joinsOf(root)
                .filter(join -> isFetched(join) && withJoins(join).noneMatch(EntityQueries::isCollection))
                .forEach(join -> ((SqmAttributeJoin<?, ?>) join).clearFetched());

        List<SqmJoin<?, ?>> leftOut = root.getSqmJoins().stream()
                .filter(join -> isFetched(join) && join.getSqmJoinType() == LEFT)
                .flatMap(EntityQueries::withJoins)
                .toList();
        root.removeLeftFetchJoins();
        return leftOut;
    }

    /**
     * Checks whether a query refers to any of the given joins, which its root does not hold any more.
     *
     * @param query The query to inspect
     * @param joins The joins to look for
     * @return {@code true} if the query refers to at least one of them, {@code false} otherwise
     */
    private static boolean refersTo(CriteriaQuery<?> query, List<SqmJoin<?, ?>> joins) {
        SqmCopyContext copies = SqmCopyContext.simpleContext();
        // Copying a query copies every join it refers to
        ((SqmSelectStatement<?>) query).copy(new SqmCopyContext() {

            @Override
            public <T> @Nullable T getCopy(T original) {
                return copies.getCopy(original);
            }

            @Override
            public <T> T registerCopy(T original, T copy) {
                // A join behind another one is copied along with it and then for itself, which a simple context refuses
                return copies.getCopy(original) == null ? copies.registerCopy(original, copy) : copy;
            }

        });
        return joins.stream().anyMatch(join -> copies.getCopy(join) != null);
    }

    /**
     * Loads what the given criteria fetches for the entities a limited query selected without it.
     *
     * @param context   The repository the query is written for
     * @param criteria  The criteria of the query, or {@code null}
     * @param limitable The criteria the entities were selected with, see {@link #limitable(RepositoryContext, Criteria)}
     * @param entities  The selected entities
     */
    private void loadFetched(RepositoryContext<E> context, @Nullable Criteria<E> criteria, @Nullable Criteria<E> limitable, List<E> entities) {
        if (criteria == limitable) {
            return;
        }

        for (int start = 0; start < entities.size(); start += FETCH_BATCH_SIZE) {
            List<E> batch = entities.subList(start, min(start + FETCH_BATCH_SIZE, entities.size()));
            createQuery(context, null, Criteria.allOf(criteria, (criteriaBuilder, query, root) -> root.in(batch)), Sort.NONE).getResultList();
        }
    }

    /**
     * Applies the given restriction and criteria to a throwaway query, to know what they join and fetch.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, or {@code null}
     * @param criteria    The criteria to apply, or {@code null}
     * @return The query they were applied to, which is never sent
     */
    private CriteriaQuery<E> applied(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria) {
        CriteriaBuilder criteriaBuilder = context.entityManager().getCriteriaBuilder();
        CriteriaQuery<E> query = criteriaBuilder.createQuery(entityType);
        return query.where(toPredicate(criteriaBuilder, query, query.from(entityType), restriction, criteria));
    }

    private static SqmRoot<?> rootOf(CriteriaQuery<?> query) {
        return (SqmRoot<?>) query.getRoots().iterator().next();
    }

    /**
     * Builds the predicate keeping the entities matching the given restriction and criteria as a semi join: both
     * are applied to a correlated {@code exists} subquery, which never duplicates the root entity.
     * <p>
     * A {@code distinct} would not do: a {@code select distinct} may only be ordered by expressions of its select
     * list, which the databases enforce as soon as the ordering reaches a joined attribute.
     *
     * @param criteriaBuilder The builder to use
     * @param query           The query being built, to create the subquery from
     * @param root            The root entity of the query
     * @param restriction     The restriction to apply, or {@code null}
     * @param criteria        The criteria to apply, or {@code null}
     * @return The corresponding predicate
     */
    protected Predicate semiJoin(CriteriaBuilder criteriaBuilder, CommonAbstractCriteria query, Root<E> root, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria) {
        Subquery<E> matching = query.subquery(entityType);
        Root<E> matched = matching.from(entityType);

        // Comparing the two roots as entities correlates them on the identifier, whatever it is made of
        Predicate predicate = criteriaBuilder.equal(matched, root);
        if (restriction != null) {
            predicate = criteriaBuilder.and(predicate, restriction.toPredicate(matched, criteriaBuilder));
        }
        if (criteria != null) {
            predicate = criteriaBuilder.and(predicate, required(criteria.toPredicate(criteriaBuilder, matching, matched)));
        }

        // Selected as itself, a root treated as a subtype being otherwise read as if it held nothing else
        return criteriaBuilder.exists(matching.select(matched).where(predicate));
    }

    /**
     * Combines the given restriction and additional criteria into the predicate restricting a query, either one
     * being possibly absent, so that every query but the paginated search combines them the same way.
     *
     * @param criteriaBuilder The builder to use
     * @param query           The query being built, to create the subqueries of the criteria from
     * @param root            The root entity of the query
     * @param restriction     The restriction to apply, or {@code null}
     * @param criteria        The additional criteria to apply, or {@code null}
     * @return The corresponding predicate, or {@code null} when neither is given
     */
    protected @Nullable Predicate toPredicate(CriteriaBuilder criteriaBuilder, CommonAbstractCriteria query, Root<E> root, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria) {
        Predicate predicate = null;
        if (restriction != null) {
            predicate = restriction.toPredicate(root, criteriaBuilder);
        }
        if (criteria != null) {
            predicate = and(criteriaBuilder, predicate, required(criteria.toPredicate(criteriaBuilder, query, root)));
        }
        return predicate;
    }

    /**
     * Searches for the entities matching the given restriction and additional criteria.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, {@code null} or {@link Restriction#unrestricted()} to match all
     *                    the entities
     * @param criteria    The additional criteria to apply, or {@code null}
     * @param pageable    The requested page and ordering, {@link Pageable#UNPAGED} to return all the matching
     *                    entities with the default ordering of the repository
     * @return The entities of the requested page with the total number of matching entities
     * @throws IllegalArgumentException if the requested ordering refers to an unknown property or to a collection
     * @see #createQuery(RepositoryContext, Restriction, Criteria, Sort)
     */
    public PaginationResult<E> search(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria, Pageable pageable) {
        Criteria<E> limitable = pageable.isPaginated() ? limitable(context, criteria) : criteria;
        SelectionQuery<E> query = createQuery(context, restriction, limitable, pageable.sort());

        if (pageable.isPaginated()) {
            // An offset overflowing an int is rejected by the providers, and such a page is empty anyway
            List<E> items = Pageables.overflows(pageable) ? List.of() : query.setPage(toPage(pageable)).getResultList();
            loadFetched(context, criteria, limitable, items);

            // A page that is not full ends the results, unless it is past them. The total is otherwise counted from the
            // same query, save for what it only fetches
            boolean last = items.size() < pageable.size() && (!items.isEmpty() || pageable.page() == 0);
            long totalItems = last
                    ? (long) pageable.page() * pageable.size() + items.size()
                    : createQuery(context, restriction, countable(context, limitable), pageable.sort()).getResultCount();
            return PaginationResult.of(items, pageable.page(), pageable.size(), totalItems);
        }

        return PaginationResult.single(query.getResultList());
    }

    /**
     * Searches for the entities of a related type matching the given restriction, for the repositories exposing
     * the entities gravitating around the managed one, such as the children of an association.
     * <p>
     * The results are ordered by the identifier of the related type, the ordering rules of the repository only
     * describing the entity it manages. Order them on business attributes by writing the query in the repository
     * managing the related type.
     *
     * @param context     The repository the query is written for
     * @param <R>         The type of the related entity
     * @param relatedType The type of the related entity
     * @param restriction The restriction to apply, {@code null} or {@link Restriction#unrestricted()} to match all
     *                    the entities
     * @return The matching entities, ordered by their identifier
     */
    public <R> List<R> search(RepositoryContext<E> context, Class<R> relatedType, @Nullable Restriction<? super R> restriction) {
        EntityOrdering<R> relatedOrdering = EntityOrdering.of(relatedType);

        return SelectionSpecification.create(relatedType)
                .restrict(restriction == null ? unrestricted() : restriction)
                .augment((criteriaBuilder, query, root) -> query.orderBy(
                        relatedOrdering
                                .getIdPaths(context.entityManager(), exactly(root))
                                .map(criteriaBuilder::asc)
                                .toList()))
                .createQuery(sessionOf(context))
                .getResultList();
    }

    /**
     * Counts the entities matching the given restriction and additional criteria.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, {@code null} or {@link Restriction#unrestricted()} to count all
     *                    the entities
     * @param criteria    The additional criteria to apply, or {@code null}
     * @return The total number of matching entities
     */
    public long count(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria) {
        return createQuery(context, restriction, countable(context, limitable(context, criteria)), Sort.NONE).getResultCount();
    }

    /**
     * Checks whether at least one entity matches the given restriction and additional criteria.
     * <p>
     * Unlike {@link #count(RepositoryContext, Restriction, Criteria)}, the database stops at the first matching row,
     * and no entity is hydrated.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, {@code null} or {@link Restriction#unrestricted()} to match all
     *                    the entities
     * @param criteria    The additional criteria to apply, or {@code null}
     * @return {@code true} if at least one entity matches, {@code false} otherwise
     */
    public boolean exists(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria) {
        HibernateCriteriaBuilder criteriaBuilder = sessionOf(context).getCriteriaBuilder();
        JpaCriteriaQuery<Object> query = criteriaBuilder.createQuery(Object.class);
        Root<E> root = query.from(entityType);

        // Semi joined when it fetches anything, which only a query selecting the entity can do
        Predicate predicate = criteria != null && joinsOf(rootOf(applied(context, null, criteria))).anyMatch(EntityQueries::isFetched)
                ? semiJoin(criteriaBuilder, query, root, restriction, criteria)
                : toPredicate(criteriaBuilder, query, root, restriction, criteria);
        if (predicate != null) {
            query.where(predicate);
        }

        // Selecting a root treated as a subtype would load it, which counting a first distinct one does not
        if (isTreated(root)) {
            return sessionOf(context)
                    .createSelectionQuery(query.select(root).distinct(true).fetch(1))
                    .getResultCount() > 0;
        }

        // Left unordered, and listed since getSingleResult() throws when nothing matches
        return !context.entityManager()
                .createQuery(query.select(criteriaBuilder.literal(1)))
                .setMaxResults(1)
                .getResultList()
                .isEmpty();
    }

    /**
     * Deletes every entity matching the given restriction and additional criteria, in a single statement.
     * <p>
     * This is a bulk deletion: it does not cascade, does not honour {@code orphanRemoval}, does not run the
     * {@code @PreRemove} callbacks and leaves the already loaded entities in the persistence context. It cannot
     * join an association either, so restrict on the attributes of the entity itself, or use a subquery such as
     * {@link Criteria#exists(Class, String, java.util.function.BiFunction)}. To restrict on the attributes of a
     * subtype, delete with the queries of that subtype: Hibernate can fail on a criteria treating the entity as one,
     * or find fewer entities than a search.
     * <p>
     * It must not be restricted by a collection the entity holds in a table of its own, be it an element collection or
     * an association with a join table: Hibernate empties that table for the matching entities first, and then finds
     * none of them to delete.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, {@code null} or {@link Restriction#unrestricted()} to delete
     *                    every entity
     * @param criteria    The additional criteria to apply, or {@code null}
     * @return The number of deleted entities
     * @throws IllegalArgumentException if the criteria fetches anything, a bulk deletion loading nothing
     */
    public int delete(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria) {
        CriteriaBuilder criteriaBuilder = context.entityManager().getCriteriaBuilder();
        CriteriaDelete<E> delete = criteriaBuilder.createCriteriaDelete(entityType);
        Root<E> root = delete.from(entityType);

        Predicate predicate = toPredicate(criteriaBuilder, delete, root, restriction, criteria);
        joinsOf(root).filter(EntityQueries::isFetched).findFirst().ifPresent(fetch -> {
            throw new IllegalArgumentException("Cannot delete with a criteria fetching property %s: a bulk deletion loads nothing".formatted(fetch.getAttribute().getName()));
        });
        if (predicate != null) {
            delete.where(predicate);
        }

        return context.entityManager()
                .createStatement(delete)
                .execute();
    }

    /**
     * Gets the first entity matching the given restriction and additional criteria, following the requested
     * ordering.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, or {@code null}
     * @param criteria    The additional criteria to apply, or {@code null}
     * @param sort        The requested ordering, {@link Sort#NONE} to apply the default ordering of the repository
     * @return The corresponding entity, or {@link Optional#empty()} if none matches
     * @throws IllegalArgumentException if the ordering refers to an unknown property or to a collection
     * @see #createQuery(RepositoryContext, Restriction, Criteria, Sort)
     */
    public Optional<E> first(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria, Sort sort) {
        return first(context, restriction, criteria, sort, LockModeType.NONE);
    }

    /**
     * Gets the first entity matching the given restriction and additional criteria, following the requested
     * ordering, holding the requested lock on its row.
     * <p>
     * This is how the next row to process is claimed: the ordering makes the choice deterministic, and a pessimistic
     * lock keeps a concurrent transaction from claiming the same row. Under {@code READ COMMITTED}, the entity returned
     * still matches once locked: one that no longer does, another transaction having changed it while this one was
     * waiting for its lock, is passed over for the next one, its row staying locked until the end of the transaction
     * all the same. A stricter isolation level may hide what changed in the other rows its criteria read.
     * <p>
     * Concurrent claims select the same first row, so that each waits for the transaction holding it to end, for as
     * long as the lock timeout of the session allows: when the processing takes long, mark the entity as taken and
     * commit before it, or the workers run one after the other. In a session skipping the locked rows, each takes the
     * next free one instead on PostgreSQL. Other databases may lock every row they sort, or limit the rows before they
     * skip any, so that a claim finds none while another transaction holds the first one.
     * <p>
     * Claim before reading the entities in the same transaction: one it already holds is returned in the state it was
     * read with, an {@link OptimisticLockException} being thrown if it is versioned and was changed since.
     * <p>
     * Prefer ordering such a claim on attributes of the entity itself, and filtering it on them or through a subquery.
     * PostgreSQL, among others, refuses to lock the nullable side of an outer join, such as the one a nested property
     * is ordered through, and Oracle the rows of a limited join: the row is then locked by a second statement, as that
     * of an entity spread over several tables, or associated with one having a {@code @SQLRestriction}. The claim
     * throws an {@link OptimisticLockException} if the row was deleted in between, and Hibernate refuses to skip the
     * locked rows.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, or {@code null}
     * @param criteria    The additional criteria to apply, or {@code null}
     * @param sort        The requested ordering, {@link Sort#NONE} to apply the default ordering of the repository
     * @param lockMode    The lock to hold on the row until the end of the transaction,
     *                    {@link LockModeType#NONE} to take none
     * @return The corresponding entity, or {@link Optional#empty()} if none matches, or none a session skipping the
     * locked rows finds free
     * @throws IllegalArgumentException if the ordering refers to an unknown property or to a collection
     * @throws IllegalStateException    if the transaction keeps selecting an entity that no longer matches once
     *                                  locked, its isolation level hiding what another one changed, or if the session
     *                                  skips the locked rows where Hibernate locks the row with a second statement
     */
    public Optional<E> first(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria, Sort sort, LockModeType lockMode) {
        // An entity passed over keeps its version, only raised once the entity is known to match
        LockModeType rowLock = lockMode == PESSIMISTIC_FORCE_INCREMENT ? PESSIMISTIC_WRITE : lockMode;
        boolean pessimistic = rowLock == PESSIMISTIC_WRITE || rowLock == PESSIMISTIC_READ;

        Criteria<E> limitable = limitable(context, criteria);
        E passedOver = null;
        while (true) {
            Set<?> held = pessimistic ? sessionOf(context).getStatistics().getEntityKeys() : Set.of();
            // Listed rather than streamed, a result stream having to be closed by the caller
            Optional<E> first = createQuery(context, restriction, limitable, sort)
                    .setLockMode(rowLock)
                    .setMaxResults(1)
                    .getResultList()
                    .stream()
                    .findFirst();
            if (first.isEmpty() || !pessimistic) {
                loadFetched(context, criteria, limitable, first.stream().toList());
                return first;
            }

            E entity = first.get();
            if (entity != passedOver) {
                lockHeld(context, held, entity, rowLock);
            }
            if (stillMatches(context, restriction, limitable, sort, rowLock, entity)) {
                if (lockMode != rowLock) {
                    // Both given, since a session having a lock timeout would lock the collections of the entity as
                    // well, and one skipping the locked rows be refused here
                    context.entityManager().lock(entity, lockMode, Timeouts.WAIT_FOREVER, PessimisticLockScope.NORMAL);
                }
                loadFetched(context, criteria, limitable, List.of(entity));
                return first;
            }
            if (entity == passedOver) {
                // Nobody else can change the row once it is locked, so it would be selected and passed over forever
                throw new IllegalStateException("The transaction keeps selecting an entity that no longer matches once locked, its isolation level hiding what another one changed: claim it under READ COMMITTED");
            }
            passedOver = entity;
        }
    }

    /**
     * Locks an entity the session already held when a query selected it, unless it took a stronger lock on it before.
     * <p>
     * Hibernate notes the lock of the query on it all the same, but when that takes a second statement, only sends it
     * for the entities the query has just loaded.
     *
     * @param context  The repository the query was written for
     * @param held     The keys of the entities the session held before the query
     * @param entity   The selected entity
     * @param lockMode The lock to hold on the row of the entity
     */
    private void lockHeld(RepositoryContext<E> context, Set<?> held, E entity, LockModeType lockMode) {
        EntityEntry entry = sessionOf(context)
                .getPersistenceContext()
                .getEntry(Hibernate.unproxy(entity));
        if (held.contains(entry.getEntityKey()) && entry.getLockMode() == LockMode.fromJpaLockMode(lockMode)) {
            entry.setLockMode(LockMode.READ);
            // Waits for the lock as the query does, whatever the session asks for
            context.entityManager().lock(entity, lockMode, Timeouts.WAIT_FOREVER);
        }
    }

    /**
     * Checks that an entity still matches once locked, by selecting it again with the query that found it.
     * <p>
     * Another transaction may have changed it while this one was waiting for the lock. When the query joins the
     * association of a nested ordering, the other tables of a joined hierarchy or a secondary table, Hibernate may lock
     * the row with a second statement, as on PostgreSQL, which reads its new state and matches it against nothing.
     * When a single statement does both, the database matches the row again, but not the ones its criteria read in a
     * subquery.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, or {@code null}
     * @param criteria    The additional criteria to apply, or {@code null}
     * @param sort        The requested ordering
     * @param lockMode    The lock held on the row of the entity
     * @param entity      The locked entity
     * @return {@code true} if the entity still matches, {@code false} otherwise
     */
    private boolean stillMatches(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria, Sort sort, LockModeType lockMode, E entity) {
        return !createQuery(context, restriction, Criteria.allOf(criteria, (criteriaBuilder, query, root) -> criteriaBuilder.equal(root, entity)), sort)
                // Locked again, a plain read coming from the snapshot of the transaction on MySQL by default
                .setLockMode(lockMode)
                .setMaxResults(1)
                .getResultList()
                .isEmpty();
    }

    /**
     * Scrolls through the entities matching the given restriction and criteria.
     * <p>
     * A page past the first one is sought from the row its token was issued for, as the database stores it, which takes
     * a second query unless the ordering is made of integers, booleans and UUIDs only.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, or {@code null}
     * @param criteria    The additional criteria to apply, or {@code null}
     * @param cursor      The requested position, size and ordering
     * @return The corresponding page with the tokens of the surrounding ones
     * @throws IllegalArgumentException if the ordering is not usable as a cursor key, if an ordering key of the
     *                                  boundary row is {@code null}, or if the cursor is malformed or was issued
     *                                  for another ordering
     * @throws IllegalStateException    if the page holds the very row it was requested after, which only a key
     *                                  reading back as another value than the one written brings about
     */
    public CursorResult<E> scroll(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria, Cursor cursor) {
        Sort resolvedSort = ordering.resolveSort(context, cursor.sort());

        // Refused before a single row is read, see EntityOrdering#requireSeekable
        resolvedSort.criteria().forEach(criterion -> ordering.requireSeekable(context, criterion.property()));

        CursorPosition position = Cursors.position(context.cursorCodec(), cursor, resolvedSort);
        Sort direction = Cursors.direction(resolvedSort, position);

        Criteria<E> limitable = limitable(context, criteria);
        List<Tuple> rows;
        if (position == null) {
            rows = fetch(context, restriction, limitable, null, direction, cursor.limit());
        } else {
            BoundaryRow<E> boundary = new BoundaryRow<>(context, ordering, resolvedSort, position);
            rows = fetch(context, restriction, limitable, boundary::seek, direction, cursor.limit());
            // Checked once the page is read, so that a change made in between is noticed as well
            if (!boundary.isUnchanged()) {
                rows = fetch(context, restriction, limitable, boundary::seekCopy, direction, cursor.limit());
            }
        }

        CursorResult<E> result = Cursors.toResult(
                context.cursorCodec(),
                rows.stream().map(row -> row.get(0, entityType)).toList(),
                rows.stream().<Supplier<List<String>>>map(row -> () -> Keysets.selectedValuesOf(row, resolvedSort, context.cursorKeyCodec())).toList(),
                cursor,
                resolvedSort,
                position);
        loadFetched(context, criteria, limitable, result.items());
        return result;
    }

    /**
     * Fetches the rows of a page, each entity with its ordering keys.
     *
     * @param context     The repository the query is written for
     * @param restriction The restriction to apply, or {@code null}
     * @param criteria    The additional criteria to apply, or {@code null}
     * @param seek        The criteria keeping the rows coming after the boundary one, or {@code null} for the first page
     * @param sort        The resolved ordering, already reversed when walking backwards
     * @param limit       The maximum number of rows to fetch
     * @return The corresponding rows
     */
    private List<Tuple> fetch(RepositoryContext<E> context, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria, @Nullable Criteria<E> seek, Sort sort, int limit) {
        CriteriaBuilder criteriaBuilder = context.entityManager().getCriteriaBuilder();
        CriteriaQuery<Tuple> query = criteriaBuilder.createTupleQuery();
        Root<E> root = query.from(entityType);

        // Semi joined when needed, a duplicated boundary row silently shortening the page
        Predicate predicate = joinsCollection(context, restriction, criteria)
                ? semiJoin(criteriaBuilder, query, root, restriction, criteria)
                : toPredicate(criteriaBuilder, query, root, restriction, criteria);
        if (seek != null) {
            predicate = and(criteriaBuilder, predicate, seek.toPredicate(criteriaBuilder, query, root));
        }
        if (predicate != null) {
            query.where(predicate);
        }

        Keysets.selectAlongside(criteriaBuilder, query, root, sort);
        query.orderBy(Keysets.toOrders(criteriaBuilder, root, sort));

        return context.entityManager()
                .createQuery(query)
                .setMaxResults(limit)
                .getResultList();
    }

}
