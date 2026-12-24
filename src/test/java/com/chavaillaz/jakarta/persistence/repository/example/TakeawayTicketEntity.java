package com.chavaillaz.jakarta.persistence.repository.example;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.Setter;

/**
 * A ticket to take away, whose table is joined to the one of every ticket.
 */
@Getter
@Setter
@Entity(name = "TakeawayTicket")
@Table(name = "takeaway_ticket")
public class TakeawayTicketEntity extends TicketEntity {

    @Column(nullable = false)
    private String customer;

    public static TakeawayTicketEntity takeaway(String drink, String customer) {
        TakeawayTicketEntity ticket = new TakeawayTicketEntity();
        ticket.setDrink(drink);
        ticket.setCustomer(customer);
        return ticket;
    }

}
