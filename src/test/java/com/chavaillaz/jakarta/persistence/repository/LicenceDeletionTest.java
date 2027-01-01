package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.roaster;
import static com.chavaillaz.jakarta.persistence.repository.example.LicenceEntity.licence;
import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.chavaillaz.jakarta.persistence.repository.example.CoffeeEntity;
import com.chavaillaz.jakarta.persistence.repository.example.LicenceEntity;
import com.chavaillaz.jakarta.persistence.repository.example.RoasterEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TastingNoteEntity;

@DisplayName("Deleting an entity identified by an association alone")
class LicenceDeletionTest extends HibernateTest {

    private Long identifier;

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(LicenceEntity.class, RoasterEntity.class, CoffeeEntity.class, TastingNoteEntity.class);
    }

    @BeforeEach
    void grantTheLicence() {
        RoasterEntity roaster = roaster("Moka Brothers", "France");
        persist(roaster, licence(roaster, "FR-1"));
        identifier = roaster.getId();
    }

    private long remainingCount() {
        return inTransaction(entityManager -> new LicenceRepository(entityManager).count());
    }

    @Test
    @DisplayName("deletes a detached copy")
    void deletesADetachedCopy() {
        LicenceEntity detached = inTransaction(entityManager -> new LicenceRepository(entityManager).getById(identifier));

        runInTransaction(entityManager -> new LicenceRepository(entityManager).delete(detached));

        assertThat(remainingCount()).isZero();
    }

    @Test
    @DisplayName("deletes it once when it is given twice")
    void deletesOnce() {
        runInTransaction(entityManager -> {
            LicenceRepository repository = new LicenceRepository(entityManager);
            LicenceEntity licence = repository.getById(identifier);

            repository.delete(licence);
            repository.delete(licence);
        });

        assertThat(remainingCount()).isZero();
    }

    static class LicenceRepository extends AbstractRepository<LicenceEntity, Long> {

        LicenceRepository(EntityManager entityManager) {
            super(entityManager, LicenceEntity.class);
        }

    }

}
