# Light JPA Repository

![Quality Gate](https://github.com/chavaillaz/light-jpa-repository/actions/workflows/code-quality.yml/badge.svg)
![Dependency Check](https://github.com/chavaillaz/light-jpa-repository/actions/workflows/dependency-check.yml/badge.svg)
[![Maven Central](https://maven-badges.sml.io/sonatype-central/com.chavaillaz/light-jpa-repository/badge.svg?subject=Maven%20Central&color=blue)](https://maven-badges.sml.io/sonatype-central/com.chavaillaz/light-jpa-repository)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)

Library to help implementing JPA based (Java Persistence API) repositories.

It gives you a `Repository` base implementation covering the usual CRUD operations, offset and cursor (keyset)
pagination, sorting and type-safe filtering with the Hibernate `Restriction` API — without generating queries for
you like a heavier framework such as Spring Data would. You stay in control of every custom query you write.

Dynamic filtering exposed to the API consumers as [RSQL](https://github.com/jirutka/rsql-parser) query strings is
not part of this library: it is an optional extension, built on the very same collaborators, provided by the
sibling [rsql-jpa-repository](https://github.com/chavaillaz/rsql-jpa-repository).

## Requirements

- **Java 21** or later
- **Jakarta Persistence 4.0**
- **Hibernate ORM 8.0.0.CR2** or a later 8.x as the provider, such as the one Quarkus 4.0.2 brings

Hibernate is not interchangeable here: the library builds its queries with the `Restriction` and
`SelectionSpecification` APIs and reads the Hibernate query tree to detect the joins that would duplicate an
entity, so another JPA provider is not supported.

## Installation

The dependency is available in maven central (see badge for version):

```xml
<dependency>
    <groupId>com.chavaillaz</groupId>
    <artifactId>light-jpa-repository</artifactId>
</dependency>
```

Hibernate itself is a `provided` dependency, so that the library does not force a specific version on your project:
add `hibernate-core` alongside it. Type-safe filtering with `Restriction` and the metamodel-typed `SortCriterion`
factories rely on the JPA static metamodel, so also add the `hibernate-processor` annotation processor:

```xml
<dependency>
    <groupId>org.hibernate.orm</groupId>
    <artifactId>hibernate-core</artifactId>
    <version>${hibernate.version}</version>
</dependency>

<dependency>
    <groupId>org.hibernate.orm</groupId>
    <artifactId>hibernate-processor</artifactId>
    <version>${hibernate.version}</version>
    <scope>provided</scope>
</dependency>
```

```xml
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-compiler-plugin</artifactId>
    <configuration>
        <annotationProcessorPaths>
            <path>
                <groupId>org.hibernate.orm</groupId>
                <artifactId>hibernate-processor</artifactId>
                <version>${hibernate.version}</version>
            </path>
        </annotationProcessorPaths>
    </configuration>
</plugin>
```

An application on the module path requires `com.chavaillaz.jakarta.persistence` and, outside a container, also has to
bring `jakarta.cdi:jakarta.cdi-api`: it does not start without this API and the Jakarta Interceptors coming with it,
which the module of Jakarta Transactions requires.

### Snapshots

Every push to `master` passing the code quality checks publishes its snapshot, under the version of its POM, to
[GitHub Packages](https://github.com/chavaillaz/light-jpa-repository/packages), for an application to try a
change before its release. Maven downloads the latest build of that version once it looks for a newer one: once a
day, or at every build run with `-U`. GitHub asks for a token to download from it, even for a public package: a
personal access token (classic) with the `read:packages` scope, which goes in the settings of Maven
(`~/.m2/settings.xml`) under the identifier of the repository the application declares:

```xml
<repository>
    <id>github-light-jpa-repository</id>
    <url>https://maven.pkg.github.com/chavaillaz/light-jpa-repository</url>
    <releases>
        <enabled>false</enabled>
    </releases>
</repository>
```

```xml
<server>
    <id>github-light-jpa-repository</id>
    <username>YOUR_GITHUB_USERNAME</username>
    <password>YOUR_TOKEN</password>
</server>
```

## Usage

The library's goal is to provide the following essential methods for your repositories (`Repository` interface):

- **`findAll`**: Retrieves the entities of the repository, with no, offset or cursor pagination.
- **`getById`** and **`findById`**: Fetches an entity by its identifier.
- **`count`**: Counts the entities of the repository.
- **`lock`**: Applies a pessimistic lock to an entity, returning the managed copy of it, refreshed.
- **`refresh`**: Reloads the state of a managed entity from the database, discarding local changes.
- **`getReference`**: Retrieves a reference to an entity, with its state lazily fetched.
- **`save`**: Persists a new entity or merges an existing one.
- **`delete`**, **`deleteById`** and **`deleteAllById`**: Removes an entity.

To use the library, ensure that your entities implement the `Identifiable` interface to enable retrieval of their
primary key. Next, define an interface that extends the `Repository` interface and add any custom methods needed for
your entity management. Then, create an implementation of this interface that extends the `AbstractRepository` class
and provides implementations for your custom methods.

Once the repository is implemented, it's ready for use. If you're working in a CDI environment, you can annotate the
repository with `@JpaRepository` and `@ApplicationScoped` to enable automatic injection into your services.

## Example

Taking the example of a coffee entity, implementing the `Identifiable` interface:

```java
@Entity
@Table(name = "coffee")
public class CoffeeEntity implements Identifiable<Long> {

    @Id
    @GeneratedValue(strategy = IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String origin;

    @Enumerated(STRING)
    @Column(nullable = false)
    private Roast roast;

    @Column(nullable = false)
    private int strength;

    @Column(nullable = false)
    private BigDecimal price;

    @ManyToOne(fetch = LAZY)
    @JoinColumn(name = "roaster_id")
    private RoasterEntity roaster;

    // Getters, setters, ...
}
```

We can now create the repository interface, with, for example, a few custom methods:

```java
public interface CoffeeRepository extends Repository<CoffeeEntity, Long> {

    List<CoffeeEntity> findByOrigin(String origin);

    Optional<CoffeeEntity> findStrongest();

    CursorResult<CoffeeEntity> scrollByRoast(Roast roast, Cursor cursor);

}
```

Next, implement the repository by extending the `AbstractRepository` class. Its `protected` helpers (`search`,
`first`, `scroll`, `count`, ...) are what a custom method is written with:

```java
@Transactional
@JpaRepository
@ApplicationScoped
public class CoffeeRepositoryJpa extends AbstractRepository<CoffeeEntity, Long> implements CoffeeRepository {

    @Inject
    public CoffeeRepositoryJpa(EntityManager entityManager) {
        super(entityManager, CoffeeEntity.class);
    }

    @Override
    public List<CoffeeEntity> findByOrigin(String origin) {
        return search(Restriction.equal(CoffeeEntity_.origin, origin));
    }

    @Override
    public Optional<CoffeeEntity> findStrongest() {
        return first(null, null, Sort.of(SortCriterion.desc(CoffeeEntity_.strength)));
    }

    @Override
    public CursorResult<CoffeeEntity> scrollByRoast(Roast roast, Cursor cursor) {
        return scroll(Restriction.equal(CoffeeEntity_.roast, roast), cursor);
    }

}
```

Now you can inject the repository into your services:

```java
@ApplicationScoped
public class CoffeeService {

    @Inject
    @JpaRepository
    private CoffeeRepository coffeeRepository;

    public List<CoffeeEntity> findAll() {
        return coffeeRepository.findAll();
    }

    public List<CoffeeEntity> findFromEthiopia() {
        return coffeeRepository.findByOrigin("Ethiopia");
    }

}
```

If you're using Lombok, you can combine the service and repository, providing repository methods directly when
interacting with the service:

```java
@ApplicationScoped
public class CoffeeService implements CoffeeRepository {

    @Inject
    @Delegate
    @JpaRepository
    private CoffeeRepository coffeeRepository;

    public List<CoffeeEntity> findFromEthiopia() {
        return findByOrigin("Ethiopia");
    }

}
```

Note that this example, extended with a roaster and tasting notes, can be found in the library's tests.

With `@Transactional` on the repository, as above, each call to it runs in a transaction of its own unless its caller
already started one: a method whose calls belong together has to be `@Transactional` itself. Without CDI, begin and
commit the transaction yourself: outside one, `save` stores nothing and raises no error.

## Sorting

A `Sort` is an ordered list of `SortCriterion`, each made of a property name and a direction. It is built from a
comma separated string, a property being prefixed with `-` for a descending order:

```java
Sort sort = Sort.parse("-price,name");
```

The identifier of the entity is always appended by the repository, so that the ordering stays unique and the
pagination therefore stable, whatever is requested. By default, every attribute of the entity can be sorted on;
override `searchableProperties()` in your repository to restrict which properties the API consumers may reach and to
decouple their public naming from the entity one — an extension built on top, such as the RSQL filtering of
[rsql-jpa-repository](https://github.com/chavaillaz/rsql-jpa-repository), shares this very same map — and
`getDefaultOrders()` to change the ordering applied when none is requested:

```java
@Override
protected Map<String, String> searchableProperties() {
    return Map.of(
            "name", "name",
            "strength", "strength",
            "price", "price",
            "roaster", "roaster.name");
}

@Override
protected List<Order> getDefaultOrders(CriteriaBuilder criteriaBuilder, Root<CoffeeEntity> root) {
    return List.of(criteriaBuilder.asc(root.get(CoffeeEntity_.name)));
}
```

A `SortCriterion` built from a hardcoded property name in your own repository code, such as in `findStrongest()`
above, can instead be built from the JPA static metamodel, so that renaming the attribute fails the build instead of
silently misbehaving at runtime:

```java
Sort.of(SortCriterion.desc(CoffeeEntity_.strength));
Sort.of(SortCriterion.asc(CoffeeEntity_.roaster, RoasterEntity_.name)); // a nested property
```

This overload needs the given attribute to already be initialized: a JPA provider only populates a generated static
metamodel field the first time it bootstraps a persistence unit mapping the owning entity, so call it from code that
runs after that bootstrap — a repository method, not a static initializer.

It also keeps working when `searchableProperties()` restricts the entity: the resolved path is accepted as long as
it is the target of some declared property, under whatever public alias — `roaster.name` above is accepted because
`roaster` maps to it, not because it is spelled out. A metamodel path that is the target of no declared property is
still rejected, exactly as its public name would be, and one spelled like a declared property designates that property:
had `name` been mapped to `roaster.name`, `SortCriterion.asc(CoffeeEntity_.name)` would sort on the name of the roaster.

Sorting on a nested property navigates the association with a left join, reused across the criteria reaching the
same association: an entity whose association on the path is `null`, such as a coffee with no roaster, is still
returned and still counted, the database placing it first or last depending on its own null ordering. Cursor
pagination is stricter, as it always is: a `null` key has no position to seek from, so an ordering key the mapping
declares nullable — an optional column, or an optional association anywhere along a nested path — is rejected
before the first page is read.

That check is against the mapping and not against the rows, because the symptom is not: a seek compares a key
against the boundary one, and a comparison against `null` is never true, so no row carrying a `null` key survives
it. Where those rows sit is up to the database, and it decides what you see — H2, MySQL and SQL Server sort them first
in an ascending order and last in a descending one, PostgreSQL and Oracle the other way round. Sorted first, the very
first page lands on one and the token issued for it is refused; sorted last, the walk simply ends on the last non-null
key and drops the rest without a word. Declare the column `nullable = false`, again in an `@AttributeOverride` renaming
it, which makes it nullable otherwise, or order on something else.

The `getDefaultOrders()` hook is given the raw `CriteriaBuilder` and `Root`, so a default ordering on a nested
property is up to you: `root.get("roaster").get("name")` is an implicit *inner* join and drops the entities with no
roaster, `root.join("roaster", LEFT).get("name")` keeps them.

## Pagination

Two pagination styles are available, sharing the very same `Sort`. A size above 1,000 is lowered to it, and a cursor
given none returns 50. An unknown property, a malformed token or one issued for another ordering raises an
`IllegalArgumentException`, which an endpoint typically answers with a `400 Bad Request`.

### Offset pagination

A `Pageable` requests a page number and size; the corresponding `PaginationResult` carries the items of the page
together with the total number of items and pages:

```java
Pageable pageable = Pageable.of(0, 20, Sort.parse("-price"));
PaginationResult<CoffeeEntity> page = coffeeRepository.findAll(pageable);
```

`Pageable.UNPAGED` (or the `page`/`size` overloads with a `null`) returns every matching entity as a single page,
still following the requested ordering. A coordinate that cannot address a page — a missing one, a negative page
number or a non-positive size — is normalized to `Pageable.NO_PAGINATION`, so a repository never has to tell an
absent query parameter from an invalid one. For the endpoints that paginate by default, `orDefault(page, size)`
fills in both cases:

```java
Pageable pageable = Pageable.of(page, size, Sort.parse("-price")).orDefault(0, 20);
```

### Cursor (keyset) pagination

A `Cursor` requests a page by seeking to the ordering keys of the previous page's last row, instead of skipping the
preceding ones with an offset. It is the preferred style for the endpoints walking a large or a frequently updated
collection: unlike an offset, a keyset page stays stable when rows are inserted or deleted in between, and no total
count needs to be computed.

```java
CursorResult<CoffeeEntity> first = coffeeRepository.findAll(Cursor.first(20, Sort.parse("-price")));
CursorResult<CoffeeEntity> next = coffeeRepository.findAll(Cursor.of(first.next(), 20, Sort.parse("-price")));
```

The ordering keys travelling within a token are selected alongside the entity, so they are the values the database
ordered on and not what an accessor of the entity returns for them — the two are free to differ, and the seek
predicate would then compare terms the `ORDER BY` never used.

The `next` and `previous` tokens returned in a `CursorResult` are opaque: send them back as is to navigate, never
build or parse them yourself. A token is bound to the ordering it was issued for and is rejected if replayed on
another one. Every ordering key must be a non-nullable, non-collection attribute of a supported type (the primitive
wrapper types, `String`, `UUID`, `Date`, `BigDecimal` and `BigInteger`, enums, and from `java.time` `Instant`,
`LocalDate`, `LocalTime`, `LocalDateTime`, `OffsetTime`, `OffsetDateTime`, `ZonedDateTime`, `Year` and `Duration`),
which is checked against the mapping before the first page is read, however few rows there are, rather than discovered
halfway through a walk. An identifier made of several attributes counts as that many keys, an association it holds
being read as the identifier of its target, such as `roaster.id`.

#### What it asks of the database

A page is sought from the row its token was issued for, as the database stores it. The keys the token carries are a
copy, which does not always compare the way its column is ordered: a `Float` holds fewer digits than a decimal column,
a `LocalDateTime` is read an hour late when the clocks of the JVM skip its hour in spring, and SQL Server compares a
`datetime` with more digits than it returns, and a `varchar` by the rules of the Unicode parameter it is sent. Reading
that row takes one more query per page, which an ordering made of integers, booleans and UUIDs only does without. Three
things are worth knowing:

- An index on the ordering keys followed by the identifier, each in the direction of the ordering, spares each page from
  reading the whole table. On SQL Server, a `String` identifier in a `varchar` column is itself only found through its
  index, as by `findById`, with `sendStringParametersAsUnicode=false` in the JDBC URL.
- Once that row is deleted, or one of its keys changed, the walk goes on from the copy, as it does when the identifier
  itself does not read back as it is stored. A key spread over several columns, such as a time stored along with its
  offset, is always compared with it. Over a column whose values do not compare like their copy, such as those above,
  the walk may then miss rows, return some of them again, or fail. `hibernate.type.java_time_use_direct_jdbc=true`
  settles it for a `LocalDateTime`, which is then read as it is stored.
- Oracle orders a text by the rules of a language, the one of the locale of the JVM unless a connection sets another
  `NLS_SORT`, which a walk reads before each page and follows. It has to be the same on every connection, and to tell
  the text identifiers apart, which a sort ignoring case or accents may not. No ordinary index serves it either:
  `alter session set nls_sort = binary` on each connection settles it all.

#### Carrying an unsupported key type

Override `cursorKeyCodec()` to teach a repository a key type that list does not cover — a custom identifier, a
value behind an attribute converter, or a precision the default representation drops — delegating to
`CursorKeyCodec.DEFAULT` for every other type:

```java
@Override
protected CursorKeyCodec cursorKeyCodec() {
    return new CursorKeyCodec() {

        @Override
        public String format(String property, Object value) {
            return value instanceof YearMonth month
                    ? month.toString()
                    : CursorKeyCodec.DEFAULT.format(property, value);
        }

        @Override
        public <Y> Y parse(String value, Class<Y> type) {
            return type == YearMonth.class
                    ? type.cast(YearMonth.parse(value))
                    : CursorKeyCodec.DEFAULT.parse(value, type);
        }

    };
}
```

What `format` writes, `parse` must read back as the very same value: a key that does not round-trip would make the
seek start from somewhere other than the boundary row once that row is deleted or changed, or at once when the key is
part of the identifier. A page bringing the boundary row back is refused rather than walked forever.

The type must be `Comparable`. Your codec alone knows what it carries, so ordering on a type it refuses only fails once a
page is followed by another, and not before the first one is read.

#### Signing or encrypting the tokens

`cursorKeyCodec()` handles one key; `cursorCodec()` handles the whole position. Override it to sign or encrypt the
tokens when the ordering keys must not leak to the API consumers, or when forged positions have to be rejected —
the default `Base64CursorCodec` is opaque, but it is not tamper-proof, and the ordering fingerprint a token carries
only guards against an accidental replay on another ordering, never against a deliberate one.

### Walking every entity

`streamAll()` drives the cursor pagination for you, returning a lazy `Stream` fetching a page at a time instead of
loading everything at once:

```java
coffeeRepository.streamAll(Sort.parse("name"), 100).forEach(this::process);
```

A short-circuiting operation such as `limit` or `findFirst` only fetches the pages it actually needs. The stream must
be consumed within the very same transaction it was obtained from — like `TypedQuery#getResultStream()`, it keeps
querying the persistence context as it is pulled from, so collect it eagerly (`toList()`) before returning it out of a
transactional method.

Order on keys that the changes you make along the way leave alone: an entity moved ahead of the walk is walked again,
and a walk ordered on the date of a last modification, which its own changes update, may never end.

Only the fetching is lazy, not the retention: every entity walked stays managed until the transaction ends, so
walking a whole large table still grows the heap the way loading it at once would. When the point is to avoid
holding the rows in memory, walk the table with a stateless session, or flush and clear the persistence context at the
end of each page. Cleared within a page, it would detach the entities still to come and silently lose the changes made
to them, so let a single constant, at most `Cursor.MAX_SIZE`, give the size of the pages and the moment to clear:

```java
Iterable<CoffeeEntity> coffees = coffeeRepository.streamAll(Sort.NONE, PAGE_SIZE)::iterator;
int walked = 0;
for (CoffeeEntity coffee : coffees) {
    process(coffee);
    if (++walked % PAGE_SIZE == 0) {
        entityManager.flush();
        entityManager.clear();
    }
}
```

Each page also looks for changes in every entity held, so that small pages make a long walk slow: give a large page size
or none, in which case the pages of 50 entities a walk starts with turn into pages of 1,000 once it holds 5,000.

Inside a repository, `stream` is the filtered counterpart, walking only the entities matching a restriction or a
criteria, with the very same laziness and the very same constraints:

```java
public Stream<CoffeeEntity> streamFromOrigin(String origin, Sort sort, int pageSize) {
    return stream(Restriction.equal(CoffeeEntity_.origin, origin), sort, pageSize);
}
```

## Filtering

A `Restriction`, from `org.hibernate.query.restriction`, is checked at compile time against the JPA static
metamodel:

```java
search(Restriction.equal(CoffeeEntity_.origin, origin));
search(Restriction.greaterThan(CoffeeEntity_.strength, strength), pageable);
```

Combine several restrictions with `Criteria.anyOf` or `Criteria.allOf`:

```java
search(Criteria.anyOf(
        Criteria.of(Restriction.equal(CoffeeEntity_.roast, roast)),
        Criteria.of(Restriction.greaterThan(CoffeeEntity_.strength, strength))));
```

A `Criteria` also expresses what a `Restriction` cannot, such as a correlated subquery:

```java
public static Criteria<CoffeeEntity> tasting(String flavour) {
    return Criteria.exists(TastingNoteEntity.class, TastingNoteEntity_.COFFEE,
            (builder, note) -> builder.equal(builder.lower(note.get(TastingNoteEntity_.flavour)), flavour.toLowerCase()));
}
```

One with nothing to filter on returns `builder.conjunction()`: `null` is refused, since a `deleteAll` ignoring it
would delete every entity.

A restriction or a criteria joining a to-many association would return an entity as many times as it has matching
children. The repository moves such predicates into a correlated `exists` subquery rather than deduplicating the
rows with a `distinct`: the row is never duplicated in the first place, so the count matches the results, the
pagination cannot lose a row to a duplicated one, and the ordering stays free to reach a joined attribute — which
a `select distinct` is not, an `order by` on an expression outside its select list being rejected by H2, PostgreSQL,
Oracle and SQL Server, and by MySQL unless its `ONLY_FULL_GROUP_BY` mode is turned off.

A criteria may fetch what its caller reads next, as `root.fetch(CoffeeEntity_.notes, JoinType.LEFT)` does. A page
then selects its entities without the fetched collection, whose rows it would otherwise limit instead of them, and
loads the collection of the entities it returns with a second query. So do a cursor page, a stream and `first`.

For dynamic filtering exposed to the API consumers as query strings, such as `origin==Ethiopia;strength=gt=5`, see
the [rsql-jpa-repository](https://github.com/chavaillaz/rsql-jpa-repository) extension, built on the very same
`searchableProperties()` and ordering rules.

## Existence and bulk operations

`exists` answers whether anything matches without hydrating an entity: the database stops at the first row and
only a literal is selected, so it beats both `count(...) > 0` and `first(...).isPresent()`:

```java
protected boolean existsFromOrigin(String origin) {
    return exists(Restriction.equal(CoffeeEntity_.origin, origin));
}
```

`deleteAll(restriction)` deletes every matching entity in a single statement, and returns how many were deleted.
Being a bulk deletion, it is performed by the database and therefore does **not** cascade, does not honour
`orphanRemoval`, does not run the `@PreRemove` callbacks and leaves the already loaded entities in the persistence
context. Use `deleteAll(entities)` or `deleteAllById(ids)` when any of that matters — both load the entities first
and delete them one by one, exactly as `delete` does. A bulk deletion also has no `from` clause to join, so
restrict on the attributes of the entity itself, or use a subquery. To restrict on the attributes of a subtype, delete
with the repository of that subtype: Hibernate ORM can fail on a criteria treating the entity as one, or find fewer
entities than a search. It loads nothing, so that a criteria fetching anything is refused.

**Never restrict a bulk deletion by a collection held in a table of its own**, be it an element collection or an
association with a join table. Hibernate ORM empties these tables for the matching entities first, and then finds none
of them to delete: they stay, but what their collections held is lost. Load them for `deleteAll(entities)` instead.

`saveAllInBatches(entities)` is for the bulk loads a plain `saveAll` cannot hold in memory: it flushes the persistence
context and detaches the saved entities every `batchSize` entities (defaulting to 50, or pass an explicit
`saveAllInBatches(entities, batchSize)`), which keeps both the memory and the dirty checking bounded, and lets
`hibernate.jdbc.batch_size` group the statements, save the inserts of an entity whose identifier an identity column
generates, which Hibernate sends one at a time to read that identifier back. The entities you already hold stay
managed, unless a saved entity is a detached copy of one of them or reaches one through a detach cascade; an entity
the saved ones reference without cascading stays managed as well, so a load referencing a distinct entity per row
still accumulates them. An association to an entity that several of the saved ones share, such as the roaster of the
coffees, may cascade `PERSIST` and `MERGE`, but not `DETACH`, which `CascadeType.ALL` includes: the roaster would leave
the persistence context with the first batch, and fail to be persisted again with the next one. Nor may an entity that
stays managed, such as that roaster, hold the saved coffees in an association cascading `PERSIST`: the next flush, or
the commit, would find them detached and fail the same way.

`saveStreamInBatches(stream, batchSize)` saves a `Stream` the same way, reading a batch at a time, when the entities do
not fit in memory together, such as the lines of a file. An entity whose identifier the application gives is merged,
which reads its row first, one query per entity, unless a `@Version` of a wrapper type, such as `Long`, tells by its
`null` that the entity is new.

## Locking

`lock` refreshes an entity under a pessimistic write lock, so that any concurrent change is taken into account, and
returns it. Given a detached entity, it locks, refreshes and returns the managed copy of it, and leaves the given
instance as it is: go on with the returned one. Pass a `LockModeType` to hold another lock:

```java
CoffeeEntity locked = coffeeRepository.lock(coffee);
CoffeeEntity shared = coffeeRepository.lock(coffee, LockModeType.PESSIMISTIC_READ);
```

A row can also be locked as it is read, which is what a read-modify-write needs:

```java
CoffeeEntity coffee = coffeeRepository.getById(id, LockModeType.PESSIMISTIC_WRITE);
```

Beware that a lock taken at read time only guarantees the freshness of the state when the entity is not already
managed: when it is, the provider locks the row but keeps the copy it already holds, which may predate a change
another transaction has since committed. That is exactly what `lock` refreshes for.

Inside a repository, `first` takes a lock mode too, which is how the next row to process is claimed — the ordering
makes the choice deterministic, and the lock stops a concurrent transaction from claiming the very same row:

```java
protected Optional<CoffeeEntity> claimStrongest(int strength) {
    return first(Restriction.greaterThan(CoffeeEntity_.strength, strength), null,
            Sort.of(SortCriterion.desc(CoffeeEntity_.strength)), LockModeType.PESSIMISTIC_WRITE);
}
```

A lock lasts until the transaction ends, so claim the entity and change it in one `@Transactional` method of the
caller: called without a transaction, the repository commits its own on return, and another worker claims the same
row. Workers claiming at the same time select the same first row, so that each waits for the transaction holding it,
for as long as the lock timeout of the session allows. When the processing takes long, mark the entity as taken and
commit, then process it in another transaction, or the workers run one after the other.

On PostgreSQL, a session whose `jakarta.persistence.lock.timeout` is `-2` skips the locked rows, so that each worker
takes the next free one instead of waiting. That is for an entity held in one table, associated with none having a
`@SQLRestriction`, and ordered and filtered on its own attributes or filtered through a subquery: Hibernate ORM
refuses to skip the rows it locks with a statement of their own (see below). Other databases may lock every row they
sort, or limit the rows before they skip any, so that a worker finds none while another one holds the first. Keep
such a session to its claims: `lock`, or `findById` with a lock mode, takes the row another transaction holds for a
missing one there, and Hibernate ORM refuses it for some mappings.

Under `READ COMMITTED`, what a claim returns still matches once locked: an entity that no longer does, another
transaction having changed it while this one was waiting for its lock, is passed over for the next one, its row
staying locked until the transaction ends. A stricter isolation level may hide what changed in the other rows the
criteria read.

Claim before reading the entities in the same transaction: one it already holds is returned in the state it was read
with, an `OptimisticLockException` being thrown if it is versioned and was changed since. A claim that fails is to be
made again in another transaction: under a stricter isolation level, most databases refuse to lock a row changed since
the transaction started, and on PostgreSQL and Oracle an entity spread over several tables, associated with one having
a `@SQLRestriction`, or joined to another one by its ordering or its criteria, is locked by a statement of its own,
which throws an `OptimisticLockException` once its row was deleted.

## Contributing

A feature request or a bug report is welcome as an issue, and a change as a pull request from a fork.

The build needs **JDK 21 or later** and Maven 3.9 or later, and says so on an older one. Its tests run on H2 in
memory, and on PostgreSQL, SQL Server or Oracle once `-Ddatabase=postgresql`, `sqlserver` or `oracle` names one,
which [Testcontainers](https://java.testcontainers.org) then starts in a container, Docker running. Everything the
build checks runs with:

```shell
mvn verify
```

A change is ready once that passes, which takes:

- **Tests covering it.** They assert with [AssertJ](https://assertj.github.io/doc/), and each is named by a
  phrase saying what the library does, continuing the name of its class in the report (its `@DisplayName`). A
  test still running after a minute fails, rather than leaving the build hung on it.
- **Imports in order**, which Checkstyle verifies (see [checkstyle.xml](checkstyle.xml)): the static ones,
  then those of `java`, `javax` and `jakarta`, then those of third parties, then those of `com.chavaillaz`,
  each group sorted alphabetically and separated from the next by a blank line, with no star import and none
  left unused.
- **No compiler warning.** Every check of the compiler is on (`-Xlint:all`), and a warning fails the build,
  on JDK 21 as on any later one, whose compiler adds checks of its own.

Every pull request, and every push to `master`, is built that way on Java 21 and on every later long-term
support version, with the coverage of the tests measured, and failing once they cover less than 80% of the lines
or of the branches of the library: `mvn clean -Pcoverage verify` writes the same report to `target/site/jacoco`,
the `clean` keeping the data of an earlier build out of it. The [databases](.github/workflows/databases.yml)
workflow runs the tests on PostgreSQL, SQL Server and Oracle too, and on H2 with the earliest version of Hibernate ORM
the library requires.

### Releasing

A release is made by the maintainer, from a clean working tree of `master` as it is on GitHub, or of the branch
of an earlier version (such as `2.2.x`): `sh release.sh` asks for the version, offering the one the POM builds
and asking twice for any other, sets it in the POM, and pushes that commit as a tag of the same name. If
anything stops it before that push, the branch and the tags stay as they were. `master` moves to the next minor
version, such as `2.2.0-SNAPSHOT` after `2.1.0`, and the branch of an earlier version to the next patch, such as
`2.2.2-SNAPSHOT` after `2.2.1`, unless it builds a later one already, in a commit of its own to push before the
next release: Maven sorts the snapshot of a version before its release.
Publishing a GitHub release for that tag then starts the [workflow](.github/workflows/maven-publish.yml)
building, signing and publishing the artifacts to Maven Central, and publishing the JAR to GitHub Packages. The
same workflow publishes the snapshot of `master` to GitHub Packages once the code quality checks pass on a push,
and can be run by hand on a branch to publish the snapshot of that branch.

## License

This project is under Apache 2.0 License.
