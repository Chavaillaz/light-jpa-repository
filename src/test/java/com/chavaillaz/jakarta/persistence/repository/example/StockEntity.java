package com.chavaillaz.jakarta.persistence.repository.example;

import static jakarta.persistence.FetchType.LAZY;

import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.io.Serial;
import java.io.Serializable;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import com.chavaillaz.jakarta.persistence.Identifiable;

/**
 * The stock of a batch in a place of the warehouse, whose embedded identifier is nested over both: over an embeddable,
 * and over an association to an entity having an embedded identifier itself.
 */
@Getter
@Setter
@Entity(name = "Stock")
@Table(name = "stock")
public class StockEntity implements Identifiable<StockEntity.StockId> {

    @EmbeddedId
    private @Nullable StockId id;

    private int bags;

    public static StockEntity stock(BeanBatchEntity batch, String aisle, int rack, int bags) {
        StockEntity stock = new StockEntity();
        stock.setId(new StockId(batch, new Place(aisle, rack)));
        stock.setBags(bags);
        return stock;
    }

    @Override
    public String toString() {
        return "Stock[%s%d, %d]".formatted(id.getPlace().getAisle(), id.getPlace().getRack(), bags);
    }

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class StockId implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        @ManyToOne(fetch = LAZY)
        @SuppressWarnings("serial")
        private BeanBatchEntity batch;

        @Embedded
        private Place place;

    }

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Place implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private String aisle;

        private int rack;

    }

}
