package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.BLUE_MOUNTAIN;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.BOURBON_POINTU;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.ETHIOPIA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.GEISHA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.HARRAR;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.KONA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.SIDAMO;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.YIRGACHEFFE;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.coffee;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.namesOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.hibernate.Session;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.chavaillaz.jakarta.persistence.repository.example.CoffeeEntity;
import com.chavaillaz.jakarta.persistence.repository.example.CoffeeRepositoryJpa;
import com.chavaillaz.jakarta.persistence.repository.example.Coffees;
import com.chavaillaz.jakarta.persistence.repository.example.Roast;
import com.chavaillaz.jakarta.persistence.repository.example.RoasterEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TastingNoteEntity;

@DisplayName("Checking the existence and deleting or saving in bulk")
class CoffeeBulkTest extends HibernateTest {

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

    private List<String> remainingNames() {
        return withRepository(repository -> namesOf(repository.findAll()));
    }

    private long remainingCount() {
        return withRepository(repository -> repository.count());
    }

    private int remainingNotes() {
        return withRepository(repository -> repository.search(TastingNoteEntity.class, null).size());
    }

    @Nested
    @DisplayName("checking the existence")
    class Exists {

        @Test
        @DisplayName("reports whether an entity matches the restriction")
        void reportsAMatchingRestriction() {
            boolean fromEthiopia = withRepository(repository -> repository.existsFromOrigin(ETHIOPIA));
            boolean fromYemen = withRepository(repository -> repository.existsFromOrigin("Yemen"));

            assertThat(fromEthiopia).isTrue();
            assertThat(fromYemen).isFalse();
        }

        @Test
        @DisplayName("reports whether an entity matches the criteria")
        void reportsAMatchingCriteria() {
            boolean citrus = withRepository(repository -> repository.existsTasting("citrus"));
            boolean burnt = withRepository(repository -> repository.existsTasting("burnt"));

            assertThat(citrus).isTrue();
            assertThat(burnt).isFalse();
        }

        @Test
        @DisplayName("stops at the first row and hydrates nothing")
        void hydratesNothing() {
            runInTransaction(entityManager -> {
                statistics().clear();

                new CoffeeRepositoryJpa(entityManager).existsFromOrigin(ETHIOPIA);

                long rows = Stream.of(statistics().getQueries())
                        .mapToLong(query -> statistics().getQueryStatistics(query).getExecutionRowCount())
                        .sum();
                assertThat(rows).as("the database stops at the first of the three coffees from Ethiopia").isEqualTo(1);
                assertThat(statistics().getEntityLoadCount()).as("no entity is loaded to answer the question").isZero();
            });
        }

    }

    @Nested
    @DisplayName("deleting in bulk")
    class BulkDelete {

        @Test
        @DisplayName("deletes every entity matching the restriction in a single statement")
        void deletesMatchingARestriction() {
            persist(coffee("Mocha", "Yemen", Roast.DARK, "30.00", 7), coffee("Haraz", "Yemen", Roast.MEDIUM, "32.00", 6));

            int deleted = withRepository(repository -> repository.deleteFromOrigin("Yemen"));

            assertThat(deleted).isEqualTo(2);
            assertThat(remainingNames()).containsExactlyElementsOf(Coffees.MENU);
        }

        @Test
        @DisplayName("deletes through a criteria expressed as a subquery, which a bulk deletion can carry")
        void deletesMatchingACriteria() {
            // A join has no place in a bulk deletion, but a subquery on the collection does
            persist(coffee("Mocha", "Yemen", Roast.DARK, "30.00", 7));

            int deleted = withRepository(repository -> repository.deleteWithoutNotes());

            assertThat(deleted).as("every coffee of the menu has at least one note").isEqualTo(1);
            assertThat(remainingNames()).containsExactlyElementsOf(Coffees.MENU);
        }

        @Test
        @DisplayName("does not cascade, the referencing rows being left behind")
        void doesNotCascade() {
            // Documented on purpose: a bulk deletion is performed by the database, which knows nothing of the
            // cascading rules of the mapping, so the tasting notes still reference the deleted coffees
            assertThatExceptionOfType(ConstraintViolationException.class)
                    .as("a foreign key violation, which only a statement the database accepted can raise")
                    .isThrownBy(() -> withRepository(repository -> repository.deleteTasting("nutty")));

            assertThat(remainingNames()).containsExactlyElementsOf(Coffees.MENU);
        }

