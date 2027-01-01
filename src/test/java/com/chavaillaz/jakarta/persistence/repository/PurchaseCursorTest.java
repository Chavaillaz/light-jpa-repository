package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.LotCursorTest.assertWalked;
import static com.chavaillaz.jakarta.persistence.repository.example.PurchaseEntity.purchase;
import static com.chavaillaz.jakarta.persistence.repository.example.SubscriptionEntity.subscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.chavaillaz.jakarta.persistence.repository.example.PurchaseEntity;
import com.chavaillaz.jakarta.persistence.repository.example.SubscriptionEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TakeawayTicketEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TicketEntity;

/**
 * The metamodel shares the attributes of an embeddable between everything embedding it, so that it does not tell which
 * of their columns an override made nullable.
 */
@DisplayName("Scrolling on an attribute of an embeddable")
class PurchaseCursorTest extends HibernateTest {

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(PurchaseEntity.class, SubscriptionEntity.class, TicketEntity.class, TakeawayTicketEntity.class);
    }

    @BeforeEach
    void sell() {
        persist(purchase("Bern", "Lausanne"), purchase("Geneva", null), purchase("Basel", "Zurich"),
                subscription("Sion", "weekly"), subscription("Chur", "monthly"));
    }

    private static <E> CursorResult<E> firstPage(EntityManager entityManager, Class<E> type, String sort) {
        return EntityQueries.of(type)
                .scroll(new TestContext<>(entityManager, (builder, root) -> List.of(), Map.of()), null, null, Cursor.first(2, Sort.parse(sort)));
    }

    @Test
    @DisplayName("walks on the mandatory column of the embeddable")
    void walksOnTheMandatoryColumn() {
        runInTransaction(entityManager -> assertWalked(entityManager, PurchaseEntity.class, Sort.parse("billing.city")));
    }

    @ParameterizedTest(name = "ordered by {0}")
    @ValueSource(strings = {"shipping.city", "-shipping.city"})
    @DisplayName("refuses a column overridden as a nullable one, rather than dropping the rows having no value")
    void refusesAColumnOverriddenAsNullable(String sort) {
        recordStatements();

        assertThatIllegalArgumentException()
                .isThrownBy(() -> inTransaction(entityManager -> firstPage(entityManager, PurchaseEntity.class, sort)))
                .withMessage("Cannot build a cursor on nullable property shipping.city: a cursor key must be non nullable");
        assertThat(statements()).isEmpty();
    }

    @Test
    @DisplayName("refuses such a column of a subclass having a table of its own")
    void refusesAColumnOfAJoinedSubclass() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> inTransaction(entityManager -> firstPage(entityManager, TakeawayTicketEntity.class, "-delivery.city")))
                .withMessage("Cannot build a cursor on nullable property delivery.city: a cursor key must be non nullable");
    }

    @Test
    @DisplayName("walks on a mandatory attribute of a subclass, whose column is nullable in the table it shares")
    void walksOnAnAttributeOfASubclass() {
        runInTransaction(entityManager -> assertWalked(entityManager, SubscriptionEntity.class, Sort.parse("plan.period")));
    }

}
