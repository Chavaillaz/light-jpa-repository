package com.chavaillaz.jakarta.persistence.repository;

import static com.chavaillaz.jakarta.persistence.repository.example.HarvestEntity.harvest;
import static com.chavaillaz.jakarta.persistence.repository.example.LotEntity.lot;
import static com.chavaillaz.jakarta.persistence.repository.example.SampleEntity.sample;
import static java.time.ZoneOffset.UTC;
import static java.time.ZoneOffset.ofHours;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.chavaillaz.jakarta.persistence.repository.example.HarvestEntity;
import com.chavaillaz.jakarta.persistence.repository.example.HarvestEntity.HarvestId;
import com.chavaillaz.jakarta.persistence.repository.example.LotEntity;
import com.chavaillaz.jakarta.persistence.repository.example.SampleEntity;

/**
 * Exercises the keys that come back from Java as another value than the one the database holds and orders on: a walk
 * comparing the rows with what a token carries would silently miss some of them, or return others twice.
 */
@DisplayName("Scrolling on a key that does not read back as it is stored")
class LotCursorTest extends HibernateTest {

    @BeforeAll
    static void setupAll() {
        setupSessionFactory(LotEntity.class, SampleEntity.class, HarvestEntity.class);
    }

    private static <E> CursorResult<E> page(EntityManager entityManager, Class<E> type, @Nullable String token, int size, Sort sort) {
        return page(entityManager, type, null, token, size, sort);
    }

    private static <E> CursorResult<E> page(EntityManager entityManager, Class<E> type, @Nullable Criteria<E> criteria, @Nullable String token, int size, Sort sort) {
        return EntityQueries.of(type).scroll(new TestContext<>(entityManager, (builder, root) -> List.of(), Map.of()), null, criteria, Cursor.of(token, size, sort));
    }

    /**
     * Walks an ordering to its last page then back to its first one, by pages of each size, checking that either walk
     * returns what a query without pages does.
     */
    static <E> void assertWalked(EntityManager entityManager, Class<E> type, Sort sort) {
        assertWalked(entityManager, type, null, sort);
    }

    static <E> void assertWalked(EntityManager entityManager, Class<E> type, @Nullable Criteria<E> criteria, Sort sort) {
        List<E> expected = EntityQueries.of(type)
                .search(new TestContext<>(entityManager, (builder, root) -> List.of(), Map.of()), null, criteria, Pageable.sortedBy(sort))
                .items();

        for (int size = 1; size <= expected.size(); size++) {
            CursorResult<E> page = page(entityManager, type, criteria, null, size, sort);
            List<E> forward = new ArrayList<>(page.items());
            // Either walk is bounded one item past the whole list, so that one that never ends fails the test rather
            // than hangs it
            while (page.hasNext() && forward.size() <= expected.size()) {
                page = page(entityManager, type, criteria, page.next(), size, sort);
                forward.addAll(page.items());
            }
            assertThat(forward).as("walking %s forward by pages of %d", sort, size).containsExactlyElementsOf(expected);

            List<E> backward = new ArrayList<>(page.items());
            while (page.hasPrevious() && backward.size() <= expected.size()) {
                page = page(entityManager, type, criteria, page.previous(), size, sort);
                backward.addAll(0, page.items());
            }
            assertThat(backward).as("walking %s backward by pages of %d", sort, size).containsExactlyElementsOf(expected);
        }
    }

    /**
     * Adds cents to every price, as another application writing decimals would: 1234567.89 has more digits than the
     * seven a {@code Float} holds, and reads back as 1234567.9.
     */
    private void addCents() {
        runInTransaction(entityManager -> entityManager.createNativeStatement("update lot set price = price + 0.89").execute());
    }

    @ParameterizedTest(name = "ordered by {0}")
    @ValueSource(strings = {"price", "-price", "-price,farm", "farm,price"})
    @DisplayName("walks the rows sharing a decimal a float cannot hold")
    void walksOnADecimalReadAsAFloat(String sort) {
        persist(lot("Finca", 1_234_567), lot("Hacienda", 1_234_567), lot("Finca", 1_234_567), lot("Estate", 9), lot("Finca", 1_234_567), lot("Estate", 9_876_543));
        addCents();

        runInTransaction(entityManager -> assertWalked(entityManager, LotEntity.class, Sort.parse(sort)));
    }

