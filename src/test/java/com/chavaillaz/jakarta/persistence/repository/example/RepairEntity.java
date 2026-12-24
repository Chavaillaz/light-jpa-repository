package com.chavaillaz.jakarta.persistence.repository.example;

import static jakarta.persistence.GenerationType.IDENTITY;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import com.chavaillaz.jakarta.persistence.Identifiable;

/**
 * A repair waiting for a technician, whose report is kept in a secondary table, joined to read the repair.
 */
@Getter
@Setter
@Entity(name = "Repair")
@Table(name = "repair")
@SecondaryTable(name = "repair_report")
public class RepairEntity implements Identifiable<Long> {

    @Id
    @GeneratedValue(strategy = IDENTITY)
    private @Nullable Long id;

    @Column(nullable = false)
    private String machine;

    private boolean done;

    @Column(table = "repair_report", nullable = false)
    private String report;

    public static RepairEntity repair(String machine, String report) {
        RepairEntity repair = new RepairEntity();
        repair.setMachine(machine);
        repair.setReport(report);
        return repair;
    }

    @Override
    public String toString() {
        return "Repair[%s]".formatted(machine);
    }

}
