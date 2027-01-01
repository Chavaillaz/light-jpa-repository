package com.chavaillaz.jakarta.persistence.repository.example;

import jakarta.persistence.Basic;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A purchase renewed by itself, whose period is mandatory although its column is nullable, a plain purchase having no
 * value for it in the table both share.
 */
@Getter
@Setter
@Entity(name = "Subscription")
public class SubscriptionEntity extends PurchaseEntity {

    @Embedded
    private Plan plan;

    public static SubscriptionEntity subscription(String city, String period) {
        SubscriptionEntity subscription = new SubscriptionEntity();
        subscription.setBilling(new Address(city));
        subscription.setPlan(new Plan(period));
        return subscription;
    }

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Plan {

        @Basic(optional = false)
        private String period;

    }

}
