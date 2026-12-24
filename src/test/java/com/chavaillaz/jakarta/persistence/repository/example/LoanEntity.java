package com.chavaillaz.jakarta.persistence.repository.example;

import static jakarta.persistence.FetchType.LAZY;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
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
 * The loan of a brewer for a week, identified by both: an association is part of the identifier, whose class holds the
 * identifier of the brewer in its place.
 */
@Getter
@Setter
@Entity(name = "Loan")
@Table(name = "loan")
@IdClass(LoanEntity.LoanId.class)
public class LoanEntity implements Identifiable<LoanEntity.LoanId> {

    @Id
    @ManyToOne(fetch = LAZY)
    @JoinColumn(name = "brewer_id")
    private @Nullable BrewerEntity brewer;

    @Id
    private int week;

    @Column(nullable = false)
    private String borrower;

    public static LoanEntity loan(BrewerEntity brewer, int week, String borrower) {
        LoanEntity loan = new LoanEntity();
        loan.setBrewer(brewer);
        loan.setWeek(week);
        loan.setBorrower(borrower);
        return loan;
    }

    @Override
    public @Nullable LoanId getId() {
        return brewer == null ? null : new LoanId(brewer.getId(), week);
    }

    @Override
    public String toString() {
        return "Loan[%s, %d]".formatted(borrower, week);
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class LoanId implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private Long brewer;

        private int week;

    }

}