    @ParameterizedTest(name = "ordered by {0}")
    @ValueSource(strings = {"moisture", "-moisture"})
    @DisplayName("walks the rows sharing a real number, which PostgreSQL gives in another form once a statement ran five times")
    void walksOnARealReadAsADouble(String sort) {
        persist(Stream.generate(() -> lot("Finca", 1)).limit(8).peek(lot -> lot.setMoisture(11.3)).toArray());

        runInTransaction(entityManager -> assertWalked(entityManager, LotEntity.class, Sort.parse(sort)));
    }

    @ParameterizedTest(name = "ordered by {0}")
    @ValueSource(strings = {"lot.price", "-lot.price", "lot.price,-id.taster"})
    @DisplayName("walks the rows of a composite identifier sharing such a key behind an association")
    void walksOnAKeyBehindAnAssociation(String sort) {
        LotEntity lot = lot("Finca", 1_234_567);
        LotEntity cheaper = lot("Estate", 9);
        persist(lot, cheaper, sample("Ada", 1, lot), sample("Ada", 2, lot), sample("Grace", 1, lot), sample("Grace", 2, cheaper), sample("Grace", 3, lot));
        addCents();

        runInTransaction(entityManager -> assertWalked(entityManager, SampleEntity.class, Sort.parse(sort)));
    }

    @ParameterizedTest(name = "ordered by {0}")
    @ValueSource(strings = {"farm", "-farm", "kilograms,farm"})
    @DisplayName("walks an identifier spread over several attributes")
    void walksOnAnIdentifierClass(String sort) {
        persist(Stream.of("Annex", "co-op", "coat", "coop")
                .flatMap(farm -> Stream.of(harvest(new HarvestId(farm, 1, 2024)), harvest(new HarvestId(farm, 2, 2024))))
                .toArray());

        runInTransaction(entityManager -> assertWalked(entityManager, HarvestEntity.class, Sort.parse(sort)));
    }

    @ParameterizedTest(name = "ordered by {0}")
    @ValueSource(strings = {"farm", "-farm"})
    @DisplayName("walks names the database orders by other rules than it compares them to a parameter")
    void walksOnNames(String sort) {
        // Unicode rules ignore a hyphen or an apostrophe at first, those of a varchar column of SQL Server do not
        persist(Stream.of("co-op", "coat", "coop", "Coop", "O'Brien", "Obama", "Anne-Marie", "Annemarie", "Annex", "Élodie", "eva", "Zoë")
                .map(farm -> lot(farm, 1))
                .toArray());

        runInTransaction(entityManager -> assertWalked(entityManager, LotEntity.class, Sort.parse(sort)));
    }

    @ParameterizedTest(name = "ordered by {0}")
    @ValueSource(strings = {"altitude", "-altitude"})
    @DisplayName("walks integers kept in a text, whose sign the database may order by other rules than it compares it to a parameter")
    void walksOnIntegersKeptInAText(String sort) {
        persist(IntStream.of(-100, -10, -5, 0, 5, 9, 10, 100)
                .mapToObj(altitude -> {
                    LotEntity lot = lot("Finca", 1);
                    lot.setAltitude(altitude);
                    return lot;
                })
                .toArray());

        runInTransaction(entityManager -> assertWalked(entityManager, LotEntity.class, Sort.parse(sort)));
    }

    @ParameterizedTest(name = "ordered by {0}")
    @ValueSource(strings = {"roastedAt", "-roastedAt", "roastedAt,-farm"})
    @DisplayName("walks a time kept along with its offset, in two columns that not every database compares with a subquery")
    void walksOnATimeWithItsOffset(String sort) {
        OffsetDateTime midnight = OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, UTC);
        persist(Stream.of(midnight, midnight.plusHours(1), midnight.withOffsetSameInstant(ofHours(-5)), midnight, midnight.minusHours(1), midnight.withOffsetSameInstant(ofHours(2)))
                .map(roastedAt -> {
                    LotEntity lot = lot("Finca", 1);
                    lot.setRoastedAt(roastedAt);
                    return lot;
                })
                .toArray());