        @Test
        @DisplayName("deletes the entities of the given identifiers, cascading as a plain deletion does")
        void deletesByIdentifiers() {
            List<Long> ids = withRepository(repository -> repository.findAll().stream()
                    .filter(coffee -> List.of(KONA, SIDAMO).contains(coffee.getName()))
                    .map(CoffeeEntity::getId)
                    .toList());

            withRepository(repository -> {
                repository.deleteAllById(ids);
                return null;
            });

            assertThat(remainingNames()).containsExactly(BLUE_MOUNTAIN, BOURBON_POINTU, GEISHA, HARRAR, YIRGACHEFFE);
            assertThat(remainingNotes()).as("the notes of the deleted coffees are cascaded away").isEqualTo(7);
        }

        @Test
        @DisplayName("silently skips an unknown identifier")
        void skipsAnUnknownIdentifier() {
            withRepository(repository -> {
                repository.deleteAllById(List.of(-1L));
                return null;
            });

            assertThat(remainingCount()).isEqualTo(7);
        }

    }

    @Nested
    @DisplayName("saving in batches")
    class BatchedSave {

        @Test
        @DisplayName("saves every entity, flushing and clearing along the way")
        void savesEveryEntity() {
            List<CoffeeEntity> batch = IntStream.range(0, 25)
                    .mapToObj(index -> coffee("Batch " + index))
                    .toList();

            runInTransaction(entityManager -> {
                statistics().clear();

                int saved = new SmallBatchRepository(entityManager).saveAllInBatches(batch, 10);

                assertThat(saved).isEqualTo(25);
                assertThat(statistics().getFlushCount()).as("one flush per batch of ten, the last one partial").isEqualTo(3);
                assertThat(entityManager.unwrap(Session.class).getStatistics().getEntityCount())
                        .as("every saved entity is cleared from the persistence context")
                        .isZero();
            });

            assertThat(remainingCount()).isEqualTo(32);
            assertThat(batch).as("the generated identifiers are populated on the given entities")
                    .allSatisfy(coffee -> assertThat(coffee.getId()).isNotNull());
        }

        @Test
        @DisplayName("flushes the last, partial batch as well")
        void flushesThePartialBatch() {
            List<CoffeeEntity> batch = IntStream.range(0, 7)
                    .mapToObj(index -> coffee("Partial " + index))
                    .toList();

            runInTransaction(entityManager -> {
                statistics().clear();

                int saved = new SmallBatchRepository(entityManager).saveAllInBatches(batch, 10);

                assertThat(saved).isEqualTo(7);
                assertThat(statistics().getFlushCount()).as("the partial batch is flushed before the transaction ends").isEqualTo(1);
            });

            assertThat(remainingCount()).isEqualTo(14);
        }

        @Test
        @DisplayName("saves nothing and flushes nothing for an empty collection")
        void savesNothingForAnEmptyCollection() {
            runInTransaction(entityManager -> {
                SmallBatchRepository repository = new SmallBatchRepository(entityManager);
                // Loaded first, so that a flush would have entities to check, and would therefore be counted
                repository.findAll();
                statistics().clear();

                int saved = repository.saveAllInBatches(List.of(), 10);

                assertThat(saved).isZero();
                assertThat(statistics().getFlushCount()).isZero();
            });

            assertThat(remainingCount()).isEqualTo(7);
        }

        @Test
        @DisplayName("detaches only the saved entities, leaving the ones the caller holds managed")
        void detachesOnlyTheSavedEntities() {
            List<CoffeeEntity> menu = withRepository(repository -> repository.findAll());
            CoffeeEntity stale = menu.getLast();
            stale.setStrength(1);
            List<CoffeeEntity> batch = Stream.concat(IntStream.range(0, 7).mapToObj(index -> coffee("Held " + index)), Stream.of(stale))
                    .toList();

            runInTransaction(entityManager -> {
                CoffeeRepositoryJpa repository = new CoffeeRepositoryJpa(entityManager);
                CoffeeEntity held = repository.getById(menu.getFirst().getId());

                repository.saveAllInBatches(batch, 3);

                assertThat(entityManager.contains(held)).as("the entity loaded beforehand stays managed").isTrue();
                assertThat(entityManager.unwrap(Session.class).getStatistics().getEntityCount())
                        .as("the saved entities and the copy a merge made are all detached")
                        .isEqualTo(1);
                held.setStrength(9);
            });

            int strength = withRepository(repository -> repository.getById(menu.getFirst().getId()).getStrength());
            assertThat(strength).as("a change made after the batches to the entity still managed is written").isEqualTo(9);
            int merged = withRepository(repository -> repository.getById(stale.getId()).getStrength());
            assertThat(merged).as("the copy a merge made is flushed before being detached, so its change is written").isEqualTo(1);
        }

