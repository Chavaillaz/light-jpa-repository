package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.example.TakeawayTicketEntity.takeaway;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hibernate.query.restriction.Restriction.any;
import static org.hibernate.query.restriction.Restriction.equal;
import static org.hibernate.query.restriction.Restriction.unequal;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;

import org.hibernate.query.restriction.Restriction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.chavaillaz.jakarta.persistence.repository.example.TakeawayTicketEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TakeawayTicketEntity_;
import com.chavaillaz.jakarta.persistence.repository.example.TicketEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TicketEntity_;

/**
 * The attributes a takeaway ticket inherits are held in another table than its own, which every query restricting on
 * both has to join, the count behind a page included.
 */
@DisplayName("Searching the leaf of a joined hierarchy")
class TicketSearchTest extends HibernateTest {

    private static final EntityQueries<TakeawayTicketEntity> QUERIES = EntityQueries.of(TakeawayTicketEntity.class);

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(TicketEntity.class, TakeawayTicketEntity.class);
    }

    @BeforeEach
    void order() {
        persist(takeaway("Latte", "Grace"), takeaway("Mocha", "Ada"), takeaway("Latte", "Alan"), takeaway("Mocha", "Linus"));
    }

    private static RepositoryContext<TakeawayTicketEntity> context(EntityManager entityManager) {
        return new TestContext<>(entityManager, (builder, root) -> List.of(), Map.of());
    }

    /**
     * Restricts an attribute of either table, and another one of the leaf.
     */
    private static Restriction<TakeawayTicketEntity> latteOrAda() {
        return Restriction.all(
                any(equal(TicketEntity_.drink, "Latte"), equal(TakeawayTicketEntity_.customer, "Ada")),
                unequal(TakeawayTicketEntity_.customer, "Alan"));
    }

    @Test
    @DisplayName("counts the entities a page leaves out")
    void countsBeyondThePage() {
        PaginationResult<TakeawayTicketEntity> page = inTransaction(entityManager ->
                QUERIES.search(context(entityManager), latteOrAda(), null, Pageable.of(0, 1)));

        assertThat(page.items()).extracting(TakeawayTicketEntity::getCustomer).containsExactly("Grace");
        assertThat(page.totalItems()).isEqualTo(2);
    }

    @Test
    @DisplayName("finds whether an entity matches, and deletes those that do")
    void checksAndDeletes() {
        runInTransaction(entityManager -> {
            assertThat(QUERIES.exists(context(entityManager), latteOrAda(), null)).isTrue();
            assertThat(QUERIES.delete(context(entityManager), latteOrAda(), null)).isEqualTo(2);
            assertThat(QUERIES.exists(context(entityManager), latteOrAda(), null)).isFalse();
        });
    }

}
