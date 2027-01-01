package com.chavaillaz.jakarta.persistence.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hibernate.annotations.NotFoundAction.IGNORE;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.util.List;
import java.util.Map;

import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.SoftDelete;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Hibernate orders on most associations by their foreign key, but joins the row of the ones below to tell whether there
 * is one.
 */
@DisplayName("Sorting on an association")
class AssociationOrderingTest extends HibernateTest {

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(Barista.class, Locker.class, Mentor.class, Shop.class, Sponsor.class);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"locker", "mentor", "shop", "sponsor"})
    @DisplayName("keeps the entities having none, which the total counts")
    void keepsTheEntitiesHavingNone(String association) {
        Barista settled = new Barista();
        settled.id = 1L;
        settled.mentor = new Mentor();
        settled.shop = new Shop();
        settled.sponsor = new Sponsor();
        Locker locker = new Locker();
        locker.barista = settled;
        Barista newcomer = new Barista();
        newcomer.id = 2L;
        persist(settled.mentor, settled.shop, settled.sponsor, settled, locker, newcomer);

        PaginationResult<Barista> page = inTransaction(entityManager -> EntityQueries.of(Barista.class).search(
                new TestContext<>(entityManager, (builder, root) -> List.of(), Map.of()), null, null, Pageable.of(0, 2, Sort.parse(association))));

        assertThat(page.items()).extracting(barista -> barista.id).containsExactlyInAnyOrder(1L, 2L);
        assertThat(page.totalItems()).isEqualTo(2);
    }

    @Entity(name = "Barista")
    @Table(name = "barista")
    static class Barista {

        @Id
        private Long id;

        @OneToOne(mappedBy = "barista")
        private @Nullable Locker locker;

        @ManyToOne
        private @Nullable Mentor mentor;

        @ManyToOne
        @NotFound(action = IGNORE)
        private @Nullable Shop shop;

        @ManyToOne
        private @Nullable Sponsor sponsor;

    }

    @Entity(name = "Locker")
    @Table(name = "locker")
    static class Locker {

        @Id
        private Long id = 1L;

        @OneToOne
        private Barista barista;

    }

    @SoftDelete
    @Entity(name = "Mentor")
    @Table(name = "mentor")
    static class Mentor {

        @Id
        private Long id = 1L;

    }

    @Entity(name = "Shop")
    @Table(name = "shop")
    static class Shop {

        @Id
        private Long id = 1L;

    }

    @Entity(name = "Sponsor")
    @Table(name = "sponsor")
    @SQLRestriction("withdrawn_in is null")
    static class Sponsor {

        @Id
        private Long id = 1L;

        @Column(name = "withdrawn_in")
        private @Nullable Integer withdrawnIn;

    }

}
