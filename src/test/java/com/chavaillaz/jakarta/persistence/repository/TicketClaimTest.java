package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.GEISHA;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.SIDAMO;
import static com.chavaillaz.jakarta.persistence.repository.example.Coffees.roaster;
import static com.chavaillaz.jakarta.persistence.repository.example.RepairEntity.repair;
import static com.chavaillaz.jakarta.persistence.repository.example.TakeawayTicketEntity.takeaway;
import static jakarta.persistence.LockModeType.PESSIMISTIC_FORCE_INCREMENT;
import static jakarta.persistence.LockModeType.PESSIMISTIC_WRITE;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static java.util.concurrent.CompletableFuture.anyOf;
import static java.util.concurrent.CompletableFuture.supplyAsync;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.hibernate.Timeouts.SKIP_LOCKED_MILLI;
import static org.hibernate.jpa.SpecHints.HINT_SPEC_LOCK_TIMEOUT;
import static org.hibernate.query.restriction.Restriction.equal;
import static org.hibernate.query.restriction.Restriction.greaterThan;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.query.SelectionQuery;
import org.hibernate.query.restriction.Restriction;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.chavaillaz.jakarta.persistence.repository.example.CoffeeEntity;
import com.chavaillaz.jakarta.persistence.repository.example.CoffeeEntity_;
import com.chavaillaz.jakarta.persistence.repository.example.Coffees;
import com.chavaillaz.jakarta.persistence.repository.example.RepairEntity;
import com.chavaillaz.jakarta.persistence.repository.example.RepairEntity_;
import com.chavaillaz.jakarta.persistence.repository.example.RoasterEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TakeawayTicketEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TastingNoteEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TastingNoteEntity_;
import com.chavaillaz.jakarta.persistence.repository.example.TicketEntity;
import com.chavaillaz.jakarta.persistence.repository.example.TicketEntity_;

@DisplayName("Claiming the next entity")
class TicketClaimTest extends HibernateTest {

