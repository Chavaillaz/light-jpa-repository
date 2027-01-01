package com.chavaillaz.jakarta.persistence.repository.example;

import static jakarta.persistence.GenerationType.IDENTITY;
import static jakarta.persistence.InheritanceType.SINGLE_TABLE;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import com.chavaillaz.jakarta.persistence.Identifiable;

/**
 * A purchase, embedding the same address twice: its city is mandatory where the embeddable declares it, but nullable
 * in the column the second one overrides it with.
 */
@Getter
@Setter
@Entity(name = "Purchase")
@Table(name = "purchase")
@Inheritance(strategy = SINGLE_TABLE)
public class PurchaseEntity implements Identifiable<Long> {

    @Id
    @GeneratedValue(strategy = IDENTITY)
    private @Nullable Long id;

    @Embedded
    private Address billing;

    /**
     * Not set when the coffee is collected at the counter.
     */
    @Embedded
    @AttributeOverride(name = "city", column = @Column(name = "shipping_city"))
    private @Nullable Address shipping;

    public static PurchaseEntity purchase(String billingCity, @Nullable String shippingCity) {
        PurchaseEntity purchase = new PurchaseEntity();
        purchase.setBilling(new Address(billingCity));
        purchase.setShipping(shippingCity == null ? null : new Address(shippingCity));
        return purchase;
    }

    @Override
    public String toString() {
        return "Purchase[%d]".formatted(id);
    }

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Address {

        @Column(nullable = false)
        private String city;

    }

}
