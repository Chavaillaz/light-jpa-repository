package com.chavaillaz.jakarta.persistence.repository.example;

import static jakarta.persistence.FetchType.LAZY;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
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
 * A sample of a lot sent to a taster, identified by an embedded identifier, and ordered on what its lot holds.
 */
@Getter
@Setter
@Entity(name = "Sample")
@Table(name = "lot_sample")
public class SampleEntity implements Identifiable<SampleEntity.SampleId> {

    @EmbeddedId
    private @Nullable SampleId id;

    @ManyToOne(fetch = LAZY, optional = false)
    @JoinColumn(name = "lot_id")
    private LotEntity lot;

    public static SampleEntity sample(String taster, int cup, LotEntity lot) {
        SampleEntity sample = new SampleEntity();
        sample.setId(new SampleId(taster, cup));
        sample.setLot(lot);
        return sample;
    }

    @Override
    public String toString() {
        return "Sample[%s, %d]".formatted(id.getTaster(), id.getCup());
    }

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class SampleId implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private String taster;

        private int cup;

    }

}
