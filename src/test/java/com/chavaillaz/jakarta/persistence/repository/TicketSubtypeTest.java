package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.example.TakeawayTicketEntity.takeaway;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hibernate.query.restriction.Restriction.equal;

import java.util.List;
import java.util.Map;

import org.hibernate.query.restriction.Restriction;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.chavaillaz.jakarta.persistence.repository.example.TakeawayTicketEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TicketEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TicketEntity_;

/**
 * A criteria reads an attribute of a subtype through a treat of the root, which Hibernate takes for the subtype alone
 * in a query that does not select it, such as the one counting the entities.
 */
@DisplayName("Filtering on a subtype")
class TicketSubtypeTest extends HibernateTest {

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(TicketEntity.class, TakeawayTicketEntity.class);
    }

    @BeforeEach
    void order() {
        persist(onSite("Espresso"), onSite("Latte"), takeaway("Latte", "Ada"), takeaway("Mocha", "Ada"));
    }

    private static TicketEntity onSite(String drink) {
        TicketEntity ticket = new TicketEntity();
        ticket.setDrink(drink);
        return ticket;
    }

    private void assertCounted(@Nullable Restriction<? super TicketEntity> restriction, Criteria<TicketEntity> criteria, String... drinks) {
        runInTransaction(entityManager -> {
            EntityQueries<TicketEntity> queries = EntityQueries.of(TicketEntity.class);
            RepositoryContext<TicketEntity> context = new TestContext<>(entityManager, (builder, root) -> List.of(builder.asc(root.get("drink"))), Map.of());

            assertThat(queries.exists(context, restriction, criteria)).isTrue();
            assertThat(statistics().getEntityLoadCount()).as("no entity is loaded to answer the question").isZero();
            assertThat(queries.count(context, restriction, criteria)).isEqualTo(drinks.length);
            assertThat(queries.search(context, restriction, criteria, Pageable.of(0, 1)).totalItems()).isEqualTo(drinks.length);
            assertThat(queries.search(context, restriction, criteria, Pageable.UNPAGED).items()).extracting(TicketEntity::getDrink).containsExactly(drinks);
        });
    }

    @Test
    @DisplayName("counts every entity when it is given nothing to look for")
    void looksForNothing() {
        assertCounted(null, (criteriaBuilder, query, root) -> {
            criteriaBuilder.treat(root, TakeawayTicketEntity.class);
            return criteriaBuilder.conjunction();
        }, "Espresso", "Latte", "Latte", "Mocha");
    }

    @Test
    @DisplayName("counts and finds the entities of other types when it looks for a missing value")
    void looksForAMissingValue() {
        assertCounted(null, (criteriaBuilder, query, root) -> criteriaBuilder.isNull(
                criteriaBuilder.treat(root, TakeawayTicketEntity.class).get("customer")), "Espresso", "Latte");
    }

    @Test
    @DisplayName("counts the same entities next to a restriction")
    void looksNextToARestriction() {
        assertCounted(equal(TicketEntity_.drink, "Latte"), (criteriaBuilder, query, root) -> criteriaBuilder.isNull(
                criteriaBuilder.treat(root, TakeawayTicketEntity.class).get("delivery")), "Latte", "Latte");
    }

}
