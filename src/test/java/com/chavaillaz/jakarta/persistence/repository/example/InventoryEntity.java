package com.chavaillaz.jakarta.persistence.repository.example;

import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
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
import com.chavaillaz.jakarta.persistence.repository.example.StockEntity.Place;

/**
 * What was counted in a place of the warehouse in a season, whose identifier class holds an embeddable: the metamodel
 * declares its components nullable, which those of an identifier never are.
 */
@Getter
@Setter
@Entity(name = "Inventory")
@Table(name = "inventory")
@IdClass(InventoryEntity.InventoryId.class)
public class InventoryEntity implements Identifiable<InventoryEntity.InventoryId> {

    @Id
    @Embedded
    private @Nullable Place place;

    @Id
    private int season;

    private int bags;

    public static InventoryEntity inventory(String aisle, int rack, int season) {
        InventoryEntity inventory = new InventoryEntity();
        inventory.setPlace(new Place(aisle, rack));
        inventory.setSeason(season);
        return inventory;
    }

    @Override
    public @Nullable InventoryId getId() {
        return place == null ? null : new InventoryId(place, season);
    }

    @Override
    public String toString() {
        return "Inventory[%s%d, %d]".formatted(place.getAisle(), place.getRack(), season);
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class InventoryId implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private Place place;

        private int season;

    }

}
