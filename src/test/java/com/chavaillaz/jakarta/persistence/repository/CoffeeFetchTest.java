package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.LotCursorTest.assertWalked;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.BLUE_MOUNTAIN;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.BOURBON_POINTU;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.GEISHA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.HARRAR;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.KONA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.MENU;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.SIDAMO;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.YIRGACHEFFE;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.coffee;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.namesOf;
import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.chavaillaz.jakarta.persistence.repository.example.CoffeeEntity;
import com.chavaillaz.jakarta.persistence.repository.example.CoffeeEntity_;
import com.chavaillaz.jakarta.persistence.repository.example.Coffees;
import com.chavaillaz.jakarta.persistence.repository.example.RoasterEntity;
import com.chavaillaz.jakarta.persistence.repository.example.RoasterEntity_;
import com.chavaillaz.jakarta.persistence.repository.example.TastingNoteEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TastingNoteEntity_;

/**
 * Hibernate lists an entity once whatever the size of the collection a criteria fetches with it, but the database
 * returns, limits and counts one row per element of that collection: the entities of a page have to be selected
 * without it, and completed afterwards.
 */
@DisplayName("A criteria fetching a collection")
class CoffeeFetchTest extends HibernateTest {

    private static final String LIBERICA = "Liberica";

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(CoffeeEntity.class, RoasterEntity.class, TastingNoteEntity.class);
    }

    /**
     * Two coffees of the menu have several notes, and the additional one has none.
     */
    @BeforeEach
    void brewTheMenu() {
        runInTransaction(Coffees::persistMenu);
        persist(coffee(LIBERICA));
    }

    private <T> T withQueries(BiFunction<EntityQueries<CoffeeEntity>, RepositoryContext<CoffeeEntity>, T> action) {
        return inTransaction(entityManager -> action.apply(EntityQueries.of(CoffeeEntity.class),
                new TestContext<>(entityManager, (builder, root) -> List.of(builder.asc(root.get("name"))), Map.of())));
    }

    private static Criteria<CoffeeEntity> fetchingNotes(JoinType type) {
        return (criteriaBuilder, query, root) -> {
            root.fetch(CoffeeEntity_.notes, type);
            return criteriaBuilder.conjunction();
        };
    }

    /**
     * Filters through the very collection it fetches, which Hibernate implements as a join.
     */
    @SuppressWarnings("unchecked")
    private static Criteria<CoffeeEntity> fetchingNotes(BiFunction<Root<CoffeeEntity>, From<CoffeeEntity, TastingNoteEntity>, Predicate> filter) {
        return (criteriaBuilder, query, root) -> filter.apply(root, (From<CoffeeEntity, TastingNoteEntity>) root.fetch(CoffeeEntity_.notes, LEFT));
    }

    /**
     * Fetches a single entity and filters on it, which multiplies no row.
     */
    @SuppressWarnings("unchecked")
    private static Criteria<CoffeeEntity> fetchingRoaster(BiFunction<CriteriaBuilder, From<CoffeeEntity, RoasterEntity>, Predicate> filter) {
        return (criteriaBuilder, query, root) ->
                filter.apply(criteriaBuilder, (From<CoffeeEntity, RoasterEntity>) root.fetch(CoffeeEntity_.roaster, LEFT));
    }

    private static Criteria<CoffeeEntity> fetchingRoaster() {
        return fetchingRoaster((criteriaBuilder, roaster) -> roaster.get(RoasterEntity_.name).isNotNull());
    }

    /**
     * Yirgacheffe has both a citrus and a floral note, so that a join on them returns it twice.
     */
    private static Stream<Arguments> fetchingCriteria() {
        return Stream.of(
                arguments(named("an outer fetch", fetchingNotes(LEFT)), List.of(BLUE_MOUNTAIN, BOURBON_POINTU, GEISHA, HARRAR, KONA, LIBERICA, SIDAMO, YIRGACHEFFE)),
                arguments(named("an inner fetch", fetchingNotes(INNER)), MENU),
                arguments(named("an inner join behind an outer fetch", fetchingNotes((root, notes) -> {
                    notes.join(TastingNoteEntity_.coffee);
                    return root.isNotNull();
                })), MENU),
                arguments(named("a fetch it filters on", fetchingNotes((root, notes) ->
                        notes.get(TastingNoteEntity_.flavour).in("Citrus", "Floral"))), List.of(BOURBON_POINTU, GEISHA, SIDAMO, YIRGACHEFFE)),
                arguments(named("a fetch it filters behind", fetchingNotes((root, notes) ->
                        notes.join(TastingNoteEntity_.coffee, LEFT).get(CoffeeEntity_.name).in(GEISHA, KONA))), List.of(GEISHA, KONA)),
                arguments(named("a fetch another join refers to", fetchingNotes((root, notes) -> {
                    root.join(CoffeeEntity_.roaster).on(notes.get(TastingNoteEntity_.flavour).in("Citrus", "Floral"));
                    return root.isNotNull();
                })), List.of(BOURBON_POINTU, GEISHA, SIDAMO, YIRGACHEFFE)));
    }

    @ParameterizedTest(name = "with {0}")
    @MethodSource("fetchingCriteria")
    @DisplayName("walks every entity once by cursor, both ways and whatever the size of the pages")
    void walksEveryEntityOnce(Criteria<CoffeeEntity> criteria) {
        runInTransaction(entityManager -> assertWalked(entityManager, CoffeeEntity.class, criteria, Sort.parse("name")));
    }

    @ParameterizedTest(name = "with {0}")
    @MethodSource("fetchingCriteria")
    @DisplayName("paginates and counts the entities rather than the elements of their collection")
    void paginatesTheEntities(Criteria<CoffeeEntity> criteria, List<String> names) {
        PaginationResult<CoffeeEntity> all = withQueries((queries, context) -> queries.search(context, null, criteria, Pageable.UNPAGED));
        PaginationResult<CoffeeEntity> page = withQueries((queries, context) -> queries.search(context, null, criteria, Pageable.of(0, 2)));
        long count = withQueries((queries, context) -> queries.count(context, null, criteria));

        assertThat(namesOf(all)).isEqualTo(names);
        assertThat(namesOf(page)).isEqualTo(names.subList(0, 2));
        assertThat(page.totalItems()).isEqualTo(names.size());
        assertThat(count).isEqualTo(names.size());
    }

    @Test
    @DisplayName("paginates and counts the entities when the collection is the one of a fetched association")
    void paginatesBehindAnAssociation() {
        Criteria<CoffeeEntity> fetching = (criteriaBuilder, query, root) -> {
            root.fetch(CoffeeEntity_.roaster).fetch(RoasterEntity_.coffees, LEFT);
            return criteriaBuilder.conjunction();
        };

        PaginationResult<CoffeeEntity> page = withQueries((queries, context) -> queries.search(context, null, fetching, Pageable.of(0, 2)));

        assertThat(namesOf(page)).containsExactly(BLUE_MOUNTAIN, BOURBON_POINTU);
        assertThat(page.totalItems()).isEqualTo(MENU.size());
    }

    @Test
    @DisplayName("counts what it returns when it filters through an association it fetches, which some entities lack")
    void countsThroughAnAssociation() {
        Criteria<CoffeeEntity> unnamedOrKaldi = fetchingRoaster((criteriaBuilder, roaster) -> criteriaBuilder.or(
                roaster.get(RoasterEntity_.name).isNull(),
                criteriaBuilder.equal(roaster.get(RoasterEntity_.name), "Kaldi Roasting")));

        PaginationResult<CoffeeEntity> all = withQueries((queries, context) -> queries.search(context, null, unnamedOrKaldi, Pageable.UNPAGED));
        PaginationResult<CoffeeEntity> page = withQueries((queries, context) -> queries.search(context, null, unnamedOrKaldi, Pageable.of(0, 1)));
        long count = withQueries((queries, context) -> queries.count(context, null, unnamedOrKaldi));

        assertThat(namesOf(all)).containsExactly(HARRAR, LIBERICA, SIDAMO, YIRGACHEFFE);
        assertThat(page.items()).singleElement().satisfies(coffee -> assertThat(Hibernate.isInitialized(coffee.getRoaster())).isTrue());
        assertThat(page.totalItems()).isEqualTo(4);
        assertThat(count).isEqualTo(4);
    }

    @Test
    @DisplayName("counts what it returns when an inner fetch behind an outer one leaves some entities out")
    void countsBehindAnOuterFetch() {
        runInTransaction(entityManager -> entityManager.persist(coffee("Excelsa").addNote("Woody")));
        Criteria<TastingNoteEntity> roasted = (criteriaBuilder, query, root) -> {
            root.fetch(TastingNoteEntity_.coffee, LEFT).fetch(CoffeeEntity_.roaster, INNER);
            return criteriaBuilder.conjunction();
        };

        runInTransaction(entityManager -> {
            EntityQueries<TastingNoteEntity> queries = EntityQueries.of(TastingNoteEntity.class);
            RepositoryContext<TastingNoteEntity> context = new TestContext<>(entityManager, (builder, root) -> List.of(), Map.of());

            assertThat(queries.search(context, null, roasted, Pageable.UNPAGED).items()).hasSize(9);
            assertThat(queries.search(context, null, roasted, Pageable.of(0, 1)).totalItems()).isEqualTo(9);
            assertThat(queries.count(context, null, roasted)).isEqualTo(9);
        });
    }

    @ParameterizedTest(name = "with {0}")
    @MethodSource("fetchingCriteria")
    @DisplayName("loads what it fetches for a page as well, and for a single entity")
    void loadsWhatItFetches(Criteria<CoffeeEntity> criteria) {
        List<CoffeeEntity> scrolled = withQueries((queries, context) -> queries.scroll(context, null, criteria, Cursor.first(2, Sort.NONE))).items();
        List<CoffeeEntity> searched = withQueries((queries, context) -> queries.search(context, null, criteria, Pageable.of(0, 2))).items();
        Optional<CoffeeEntity> first = withQueries((queries, context) -> queries.first(context, null, criteria, Sort.NONE));

        assertThat(scrolled).hasSize(2).allMatch(coffee -> Hibernate.isInitialized(coffee.getNotes()));
        assertThat(searched).hasSize(2).allMatch(coffee -> Hibernate.isInitialized(coffee.getNotes()));
        assertThat(first).hasValueSatisfying(coffee -> assertThat(Hibernate.isInitialized(coffee.getNotes())).isTrue());
    }

    @ParameterizedTest(name = "with {0}")
    @MethodSource("fetchingCriteria")
    @DisplayName("tells whether an entity exists, although nothing can be fetched then")
    void checksTheExistence(Criteria<CoffeeEntity> criteria) {
        Criteria<CoffeeEntity> unknown = Criteria.allOf(criteria, (criteriaBuilder, query, root) -> root.get(CoffeeEntity_.name).in("Water"));

        assertThat((boolean) withQueries((queries, context) -> queries.exists(context, null, criteria))).isTrue();
        assertThat((boolean) withQueries((queries, context) -> queries.exists(context, null, unknown))).isFalse();
    }

    @Test
    @DisplayName("tells whether an entity exists when it fetches a single entity as well")
    void checksTheExistenceWithASingleEntity() {
        assertThat((boolean) withQueries((queries, context) -> queries.exists(context, null, fetchingRoaster()))).isTrue();
    }

    @Test
    @DisplayName("is refused by a bulk deletion, which loads nothing")
    void refusesABulkDeletion() {
        recordStatements();

        assertThatIllegalArgumentException()
                .isThrownBy(() -> withQueries((queries, context) -> queries.delete(context, null, fetchingNotes(LEFT))))
                .withMessageContaining("Cannot delete with a criteria fetching property notes");
        assertThat(statements()).isEmpty();
    }

    @Test
    @DisplayName("loads the entities of the page only, and what is fetched with them")
    void loadsThePageOnly() {
        statistics().clear();

        CursorResult<CoffeeEntity> page = withQueries((queries, context) -> queries.scroll(context, null, fetchingNotes(LEFT), Cursor.first(2, Sort.NONE)));

        assertThat(page.items()).flatExtracting(CoffeeEntity::getNotes).extracting(TastingNoteEntity::getFlavour).containsExactly("Chocolate", "Floral");
        assertThat(statistics().getEntityLoadCount())
                .as("both coffees, the next one, which tells that there is another page, and the note of each of the two")
                .isEqualTo(5);
    }

    @Test
    @DisplayName("loads what it fetches for every entity of a large page")
    void loadsALargePage() {
        runInTransaction(entityManager -> IntStream.range(0, 250).forEach(number -> entityManager.persist(coffee(LIBERICA + number).addNote("Woody"))));

        List<CoffeeEntity> coffees = withQueries((queries, context) -> queries.scroll(context, null, fetchingNotes(LEFT), Cursor.first(250, Sort.NONE))).items();

        assertThat(coffees).hasSize(250).allMatch(coffee -> Hibernate.isInitialized(coffee.getNotes()));
    }

    @Test
    @DisplayName("counts without the collection, whatever else it joins, unless it takes part in the filter")
    void countsWithoutTheCollection() {
        Criteria<CoffeeEntity> joiningRoaster = (criteriaBuilder, query, root) -> root.join(CoffeeEntity_.roaster).get(RoasterEntity_.name).isNotNull();
        recordStatements();

        withQueries((queries, context) -> queries.count(context, null, fetchingNotes(LEFT)));
        withQueries((queries, context) -> queries.count(context, null, Criteria.allOf(fetchingNotes(LEFT), joiningRoaster)));
        withQueries((queries, context) -> queries.count(context, null, Criteria.allOf(fetchingNotes(LEFT), fetchingRoaster())));

        assertThat(statements()).hasSize(3).noneMatch(statement -> statement.contains("tasting_note"));
    }

    @Test
    @DisplayName("counts without an association to a single entity it only fetches")
    void countsWithoutTheAssociation() {
        Criteria<CoffeeEntity> fetching = (criteriaBuilder, query, root) -> {
            root.fetch(CoffeeEntity_.roaster, LEFT);
            return criteriaBuilder.conjunction();
        };
        recordStatements();

        withQueries((queries, context) -> queries.count(context, null, fetching));

        assertThat(statements()).singleElement(as(STRING)).doesNotContain("roaster");
    }

}