        runInTransaction(entityManager -> assertWalked(entityManager, LotEntity.class, Sort.parse(sort)));
    }

    @ParameterizedTest(name = "before statement {0}: {1}")
    @CsvSource({
            "1, delete from Lot where farm = 'Bella'",
            "2, delete from Lot where farm = 'Bella'",
            "1, update Lot set farm = 'Zorro' where farm = 'Bella'",
            "2, update Lot set farm = 'Zorro' where farm = 'Bella'"})
    @DisplayName("goes on from the token once the row it was issued for is deleted or changed, even while the page is read")
    void goesOnFromTheToken(int statement, String change) {
        persist(lot("Annex", 1), lot("Bella", 1), lot("Carmen", 1), lot("Delta", 1), lot("Estate", 1));
        Sort sort = Sort.parse("farm");
        String token = inTransaction(entityManager -> page(entityManager, LotEntity.class, null, 2, sort)).next();
        AtomicInteger sent = new AtomicInteger();
        UnaryOperator<String> inspector = sql -> {
            if (sent.incrementAndGet() == statement) {
                runInTransaction(entityManager -> entityManager.createStatement(change).execute());
            }
            return sql;
        };

        try (Session session = sessionFactory.withOptions().statementInspector(inspector).openSession()) {
            CursorResult<LotEntity> second = session.fromTransaction(transaction -> page(session, LotEntity.class, token, 2, sort));
            assertThat(second.items()).extracting(LotEntity::getFarm).containsExactly("Carmen", "Delta");
        }
    }

    @ParameterizedTest(name = "{1} for a page ordered by {0}")
    @CsvSource({"id, 1", "bags, 1", "organic, 1", "reference, 1", "roastedAt, 1", "farm, 2", "price, 2", "shippedAt, 2", "washed, 2", "altitude, 2"})
    @DisplayName("reads the row a page starts after for a key that may not read back as it is stored, and for no other")
    void readsTheBoundaryRowWhenNeeded(String property, int expected) {
        persist(lot("Finca", 1), lot("Finca", 1));
        Sort sort = Sort.parse(property);

        runInTransaction(entityManager -> {
            CursorResult<LotEntity> first = page(entityManager, LotEntity.class, null, 1, sort);
            recordStatements();

            assertThat(page(entityManager, LotEntity.class, first.next(), 1, sort).items()).hasSize(1);
            // Oracle is also asked for the order of the texts
            assertThat(statements()).filteredOn(statement -> statement.contains("from lot")).hasSize(expected);
        });
    }

    @ParameterizedTest(name = "with {0} lots")
    @ValueSource(ints = {0, 1, 3})
    @DisplayName("refuses a type no token carries before a single row is read, however few there are")
    void refusesATypeNoTokenCarries(int lots) {
        persist(Stream.generate(() -> lot("Finca", 1)).limit(lots).toArray());

        runInTransaction(entityManager -> {
            recordStatements();
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> page(entityManager, LotEntity.class, null, 2, Sort.parse("harvestedIn")))
                    .withMessage("Cannot build a cursor on property harvestedIn: java.time.YearMonth is not a supported cursor key type");
            assertThat(statements()).isEmpty();
        });
    }

    @Test
    @DisplayName("walks a type only the codec of the repository carries")
    void walksOnATypeOfTheRepository() {
        persist(Stream.of(3, 1, 2, 1)
                .map(month -> {
                    LotEntity lot = lot("Finca", 1);
                    lot.setHarvestedIn(YearMonth.of(2024, month));
                    return lot;
                })
                .toArray());

        runInTransaction(entityManager -> assertThat(walkOnAnyType(entityManager, LotEntity.class, "harvestedIn"))
                .extracting(lot -> lot.getHarvestedIn().getMonthValue())
                .containsExactly(1, 1, 2, 3));
    }

    @Test
    @DisplayName("refuses a key that is not comparable on the first page, rather than once the second one seeks from it")
    void refusesAKeyThatIsNotComparable() {
        LotEntity lot = lot("Finca", 1);
        persist(lot, sample("Ada", 1, lot), sample("Ada", 2, lot));

        runInTransaction(entityManager -> assertThatIllegalArgumentException()
                .isThrownBy(() -> walkOnAnyType(entityManager, SampleEntity.class, "lot"))
                .withMessageContaining("Cannot build a cursor on property lot")
                .withMessageContaining("is not comparable"));
    }

    /**
     * Walks an ordering one row at a time in a repository whose codec carries keys of any type, bounded by more rows than
     * any test stores, so that a walk that never ends fails the test rather than hangs it.
     */
    private static <E> List<E> walkOnAnyType(EntityManager entityManager, Class<E> type, String sort) {
        Map<String, Object> keys = new HashMap<>();
        CursorKeyCodec codec = new CursorKeyCodec() {

            @Override
            public String format(String property, @Nullable Object value) {
                String key = property + keys.size();
                keys.put(key, value);
                return key;
            }

            @Override
            public <Y> Y parse(String value, Class<Y> type) {
                return type.cast(keys.get(value));
            }

        };
        RepositoryContext<E> context = new TestContext<>(entityManager, (builder, root) -> List.of(), Map.of(), CursorCodec.DEFAULT, codec);
        return Cursors.stream(cursor -> EntityQueries.of(type).scroll(context, null, null, cursor), Sort.parse(sort), 1).limit(9).toList();
    }

    @Test
    @DisplayName("walks a datetime column, whose fractions of a second SQL Server compares to more digits than it returns")
    @EnabledIfSystemProperty(named = "database", matches = "sqlserver")
    void walksOnADatetime() {
        runInTransaction(entityManager -> entityManager.createNativeStatement("alter table lot alter column shippedAt datetime not null").execute());
        persist(Stream.of(3, 3, 7, 7, 7, 10, 13)
                .map(milliseconds -> {
                    LotEntity lot = lot("Finca", 1);
                    lot.setShippedAt(LocalDateTime.of(2024, 1, 1, 0, 0, 0, milliseconds * 1_000_000));
                    return lot;
                })
                .toArray());

        runInTransaction(entityManager -> {
            assertWalked(entityManager, LotEntity.class, Sort.parse("shippedAt"));
            assertWalked(entityManager, LotEntity.class, Sort.parse("-shippedAt"));
        });
    }

    /**
     * Runs an action in a session of Oracle ordering the texts by the rules of a language, as its driver sets one up for
     * a JVM speaking it.
     */
    private void inTheOrderOf(String language, Consumer<EntityManager> action) {
        runInTransaction(entityManager -> {
            String initial = entityManager.createNativeQuery("select sys_context('USERENV', 'NLS_SORT') from dual", String.class).getSingleResult();
            entityManager.createNativeStatement("alter session set nls_sort = " + language).execute();
            try {
                action.accept(entityManager);
            } finally {
                // The connection goes back to its pool with whatever it is left with
                entityManager.createNativeStatement("alter session set nls_sort = " + initial).execute();
            }
        });
    }

    @ParameterizedTest(name = "in {0}")
    @ValueSource(strings = {"german", "binary_ci"})
    @DisplayName("walks names in the order of a language, by which Oracle does not compare them")
    @EnabledIfSystemProperty(named = "database", matches = "oracle")
    void walksInTheOrderOfALanguage(String language) {
        persist(Stream.of("co-op", "coat", "coop", "Coop", "von Arx", "Zbinden", "Élodie", "eva", "Eva")
                .map(farm -> lot(farm, 1))
                .toArray());

        inTheOrderOf(language, entityManager -> {
            assertWalked(entityManager, LotEntity.class, Sort.parse("farm"));
            assertWalked(entityManager, LotEntity.class, Sort.parse("-farm"));
        });
    }

    @ParameterizedTest(name = "in {0}")
    @ValueSource(strings = {"german", "binary_ci"})
    @DisplayName("goes on from the token in the order of a language too")
    @EnabledIfSystemProperty(named = "database", matches = "oracle")
    void goesOnFromTheTokenInTheOrderOfALanguage(String language) {
        persist(lot("alpha", 1), lot("Bella", 1), lot("carmen", 1), lot("Delta", 1));
        Sort sort = Sort.parse("farm");

        inTheOrderOf(language, entityManager -> {
            CursorResult<LotEntity> first = page(entityManager, LotEntity.class, null, 2, sort);
            entityManager.remove(first.items().getLast());

            assertThat(page(entityManager, LotEntity.class, first.next(), 2, sort).items())
                    .extracting(LotEntity::getFarm)
                    .containsExactly("carmen", "Delta");
        });
    }

}
