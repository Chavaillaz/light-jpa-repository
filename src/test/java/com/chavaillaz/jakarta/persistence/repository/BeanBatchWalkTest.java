package com.chavaillaz.jakarta.persistence.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.hibernate.query.restriction.Restriction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.chavaillaz.jakarta.persistence.repository.example.BeanBatchEntity;
import com.chavaillaz.jakarta.persistence.repository.example.BeanBatchEntity.BatchId;
import com.chavaillaz.jakarta.persistence.repository.example.BeanBatchRepositoryJpa;

@DisplayName("Walking a long table")
class BeanBatchWalkTest extends HibernateTest {

    /**
     * More batches than a walk holds before its pages grow.
     */
    private static final int BATCHES = 5 * Cursor.MAX_SIZE + 200;

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(BeanBatchEntity.class);
    }

    private static BeanBatchEntity batch(int batchNumber) {
        BeanBatchEntity batch = new BeanBatchEntity();
        batch.setId(new BatchId("KLD", batchNumber));
        batch.setRoastedOn(LocalDate.of(2024, 1, 1));
        batch.setLabel("KLD " + batchNumber);
        return batch;
    }

    @BeforeEach
    void roastTheBatches() {
        sessionFactory.inStatelessTransaction(stateless -> {
            stateless.setJdbcBatchSize(100);
            stateless.insertMultiple(IntStream.rangeClosed(1, BATCHES).mapToObj(BeanBatchWalkTest::batch).toList());
        });
        recordStatements();
        statistics().clear();
    }

    /**
     * Counts the pages fetched since the batches were roasted, each one being the only statement with an ordering.
     */
    private static long pagesFetched() {
        return statements().stream().filter(statement -> statement.contains("order by")).count();
    }

    static Stream<Named<Function<BeanBatchRepositoryJpa, Stream<BeanBatchEntity>>>> walksWithoutPageSize() {
        return Stream.of(
                named("every entity", Repository::streamAll),
                named("every entity in an order", repository -> repository.streamAll(Sort.parse("-id.batchNumber"))),
                named("the entities matching a restriction", repository -> repository.stream(Restriction.unrestricted(), Sort.NONE)));
    }

    @ParameterizedTest
    @MethodSource("walksWithoutPageSize")
    @DisplayName("fetches larger pages once many entities are held, when given no page size")
    void fetchesLargerPages(Function<BeanBatchRepositoryJpa, Stream<BeanBatchEntity>> walk) {
        long walked = withRepository(BeanBatchRepositoryJpa.class, repository -> walk.apply(repository).distinct().count());

        assertThat(walked).isEqualTo(BATCHES);
        assertThat(pagesFetched()).as("100 pages of 50 batches, then the 200 others at once").isEqualTo(101);
    }

    @Test
    @DisplayName("keeps to the page size it is given")
    void keepsToThePageSize() {
        long walked = withRepository(BeanBatchRepositoryJpa.class, repository -> repository.streamAll(Sort.NONE, 50).distinct().count());

        assertThat(walked).isEqualTo(BATCHES);
        assertThat(pagesFetched()).isEqualTo(104);
    }

    @Test
    @DisplayName("loads a single small page for its first entity")
    void loadsASmallPageFirst() {
        withRepository(BeanBatchRepositoryJpa.class, repository -> repository.streamAll().findFirst());

        assertThat(statistics().getEntityLoadCount()).as("one more than the page tells that another one follows").isEqualTo(51);
    }

    @Test
    @DisplayName("hands over no detached entity to a consumer clearing the persistence context at the end of a page")
    void handsOverManagedEntities() {
        AtomicInteger walked = new AtomicInteger();

        runInTransaction(entityManager -> new BeanBatchRepositoryJpa(entityManager).streamAll().forEach(batch -> {
            assertThat(entityManager.contains(batch)).as("the changes made to %s are saved", batch.getLabel()).isTrue();
            if (walked.incrementAndGet() % 1_700 == 0) {
                entityManager.clear();
            }
        }));

        assertThat(walked).hasValue(BATCHES);
    }

}
