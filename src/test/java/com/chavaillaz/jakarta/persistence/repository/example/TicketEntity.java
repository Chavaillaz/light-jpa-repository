package com.chavaillaz.jakarta.persistence.repository.example;

import static jakarta.persistence.GenerationType.IDENTITY;
import static jakarta.persistence.InheritanceType.JOINED;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import com.chavaillaz.jakarta.persistence.Identifiable;

/**
 * A ticket waiting at the counter, the root of a hierarchy keeping each subtype in a table of its own: reading any
 * ticket joins those tables, whose rows PostgreSQL and Oracle cannot lock in the statement joining them.
 */
@Getter
@Setter
@Entity(name = "Ticket")
@Table(name = "ticket")
@Inheritance(strategy = JOINED)
public class TicketEntity implements Identifiable<Long> {

    @Id
    @GeneratedValue(strategy = IDENTITY)
    private @Nullable Long id;

    @Column(nullable = false)
    private String drink;

    private boolean served;

    /**
     * Raised by a claim asking for it, on the ticket it returns and on no other.
     */
    @Version
    private long version;

    @Override
    public String toString() {
        return "Ticket[%s]".formatted(drink);
    }

}
