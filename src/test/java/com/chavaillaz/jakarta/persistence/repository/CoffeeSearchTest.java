package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.BLUE_MOUNTAIN;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.BOURBON_POINTU;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.ETHIOPIA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.GEISHA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.HARRAR;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.KONA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.MENU;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.SIDAMO;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.YIRGACHEFFE;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.coffee;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.namesOf;
import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.chavaillaz.jakarta.persistence.repository.example.CoffeeEntity;
import com.chavaillaz.jakarta.persistence.repository.example.CoffeeEntity_;
import com.chavaillaz.jakarta.persistence.repository.example.CoffeeRepositoryJpa;
import com.chavaillaz.jakarta.persistence.repository.example.Coffees;
import com.chavaillaz.jakarta.persistence.repository.example.Roast;
import com.chavaillaz.jakarta.persistence.repository.example.RoasterEntity;
import com.chavaillaz.jakarta.persistence.repository.example.RoasterEntity_;
import com.chavaillaz.jakarta.persistence.repository.example.TastingNoteEntity;

@DisplayName("Searching the coffee menu")
class CoffeeSearchTest extends HibernateTest {

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(CoffeeEntity.class, RoasterEntity.class, TastingNoteEntity.class);
    }

    @BeforeEach
    void brewTheMenu() {
        runInTransaction(Coffees::persistMenu);
    }

    private <T> T withRepository(Function<CoffeeRepositoryJpa, T> action) {
        return inTransaction(entityManager -> action.apply(new CoffeeRepositoryJpa(entityManager)));
    }

    @Nested
    @DisplayName("with an offset pagination")
    class Pagination {

        @Test
        @DisplayName("returns the requested page, ordered by the default ordering of the repository")
        void findsFirstPage() {
            PaginationResult<CoffeeEntity> result = withRepository(repository -> repository.findAll(0, 3));

            assertThat(namesOf(result)).containsExactly(BLUE_MOUNTAIN, BOURBON_POINTU, GEISHA);
            assertThat(result.currentPage()).isZero();
            assertThat(result.pageSize()).isEqualTo(3);
            assertThat(result.totalItems()).isEqualTo(7);
            assertThat(result.totalPages()).isEqualTo(3);
            assertThat(result.hasNext()).isTrue();
            assertThat(result.hasPrevious()).isFalse();
        }

        @Test
        @DisplayName("returns the last, partial page")
        void findsLastPage() {
            PaginationResult<CoffeeEntity> result = withRepository(repository -> repository.findAll(2, 3));

            assertThat(namesOf(result)).containsExactly(YIRGACHEFFE);
            assertThat(result.totalItems()).isEqualTo(7);
            assertThat(result.totalPages()).isEqualTo(3);
            assertThat(result.hasNext()).isFalse();
            assertThat(result.hasPrevious()).isTrue();
        }

        @Test
        @DisplayName("returns an empty page beyond the last one, keeping the total")
        void findsPageBeyondTheEnd() {
            PaginationResult<CoffeeEntity> result = withRepository(repository -> repository.findAll(9, 3));

            assertThat(result.items()).isEmpty();
            assertThat(result.totalItems()).isEqualTo(7);
            assertThat(result.hasNext()).isFalse();
            assertThat(result.hasPrevious()).isTrue();
        }

        @Test
        @DisplayName("returns an empty page, and not an error, when the requested offset overflows")
        void returnsAnEmptyPageBeyondTheLargestOffset() {
            // page * size does not fit in the int offset a query takes, which the provider rejects as a negative
            // first result; the page number is a plain query parameter, so it cannot surface as a server error
            PaginationResult<CoffeeEntity> result =
                    withRepository(repository -> repository.findAll(Integer.MAX_VALUE, 1000));

            assertThat(result.items()).isEmpty();
            assertThat(result.totalItems()).isEqualTo(7);
            assertThat(result.hasNext()).isFalse();
            assertThat(result.hasPrevious()).isTrue();
        }

        @Test
        @DisplayName("returns everything as a single page when unpaged")
        void findsEverythingWhenUnpaged() {
            PaginationResult<CoffeeEntity> result = withRepository(repository -> repository.findAll(Pageable.UNPAGED));

            assertThat(namesOf(result)).containsExactlyElementsOf(MENU);
            assertThat(result.currentPage()).isZero();
            assertThat(result.pageSize()).as("the single page is as large as the result set").isEqualTo(7);
            assertThat(result.totalPages()).isEqualTo(1);
            assertThat(result.totalItems()).isEqualTo(7);
            assertThat(result.hasNext()).isFalse();
        }

        @ParameterizedTest(name = "page {0} of size {1} is not paginated")
        @CsvSource(nullValues = "null", value = {"null,3", "0,null", "-1,3", "0,0", "1,-5"})
        @DisplayName("returns everything when the page coordinates are incomplete or invalid")
        void ignoresInvalidCoordinates(Integer page, Integer size) {
            PaginationResult<CoffeeEntity> result =
                    withRepository(repository -> repository.findAll(Pageable.of(page, size)));

            assertThat(namesOf(result)).containsExactlyElementsOf(MENU);
        }

        @Test
        @DisplayName("derives the total from the restriction of the results")
        void countsTheRestrictedResults() {
            PaginationResult<CoffeeEntity> result =
                    withRepository(repository -> repository.findStrongerThan(4, Pageable.of(0, 2)));

            assertThat(namesOf(result)).containsExactly(BLUE_MOUNTAIN, HARRAR);
            assertThat(result.totalItems()).as("the count follows the very same restriction").isEqualTo(4);
            assertThat(result.totalPages()).isEqualTo(2);
        }

        @ParameterizedTest(name = "page {1} of size {2}, over the coffees stronger than {0}")
        @CsvSource({"0,0,10,7,1", "0,2,3,7,1", "99,0,3,0,1", "0,0,3,7,2", "0,0,7,7,2", "0,1,7,7,2"})
        @DisplayName("only counts when the page does not tell the total, being full, or empty past the first one")
        void countsWhenNeeded(int strength, int page, int size, long totalItems, int statements) {
            recordStatements();

            PaginationResult<CoffeeEntity> result =
                    withRepository(repository -> repository.findStrongerThan(strength, Pageable.of(page, size)));

            assertThat(result.totalItems()).isEqualTo(totalItems);
            assertThat(statements()).hasSize(statements);
        }

    }

    @Nested
    @DisplayName("with an ordering")
    class Ordering {

        @Test
        @DisplayName("sorts on a single descending property")
        void sortsDescending() {
            PaginationResult<CoffeeEntity> result =
                    withRepository(repository -> repository.findAll(0, 3, Sort.parse("-price")));

            assertThat(namesOf(result)).containsExactly(GEISHA, BOURBON_POINTU, BLUE_MOUNTAIN);
        }

        @Test
        @DisplayName("sorts on several properties, in order of precedence")
        void sortsOnSeveralProperties() {
            List<CoffeeEntity> coffees = withRepository(repository ->
                    repository.findByOrigin(ETHIOPIA, Sort.parse("-strength,name")));

            assertThat(namesOf(coffees)).containsExactly(HARRAR, SIDAMO, YIRGACHEFFE);
        }

        @Test
        @DisplayName("sorts on the nested path a public property is mapped to")
        void sortsOnAnAliasedNestedProperty() {
            List<CoffeeEntity> coffees = withRepository(repository -> repository.findAll(Sort.parse("roaster,-name")));

            assertThat(namesOf(coffees))
                    .as("Kaldi Roasting first, then Moka Brothers, each by descending name")
                    .containsExactly(YIRGACHEFFE, SIDAMO, HARRAR, KONA, GEISHA, BOURBON_POINTU, BLUE_MOUNTAIN);
        }

        @Test
        @DisplayName("sorts on a metamodel built criterion, even when searchable properties restrict the entity")
        void sortsOnAMetamodelCriterionWithRestrictedProperties() {
            List<CoffeeEntity> flat = withRepository(repository ->
                    repository.findAll(Sort.of(SortCriterion.desc(CoffeeEntity_.strength))));
            assertThat(namesOf(flat)).first().isEqualTo(HARRAR);

            List<CoffeeEntity> nested = withRepository(repository ->
                    repository.findAll(Sort.of(SortCriterion.asc(CoffeeEntity_.roaster, RoasterEntity_.name), SortCriterion.desc(CoffeeEntity_.name))));
            assertThat(namesOf(nested))
                    .as("Kaldi Roasting first, then Moka Brothers, each by descending name")
                    .containsExactly(YIRGACHEFFE, SIDAMO, HARRAR, KONA, GEISHA, BOURBON_POINTU, BLUE_MOUNTAIN);
        }

        @Test
        @DisplayName("keeps an entity whose nullable association is not set when sorting on a nested property")
        void keepsANullAssociationWhenSortingNested() {
            // A ManyToOne is navigated with a left join rather than with the implicit inner join Path#get()
            // produces, so that a coffee without a roaster is still returned, and still counted
            persist(coffee("Antigua", "Guatemala", Roast.MEDIUM, "20.00", 5));

            List<CoffeeEntity> coffees = withRepository(repository -> repository.findAll(Sort.parse("roaster,-name")));

            assertThat(namesOf(coffees)).as("Antigua has no roaster but is still returned").contains("Antigua");
            assertThat(coffees).hasSize(8);
        }

        @Test
        @DisplayName("counts exactly what a nested ordering returns")
        void countsWhatANestedOrderingReturns() {
            // The count is derived from the same query, without its ordering: an inner join in the ORDER BY
            // would drop the roaster-less coffee from the page while still counting it
            persist(coffee("Antigua", "Guatemala", Roast.MEDIUM, "20.00", 5));

            PaginationResult<CoffeeEntity> page =
                    withRepository(repository -> repository.findAll(0, 8, Sort.parse("roaster")));

            assertThat(page.totalItems()).isEqualTo(page.items().size());
            assertThat(page.totalItems()).isEqualTo(8);
        }

        @Test
        @DisplayName("keeps the pagination stable by appending the identifier")
        void appendsTheIdentifier() {
            // Several coffees share the same roast, so the ordering is only total because the identifier is appended
            recordStatements();

            List<String> paged = withRepository(repository -> namesOf(repository.findAll(0, 4, Sort.parse("roast"))));

            assertThat(paged)
                    .as("the dark roast, then the light ones in the order they were persisted")
                    .containsExactly(HARRAR, BOURBON_POINTU, GEISHA, YIRGACHEFFE);
            assertThat(statements())
                    .filteredOn(sql -> sql.startsWith("select ce1_0"))
                    .singleElement(as(STRING))
                    .as("the database breaks the ties on the identifier, rather than in whatever order it reads the rows")
                    .contains("order by ce1_0.roast,ce1_0.id");
        }

        @ParameterizedTest(name = "sorting on \"{0}\" is rejected")
        @ValueSource(strings = {"unknown", "roastedAt"})
        @DisplayName("rejects a property that is not searchable")
        void rejectsUnknownProperty(String property) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> withRepository(repository -> repository.findAll(0, 3, Sort.parse(property))))
                    .withMessageContaining("unknown property " + property);
        }

        @Test
        @DisplayName("rejects sorting on a collection property, searchable for RSQL filtering but not sortable")
        void rejectsSortingOnACollectionProperty() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> withRepository(repository -> repository.findAll(0, 3, Sort.parse("notes"))))
                    .withMessageContaining("collection property notes");
        }

    }

    @Nested
    @DisplayName("with a batch of identifiers")
    class Identifiers {

        @Test
        @DisplayName("looks the identifiers up by chunks, so that a long list cannot break the query")
        void looksUpByChunks() {
            List<Long> ids = inTransaction(entityManager -> new CoffeeRepositoryJpa(entityManager).findAll().stream()
                    .map(CoffeeEntity::getId)
                    .toList());

            List<CoffeeEntity> found = inTransaction(entityManager -> {
                statistics().clear();
                return new SmallBatchCoffeeRepository(entityManager).findAllById(ids);
            });

            assertThat(namesOf(found)).containsExactlyInAnyOrderElementsOf(MENU);
            assertThat(statistics().getPrepareStatementCount())
                    .as("seven identifiers looked up two by two")
                    .isEqualTo(4);
        }

    }

    /**
     * A repository looking the identifiers up two by two, so that the chunking of the {@code IN} predicate is
     * exercised without persisting the thousand rows the default batch size would need.
     */
    static class SmallBatchCoffeeRepository extends CoffeeRepositoryJpa {

        SmallBatchCoffeeRepository(EntityManager entityManager) {
            super(entityManager);
        }

        @Override
        protected int idBatchSize() {
            return 2;
        }

    }

}