        @Test
        @DisplayName("saves the entities of a stream, only reading the next batch once the previous one is flushed")
        void savesAStream() {
            List<Long> flushes = new ArrayList<>();
            Stream<CoffeeEntity> stream = Stream.of("Streamed", "Parsed")
                    .parallel()
                    .flatMap(file -> IntStream.range(0, 5).mapToObj(index -> coffee(file + " " + index)))
                    .peek(coffee -> flushes.add(statistics().getFlushCount()));

            runInTransaction(entityManager -> {
                statistics().clear();

                int saved = new CoffeeRepositoryJpa(entityManager).saveStreamInBatches(stream, 3);

                assertThat(saved).isEqualTo(10);
                assertThat(flushes).as("the flushes already made when each entity is read")
                        .containsExactly(0L, 0L, 0L, 1L, 1L, 1L, 2L, 2L, 2L, 3L);
                assertThat(entityManager.unwrap(Session.class).getStatistics().getEntityCount()).isZero();
            });

            assertThat(remainingCount()).isEqualTo(17);
        }

        @Test
        @DisplayName("saves nothing for an empty stream")
        void savesNothingForAnEmptyStream() {
            int saved = withRepository(repository -> repository.saveStreamInBatches(Stream.empty(), 2));

            assertThat(saved).isZero();
        }

        @Test
        @DisplayName("rejects a non-positive batch size, instead of throwing further away")
        void rejectsANonPositiveBatchSize() {
            List<CoffeeEntity> batch = List.of(coffee("Unbatchable"));

            assertThatExceptionOfType(IllegalArgumentException.class)
                    .isThrownBy(() -> inTransaction(entityManager -> new CoffeeRepositoryJpa(entityManager).saveAllInBatches(batch, 0)))
                    .withMessageContaining("strictly positive");
            assertThatExceptionOfType(IllegalArgumentException.class)
                    .isThrownBy(() -> inTransaction(entityManager -> new CoffeeRepositoryJpa(entityManager).saveStreamInBatches(Stream.empty(), 0)))
                    .withMessageContaining("strictly positive");
        }

    }

    @Nested
    @DisplayName("looking up by identifiers")
    class ByIdentifiers {

        @Test
        @DisplayName("looks the identifiers up by chunks, returning each entity exactly once")
        void looksUpByChunks() {
            List<Long> ids = withRepository(repository -> repository.findAll().stream().map(CoffeeEntity::getId).toList());
            List<Long> duplicated = Stream.concat(ids.stream(), ids.stream()).toList();

            List<CoffeeEntity> found = inTransaction(entityManager -> new SmallBatchRepository(entityManager).findAllById(duplicated));

            assertThat(found).as("the duplicated identifiers are looked up once").hasSize(7);
            assertThat(namesOf(found)).containsExactlyInAnyOrderElementsOf(Coffees.MENU);
        }

        @Test
        @DisplayName("rejects a chunk size an override left non positive, which would never advance the lookup")
        void rejectsANonPositiveChunkSize() {
            assertThatExceptionOfType(IllegalArgumentException.class)
                    .isThrownBy(() -> inTransaction(entityManager -> new BrokenBatchRepository(entityManager).findAllById(List.of(1L))))
                    .withMessageContaining("strictly positive");
        }

    }

    /**
     * A repository looking the identifiers up three at a time, so that chunking is exercised without needing the
     * thousand identifiers of the default.
     */
    static class SmallBatchRepository extends CoffeeRepositoryJpa {

        SmallBatchRepository(EntityManager entityManager) {
            super(entityManager);
        }

        @Override
        protected int idBatchSize() {
            return 3;
        }

    }

    /**
     * A repository whose identifier chunk size hook is broken, which used to hang the identifier lookup rather
     * than to fail on the actual mistake.
     */
    static class BrokenBatchRepository extends CoffeeRepositoryJpa {

        BrokenBatchRepository(EntityManager entityManager) {
            super(entityManager);
        }

        @Override
        protected int idBatchSize() {
            return 0;
        }

    }

}
