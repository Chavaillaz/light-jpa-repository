package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.LotCursorTest.assertWalked;
import static com.chavaillaz.jakarta.persistence.repository.example.InventoryEntity.inventory;
import static com.chavaillaz.jakarta.persistence.repository.example.LoanEntity.loan;
import static com.chavaillaz.jakarta.persistence.repository.example.StockEntity.stock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.chavaillaz.jakarta.persistence.repository.example.BeanBatchEntity;
import com.chavaillaz.jakarta.persistence.repository.example.BeanBatchEntity.BatchId;
import com.chavaillaz.jakarta.persistence.repository.example.BrewerEntity;
import com.chavaillaz.jakarta.persistence.repository.example.InventoryEntity;
import com.chavaillaz.jakarta.persistence.repository.example.LoanEntity;
import com.chavaillaz.jakarta.persistence.repository.example.StockEntity;

/**
 * Exercises the identifiers holding more than basic attributes, none of which a cursor token carries as it is: an
 * embeddable, an association, and an association to an entity having such an identifier itself.
 */
@DisplayName("Scrolling through an entity with a nested identifier")
class StockCursorTest extends HibernateTest {

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(StockEntity.class, BeanBatchEntity.class, InventoryEntity.class, LoanEntity.class, BrewerEntity.class);
    }

    private static BeanBatchEntity batch(String roasterCode, int batchNumber) {
        BeanBatchEntity batch = new BeanBatchEntity();
        batch.setId(new BatchId(roasterCode, batchNumber));
        batch.setLabel(roasterCode + batchNumber);
        return batch;
    }

    private static BrewerEntity brewer(String name) {
        BrewerEntity brewer = new BrewerEntity();
        brewer.setName(name);
        return brewer;
    }

    /**
     * Walks an ordering both ways, and gets the statements it took.
     */
    private List<String> walk(Class<?> type, String sort) {
        recordStatements();
        runInTransaction(entityManager -> assertWalked(entityManager, type, Sort.parse(sort)));
        return statements();
    }

    @ParameterizedTest(name = "ordered by \"{0}\"")
    @ValueSource(strings = {"", "-id.batch.id.roasterCode", "id.place.rack,-id.batch.id.batchNumber", "-bags"})
    @DisplayName("walks an embedded identifier over an embeddable and over the identifier of another entity")
    void walksAnEmbeddedIdentifier(String sort) {
        BeanBatchEntity first = batch("KLD", 1);
        BeanBatchEntity second = batch("KLD", 2);
        BeanBatchEntity other = batch("MKB", 1);
        persist(first, second, other, stock(other, "B", 1, 5), stock(first, "A", 2, 5), stock(second, "A", 1, 3),
                stock(first, "B", 1, 5), stock(other, "A", 1, 3), stock(first, "A", 1, 5));

        assertThat(walk(StockEntity.class, sort)).noneMatch(statement -> statement.contains(" join "));
    }

    @ParameterizedTest(name = "ordered by \"{0}\"")
    @ValueSource(strings = {"", "-brewer.id", "borrower,-brewer.id"})
    @DisplayName("walks an identifier class holding an association, read from its foreign key and not from its target")
    void walksAnIdentifierClassWithAnAssociation(String sort) {
        BrewerEntity mokaPot = brewer("Moka Pot");
        BrewerEntity chemex = brewer("Chemex");
        persist(mokaPot, chemex, loan(chemex, 2, "Ada"), loan(mokaPot, 2, "Grace"), loan(chemex, 1, "Grace"), loan(mokaPot, 1, "Ada"), loan(chemex, 3, "Ada"));

        assertThat(walk(LoanEntity.class, sort)).noneMatch(statement -> statement.contains(" join "));
        // Oracle is asked for the language it sorts in as well
        assertThat(walk(LoanEntity.class, "-brewer.name")).filteredOn(statement -> statement.contains(" from loan "))
                .isNotEmpty()
                .allMatch(statement -> statement.contains(" left join brewer "));
    }

    @Test
    @DisplayName("walks an identifier class holding an embeddable, whose components are never null although declared so")
    void walksAnIdentifierClassWithAnEmbeddable() {
        persist(inventory("B", 1, 2024), inventory("A", 2, 2024), inventory("A", 1, 2025), inventory("A", 1, 2024));

        assertThat(walk(InventoryEntity.class, "-place.aisle")).isNotEmpty();
    }

    @Test
    @DisplayName("refuses a nullable attribute of an entity the identifier refers to")
    void refusesANullableAttributeBehindTheIdentifier() {
        BeanBatchEntity batch = batch("KLD", 1);
        persist(batch, stock(batch, "A", 1, 5));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> walk(StockEntity.class, "id.batch.roastedOn"))
                .withMessageContaining("nullable property id.batch.roastedOn");
    }

}