    /**
     * What a statement waiting for a locked row holds: an update, a {@code for update} clause or an {@code updlock} hint.
     */
    private static final Pattern LOCKING = Pattern.compile("update|updlock");

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(TicketEntity.class, TakeawayTicketEntity.class, RepairEntity.class, CoffeeEntity.class, RoasterEntity.class, TastingNoteEntity.class);
    }

    private static <E> Optional<E> claim(EntityQueries<E> queries, EntityManager entityManager, @Nullable Restriction<? super E> restriction, @Nullable Criteria<E> criteria, Sort sort, LockModeType lockMode) {
        return queries.first(new TestContext<>(entityManager, (criteriaBuilder, root) -> List.of(), Map.of()), restriction, criteria, sort, lockMode);
    }

    /**
     * Claims the next entity while another transaction holds it, which handles it and commits once this one has
     * selected the same entity and is about to wait for its lock.
     *
     * @param <E>    The type of the claimed entity
     * @param claim  The claim both transactions make
     * @param handle What the other transaction does with the entity
     * @return The entity left to this transaction
     */
    private <E> E claimAfter(Function<EntityManager, Optional<E>> claim, Consumer<E> handle) {
        CompletableFuture<Void> waiting = new CompletableFuture<>();
        UnaryOperator<String> inspector = sql -> {
            if (LOCKING.matcher(sql).find()) {
                waiting.complete(null);
            }
            return sql;
        };

        CompletableFuture<Optional<E>> next = inTransaction(entityManager -> {
            E first = claim.apply(entityManager).orElseThrow();
            CompletableFuture<Optional<E>> claiming = supplyAsync(() -> {
                try (Session other = sessionFactory.withOptions().statementInspector(inspector).openSession()) {
                    return other.fromTransaction(transaction -> claim.apply(other));
                }
            });
            // Whichever comes first, a claim failing beforehand never waiting for a lock
            anyOf(waiting, claiming).join();
            handle.accept(first);
            return claiming;
        });
        return next.join().orElseThrow();
    }

    @Test
    @DisplayName("passes over the root of a joined hierarchy that another transaction handled in the meantime")
    void passesOverTheRootOfAJoinedHierarchy() {
        persist(takeaway("Espresso", "Ada"), takeaway("Ristretto", "Grace"));

        TicketEntity ticket = claimAfter(
                entityManager -> claim(EntityQueries.of(TicketEntity.class), entityManager, equal(TicketEntity_.served, false), null, Sort.NONE, PESSIMISTIC_WRITE),
                first -> first.setServed(true));

        assertThat(ticket.getDrink()).as("the espresso was served while waiting for its lock").isEqualTo("Ristretto");
    }

    @Test
    @DisplayName("passes over the leaf of a joined hierarchy that another transaction handled in the meantime")
    void passesOverTheLeafOfAJoinedHierarchy() {
        persist(takeaway("Espresso", "Ada"), takeaway("Ristretto", "Grace"));

        TakeawayTicketEntity ticket = claimAfter(
                entityManager -> claim(EntityQueries.of(TakeawayTicketEntity.class), entityManager, equal(TicketEntity_.served, false), null, Sort.NONE, PESSIMISTIC_WRITE),
                first -> first.setServed(true));

        assertThat(ticket.getDrink()).as("the espresso was served while waiting for its lock").isEqualTo("Ristretto");
    }

    @Test
    @DisplayName("passes over an entity with a secondary table that another transaction handled in the meantime")
    void passesOverAnEntityWithASecondaryTable() {
        persist(repair("Grinder", "Burrs worn out"), repair("Brewer", "Pump leaking"));

        RepairEntity repair = claimAfter(
                entityManager -> claim(EntityQueries.of(RepairEntity.class), entityManager, equal(RepairEntity_.done, false), null, Sort.NONE, PESSIMISTIC_WRITE),
                first -> first.setDone(true));

        assertThat(repair.getMachine()).as("the grinder was repaired while waiting for its lock").isEqualTo("Brewer");
    }

    @Test
    @DisplayName("passes over an entity ordered through an association that another transaction handled in the meantime")
    void passesOverAnEntityOrderedThroughAnAssociation() {
        runInTransaction(Coffees::persistMenu);

        CoffeeEntity coffee = claimAfter(
                entityManager -> claim(EntityQueries.of(CoffeeEntity.class), entityManager, greaterThan(CoffeeEntity_.strength, 5), null, Sort.parse("roaster.name,-strength"), PESSIMISTIC_WRITE),
                first -> first.setStrength(0));

        assertThat(coffee.getName()).as("the harrar was watered down while waiting for its lock").isEqualTo(SIDAMO);
    }

    @Test
    @DisplayName("passes over an entity left alone by another transaction, which changed a row its criteria read")
    void passesOverAnEntityWhoseCriteriaReadAnotherRow() {
        runInTransaction(Coffees::persistMenu);
        Criteria<CoffeeEntity> citrus = Criteria.exists(TastingNoteEntity.class, "coffee",
                (criteriaBuilder, note) -> criteriaBuilder.equal(note.get(TastingNoteEntity_.flavour), "Citrus"));

        CoffeeEntity coffee = claimAfter(
                entityManager -> claim(EntityQueries.of(CoffeeEntity.class), entityManager, null, citrus, Sort.parse("name"), PESSIMISTIC_WRITE),
                first -> first.getNotes().forEach(note -> note.setFlavour("Jasmine")));

        assertThat(coffee.getName()).as("the geisha was tasted again while waiting for its lock").isEqualTo(SIDAMO);
    }

    @Test
    @DisplayName("passes over an entity handled in the meantime although both transactions had read it beforehand")
    void passesOverAnEntityReadBeforehand() {
        persist(repair("Grinder", "Burrs worn out"), repair("Brewer", "Pump leaking"));

        RepairEntity repair = claimAfter(
                entityManager -> {
                    entityManager.createQuery("from Repair", RepairEntity.class).getResultList();
                    return claim(EntityQueries.of(RepairEntity.class), entityManager, equal(RepairEntity_.done, false), null, Sort.NONE, PESSIMISTIC_WRITE);
                },
                first -> first.setDone(true));

        assertThat(repair.getMachine()).as("the grinder was repaired while waiting for its lock").isEqualTo("Brewer");
    }

    @Test
    @DisplayName("refuses a versioned entity read beforehand and changed in the meantime, although it still matches")
    void refusesAVersionedEntityReadBeforehand() {
        persist(takeaway("Espresso", "Ada"));

        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> claimAfter(
                        entityManager -> {
                            entityManager.createQuery("from Ticket", TicketEntity.class).getResultList();
                            return claim(EntityQueries.of(TicketEntity.class), entityManager, equal(TicketEntity_.served, false), null, Sort.NONE, PESSIMISTIC_WRITE);
                        },
                        first -> first.setDrink("Ristretto")))
                .withCauseInstanceOf(OptimisticLockException.class);
    }

    @Test
    @DisplayName("raises the version of the entity it returns, and not that of the one it passes over")
    void raisesTheVersionOfTheClaimedEntityOnly() {
        persist(takeaway("Espresso", "Ada"), takeaway("Ristretto", "Grace"));

        claimAfter(
                entityManager -> claim(EntityQueries.of(TicketEntity.class), entityManager, equal(TicketEntity_.served, false), null, Sort.NONE, PESSIMISTIC_FORCE_INCREMENT),
                first -> first.setServed(true));

        List<TicketEntity> tickets = inTransaction(entityManager -> entityManager.createQuery("from Ticket order by id", TicketEntity.class).getResultList());
        assertThat(tickets)
                .extracting(TicketEntity::getVersion)
                .as("the espresso was claimed then served by the other transaction, the ristretto only claimed")
                .containsExactly(2L, 1L);
    }

    @Test
    @DisplayName("raises the version once when the same transaction claims the entity again")
    void raisesTheVersionOnce() {
        persist(takeaway("Espresso", "Ada"));

        Optional<TicketEntity> ticket = inTransaction(entityManager -> {
            claim(EntityQueries.of(TicketEntity.class), entityManager, null, null, Sort.NONE, PESSIMISTIC_FORCE_INCREMENT);
            return claim(EntityQueries.of(TicketEntity.class), entityManager, null, null, Sort.NONE, PESSIMISTIC_FORCE_INCREMENT);
        });

        assertThat(ticket).hasValueSatisfying(claimed -> assertThat(claimed.getVersion()).isEqualTo(1L));
    }

    @Test
    @DisplayName("claims an entity read beforehand, and raises its version, in a session skipping the locked rows")
    void claimsInASessionSkippingLockedRows() {
        persist(roaster("Kaldi Roasting", "Switzerland"));

        Optional<RoasterEntity> roaster = inTransaction(entityManager -> {
            entityManager.setProperty(HINT_SPEC_LOCK_TIMEOUT, SKIP_LOCKED_MILLI);
            entityManager.createQuery("from Roaster", RoasterEntity.class).getResultList();
            return claim(EntityQueries.of(RoasterEntity.class), entityManager, null, null, Sort.NONE, PESSIMISTIC_FORCE_INCREMENT);
        });

        assertThat(roaster).hasValueSatisfying(claimed -> assertThat(claimed.getVersion()).isEqualTo(1L));
    }

    @Test
    @DisplayName("raises the version of an entity without locking its collections, which a lock timeout has Hibernate do")
    void raisesTheVersionWithoutLockingCollections() {
        runInTransaction(Coffees::persistMenu);

        inTransaction(entityManager -> {
            entityManager.setProperty(HINT_SPEC_LOCK_TIMEOUT, 1_000);
            recordStatements();
            return claim(EntityQueries.of(RoasterEntity.class), entityManager, null, null, Sort.NONE, PESSIMISTIC_FORCE_INCREMENT);
        });

        assertThat(statements())
                .as("the roaster is selected then updated, its coffees being left alone")
                .isNotEmpty()
                .noneMatch(sql -> sql.contains("coffee"));
    }

    /**
     * Oracle limits the rows before it skips any, and finds none.
     */
    @Test
    @DisplayName("takes the next free entity in a session skipping the locked rows")
    @DisabledIfSystemProperty(named = "database", matches = "oracle")
    void takesTheNextFreeEntity() {
        persist(roaster("Kaldi Roasting", "Switzerland"), roaster("Nordic Beans", "Norway"));

        Optional<RoasterEntity> next = inTransaction(entityManager -> {
            claim(EntityQueries.of(RoasterEntity.class), entityManager, null, null, Sort.NONE, PESSIMISTIC_WRITE);
            return inTransaction(other -> {
                other.setProperty(HINT_SPEC_LOCK_TIMEOUT, SKIP_LOCKED_MILLI);
                return claim(EntityQueries.of(RoasterEntity.class), other, null, null, Sort.NONE, PESSIMISTIC_WRITE);
            });
        });

        assertThat(next)
                .as("the first roaster is held by the other transaction")
                .hasValueSatisfying(claimed -> assertThat(claimed.getName()).isEqualTo("Nordic Beans"));
    }

    @Test
    @DisplayName("lets a versioned entity be written although another transaction changed it while this one was waiting for its lock")
    void writesAnEntityChangedInTheMeantime() {
        persist(takeaway("Espresso", "Ada"));

        claimAfter(
                entityManager -> claim(EntityQueries.of(TicketEntity.class), entityManager, equal(TicketEntity_.served, false), null, Sort.NONE, PESSIMISTIC_WRITE)
                        .map(ticket -> {
                            ticket.setDrink("Double " + ticket.getDrink());
                            return ticket;
                        }),
                first -> assertThat(first.getDrink()).isEqualTo("Double Espresso"));

        List<TicketEntity> tickets = inTransaction(entityManager -> entityManager.createQuery("from Ticket", TicketEntity.class).getResultList());
        assertThat(tickets)
                .extracting(TicketEntity::getDrink)
                .as("doubled by each of the transactions")
                .containsExactly("Double Double Espresso");
    }

    @ParameterizedTest(name = "under {0}")
    @EnumSource(names = {"PESSIMISTIC_READ", "PESSIMISTIC_WRITE", "PESSIMISTIC_FORCE_INCREMENT"})
    @DisplayName("gives up on an entity it keeps selecting although it no longer matches")
    void givesUpOnAnEntityStillSelected(LockModeType lockMode) {
        persist(takeaway("Espresso", "Ada"));
        // Selects the ticket whatever the restriction, as a transaction does whose snapshot hides that it was served,
        // but not when checking the ticket, which adds criteria
        EntityQueries<TicketEntity> snapshot = new EntityQueries<>(TicketEntity.class, EntityOrdering.of(TicketEntity.class)) {

            private int queries;

            @Override
            public SelectionQuery<TicketEntity> createQuery(RepositoryContext<TicketEntity> context, @Nullable Restriction<? super TicketEntity> restriction, @Nullable Criteria<TicketEntity> criteria, Sort sort) {
                assertThat(++queries).as("a claim must not go on forever").isLessThan(10);
                return super.createQuery(context, criteria == null ? null : restriction, criteria, sort);
            }

        };

        assertThatIllegalStateException()
                .isThrownBy(() -> runInTransaction(entityManager -> claim(snapshot, entityManager, equal(TicketEntity_.served, true), null, Sort.NONE, lockMode)))
                .withMessageContaining("no longer matches once locked");
    }

    @Test
    @DisplayName("accepts criteria fetching a collection, whose rows are neither claimed nor limited")
    void acceptsAFetchedCollection() {
        runInTransaction(Coffees::persistMenu);
        Criteria<CoffeeEntity> fetching = (criteriaBuilder, query, root) -> {
            root.fetch(CoffeeEntity_.notes, LEFT);
            return criteriaBuilder.equal(root.get(CoffeeEntity_.name), GEISHA);
        };

        Optional<CoffeeEntity> coffee = inTransaction(entityManager -> claim(EntityQueries.of(CoffeeEntity.class), entityManager, null, fetching, Sort.NONE, PESSIMISTIC_WRITE));

        assertThat(coffee).hasValueSatisfying(claimed ->
                assertThat(claimed.getNotes()).extracting(TastingNoteEntity::getFlavour).containsExactlyInAnyOrder("Jasmine", "Citrus"));
    }

    @Test
    @DisplayName("accepts criteria fetching an association")
    void acceptsAFetch() {
        runInTransaction(Coffees::persistMenu);
        Criteria<CoffeeEntity> fetching = (criteriaBuilder, query, root) -> {
            root.fetch(CoffeeEntity_.roaster);
            return criteriaBuilder.equal(root.get(CoffeeEntity_.name), SIDAMO);
        };

        Optional<CoffeeEntity> coffee = inTransaction(entityManager -> claim(EntityQueries.of(CoffeeEntity.class), entityManager, null, fetching, Sort.NONE, PESSIMISTIC_WRITE));

        assertThat(coffee).hasValueSatisfying(claimed -> assertThat(Hibernate.isInitialized(claimed.getRoaster())).isTrue());
    }

}
