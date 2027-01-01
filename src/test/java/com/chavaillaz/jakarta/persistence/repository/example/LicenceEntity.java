package com.chavaillaz.jakarta.persistence.repository.example;

import static jakarta.persistence.FetchType.LAZY;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import com.chavaillaz.jakarta.persistence.Identifiable;

/**
 * The licence of a roaster, identified by that roaster alone: the provider holds the association as the identifier,
 * and not the value identifying what it refers to.
 */
@Getter
@Setter
@Entity(name = "Licence")
@Table(name = "licence")
public class LicenceEntity implements Identifiable<Long> {

    @Id
    @OneToOne(fetch = LAZY)
    @JoinColumn(name = "roaster_id")
    private @Nullable RoasterEntity roaster;

    @Column(nullable = false)
    private String code;

    public static LicenceEntity licence(RoasterEntity roaster, String code) {
        LicenceEntity licence = new LicenceEntity();
        licence.setRoaster(roaster);
        licence.setCode(code);
        return licence;
    }

    @Override
    public @Nullable Long getId() {
        return roaster == null ? null : roaster.getId();
    }

    @Override
    public String toString() {
        return "Licence[%s]".formatted(code);
    }

}
