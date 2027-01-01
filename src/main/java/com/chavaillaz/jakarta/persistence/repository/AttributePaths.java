package com.chavaillaz.jakarta.persistence.repository;

import static jakarta.persistence.criteria.JoinType.LEFT;

import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.hibernate.Hibernate;
import org.hibernate.metamodel.mapping.BasicValuedMapping;
import org.hibernate.metamodel.mapping.EntityAssociationMapping;
import org.hibernate.metamodel.mapping.ModelPart;
import org.hibernate.metamodel.mapping.ModelPartContainer;
import org.hibernate.metamodel.model.domain.EntityDomainType;
import org.hibernate.query.sqm.tree.spi.domain.SqmPath;
import org.hibernate.query.sqm.tree.spi.from.SqmFrom;
import org.hibernate.type.ConvertedBasicType;
import org.hibernate.type.SqlTypes;
import org.hibernate.type.descriptor.jdbc.JdbcType;
import org.jspecify.annotations.Nullable;

/**
 * Navigation of a dotted entity attribute path, such as {@code roaster.name}, either through the criteria API of
 * a query or reflectively on an entity instance.
 * <p>
 * Every ordering resolves its attributes here, that of an offset query as the {@link Keysets keyset} clauses of a
 * cursor one, so that a nested path is walked the same way whichever pagination asks for it.
 */
public final class AttributePaths {

    /**
     * Compiled form of the {@link SortCriterion#NESTING_SEPARATOR}, quoted since the dot is a regex metacharacter.
     */
    private static final Pattern NESTING_PATTERN = Pattern.compile(Pattern.quote(SortCriterion.NESTING_SEPARATOR));

    /**
     * Accessors of the entity attributes, resolved once per class and attribute, held in a {@link ClassValue}
     * rather than in a map keyed by the class, so that the cache cannot keep a class loader alive after a
     * redeployment.
     */
    private static final ClassValue<Map<String, AccessibleObject>> ACCESSORS = new ClassValue<>() {

        @Override
        protected Map<String, AccessibleObject> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }

    };

    private AttributePaths() {
        // This utility class should not be instantiated
    }

    /**
     * Resolves the path of an already validated entity attribute path, a nested one being expressed with the
     * {@link SortCriterion#NESTING_SEPARATOR}.
     * <p>
     * The type of the attribute is inferred from the call site, as {@link Path#get(String)} infers it, the path
     * being only known as a string; {@link EntityOrdering} validates it against the metamodel beforehand.
     *
     * @param <Y>      The type of the resolved attribute, inferred from the call site
     * @param from     The root or join to resolve the path against
     * @param property The entity attribute path, nested parts being separated by the nesting separator
     * @return The corresponding path
     */
    @SuppressWarnings("unchecked")
    public static <Y> Path<Y> path(From<?, ?> from, String property) {
        String[] attributes = split(property);

        Path<?> path = from;
        for (int index = 0; index < attributes.length; index++) {
            path = step(path, attributes, index);
        }
        return (Path<Y>) path;
    }

    /**
     * Resolves a single attribute of a nested path, navigating an intermediate association with a left join
     * rather than with the implicit inner join {@link Path#get(String)} produces.
     * <p>
     * An inner join drops the entities whose association is {@code null} from the results, while the count,
     * derived from the same query without its {@code order by} clause, still includes them. An intermediate
     * embeddable is joined as well, which costs no join in the emitted SQL, since only a {@link From} can be left
     * joined to reach an association behind it. So is the association a path ends with, unless its foreign key is all
     * Hibernate reads, see {@link #isRowRead(Path)}. A join the query already has is reused, see
     * {@link #reusedJoin(From, String)}, and a path to the identifier of an entity takes none, see
     * {@link #isIdentifier(Type, String[], int)}.
     *
     * @param parent     The path to resolve the attribute against
     * @param attributes The attributes of the whole path
     * @param index      The index of the attribute to resolve, navigated rather than read unless it is the last one
     * @return The corresponding path, a join for an intermediate association or embeddable, and for an association read
     * from its row
     * @throws IllegalArgumentException if the attribute does not exist on the parent path
     * @throws IllegalStateException    if the parent path is a basic attribute, which has nothing to dereference
     */
    static Path<?> step(Path<?> parent, String[] attributes, int index) {
        Path<?> path = parent.get(attributes[index]);

        // A plural attribute is left on its path for the callers to reject, a join on it duplicating the rows
        if (parent instanceof From<?, ?> owner
                && path.getModel() instanceof SingularAttribute<?, ?> singular
                && (index < attributes.length - 1 ? singular.isAssociation() || singular.getType() instanceof EmbeddableType<?> : isRowRead(path))
                && !(((SqmPath<?>) parent).getResolvedModel().getPathType() instanceof EntityType<?> entity && isIdentifier(entity, attributes, index))) {
            return reusedJoin(owner, attributes[index]);
        }
        return path;
    }

    /**
     * Checks that Hibernate reads the row an association leads to rather than its foreign key, which does not tell
     * whether the association has a value: it is mapped by the other side, or its row may be missing, softly deleted or
     * hidden by a restriction.
     *
     * @param path The path to the attribute
     * @return {@code true} if the attribute is such an association, {@code false} otherwise
     */
    private static boolean isRowRead(Path<?> path) {
        return mappingOf(path) instanceof EntityAssociationMapping association && !association.isFkOptimizationAllowed();
    }

    /**
     * Checks that the attributes left to resolve lead to a basic attribute of the identifier of an entity, whose table
     * holds it whatever is on the way: an association being part of an identifier is kept there as a foreign key, which is
     * the identifier of its target and is never {@code null}.
     *
     * @param type       The type owning the attributes left, the entity itself or what its identifier is nested over
     * @param attributes The attributes of the whole path
     * @param index      The index of the first attribute left
     * @return {@code true} if they lead to an attribute of the identifier, {@code false} otherwise
     */
    private static boolean isIdentifier(Type<?> type, String[] attributes, int index) {
        if (index == attributes.length) {
            return !(type instanceof ManagedType<?>);
        }
        return type instanceof ManagedType<?> owner
                && owner.getSingularAttributes().stream()
                        .filter(attribute -> attribute.isId() || owner instanceof EmbeddableType<?>)
                        .filter(attribute -> attribute.getName().equals(attributes[index]))
                        .anyMatch(attribute -> isIdentifier(attribute.getType(), attributes, index + 1));
    }

    /**
     * Splits an entity attribute path into its attributes.
     *
     * @param property The entity attribute path to split
     * @return The attributes it is made of, in order
     */
    static String[] split(String property) {
        return NESTING_PATTERN.split(property);
    }

    /**
     * Gets the Java type of the attribute a path reaches, which a cursor key is parsed back into.
     * <p>
     * {@link Path#getJavaType()} reports the erasure of an attribute a generic mapped superclass declares, such as
     * the {@code Object} of the identifier of a {@code BaseEntity<K>}, whereas a key has to be bound as the type
     * argument of the entity.
     *
     * @param <Y>  The type of the attribute
     * @param path The path to the attribute
     * @return The Java type of the attribute, a primitive one being reported as its wrapper
     */
    static <Y> Class<? extends Y> javaTypeOf(Path<Y> path) {
        return ((SqmPath<Y>) path).getResolvedModel().getExpressibleJavaType().getJavaTypeClass();
    }

    /**
     * Checks that the attribute a path reaches reads back as the very value the database stores and compares, which
     * only an integer, a boolean and a UUID do by nature: any other type may hold fewer digits than its column, or be
     * compared by other rules once it is sent as a parameter, and a converter turns it into whatever it likes.
     *
     * @param path The path to the attribute
     * @return {@code true} if the value read is the stored one, {@code false} if it may not be
     */
    static boolean isExact(Path<?> path) {
        if (!(mappingOf(path) instanceof BasicValuedMapping mapping) || mapping.getJdbcMapping() instanceof ConvertedBasicType<?>) {
            return false;
        }
        JdbcType column = mapping.getJdbcMapping().getJdbcType();
        return column.isInteger() || column.isBoolean() || column.getDefaultSqlTypeCode() == SqlTypes.UUID;
    }

    /**
     * Checks that the attribute a path reaches is kept in a single column, unlike an embeddable, an association to an
     * entity with a composite identifier, or a time stored along with its offset.
     *
     * @param path The path to the attribute
     * @return {@code true} if the attribute is kept in a single column, {@code false} otherwise
     */
    static boolean isSingleColumn(Path<?> path) {
        ModelPart mapping = mappingOf(path);
        return mapping != null && mapping.getJdbcTypeCount() == 1;
    }

    /**
     * Checks that the attribute a path reaches is stored as a text, whatever its Java type, such as an enum by its name.
     *
     * @param path The path to the attribute
     * @return {@code true} if the database holds a text, {@code false} otherwise
     */
    static boolean isText(Path<?> path) {
        return mappingOf(path) instanceof BasicValuedMapping mapping && mapping.getJdbcMapping().getJdbcType().isString();
    }

    /**
     * Gets the mapping of the attribute a path reaches, which tells the columns it is kept in.
     * <p>
     * The criteria API does not always: it takes an attribute declared with a primitive type for one kept in the default
     * column of that type, even an {@code int} mapped to a text or to a decimal.
     *
     * @param path The path to the attribute
     * @return The corresponding mapping, or {@code null} if no entity holds the attribute, such as one of a subquery the
     * query selects from
     */
    private static @Nullable ModelPart mappingOf(Path<?> path) {
        if (!(path.getParentPath() instanceof SqmPath<?> owner)) {
            return null;
        }
        // Looked up from the nearest entity, no attribute of the root leading to an entity joined on its own
        ModelPart container = owner.getResolvedModel().getPathType() instanceof EntityDomainType<?> entity
                ? owner.nodeBuilder().getMappingMetamodel().getEntityDescriptor(entity.getHibernateEntityName())
                : mappingOf(owner);
        return container instanceof ModelPartContainer parts ? parts.findSubPart(((SqmPath<?>) path).getReferencedPathSource().getPathName(), null) : null;
    }

    /**
     * Reads the value of an attribute path on an entity instance, the getter taking precedence over the field.
     *
     * @param entity   The entity to read the value on
     * @param property The entity attribute path, nested parts being separated by the nesting separator
     * @return The corresponding value, or {@code null} when it is unset or when an intermediate owner is
     * @throws IllegalArgumentException if no accessor exists for one of the attributes
     * @throws IllegalStateException    if an accessor exists but cannot be invoked
     */
    static @Nullable Object read(Object entity, String property) {
        Object value = entity;
        for (String attribute : split(property)) {
            if (value == null) {
                return null;
            }
            value = readAttribute(Hibernate.unproxy(value), attribute);
        }
        return value;
    }

    /**
     * Navigates an association through the join the query already has on it, creating a left one only when it has
     * none: whatever its type, the existing join already decides which rows the query returns, and a second one
     * would only join the same table twice.
     * <p>
     * A join the query makes under a condition, or treats as a subtype, is left to it: it only reaches some of the
     * associated entities, as if the others did not exist.
     *
     * @param owner     The root or join owning the association
     * @param attribute The name of the association to navigate
     * @return The join to resolve the rest of the path against
     */
    private static Join<?, ?> reusedJoin(From<?, ?> owner, String attribute) {
        return owner.getJoins().stream()
                .filter(join -> join.getAttribute().getName().equals(attribute))
                .filter(join -> join.getOn() == null && ((SqmFrom<?, ?>) join).getSqmTreats().isEmpty())
                .<Join<?, ?>>map(join -> join)
                .findFirst()
                .orElseGet(() -> owner.join(attribute, LEFT));
    }

    private static @Nullable Object readAttribute(Object owner, String attribute) {
        AccessibleObject accessor = ACCESSORS.get(owner.getClass()).computeIfAbsent(attribute, name -> accessorOf(owner.getClass(), name));
        try {
            return accessor instanceof Method getter ? getter.invoke(owner) : ((Field) accessor).get(owner);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read attribute " + attribute, e);
        }
    }

    /**
     * Resolves the accessor of an attribute, the getter taking precedence over the field so that a computed or
     * decorated one is honoured, walking up the hierarchy so that a mapped superclass is covered.
     *
     * @param type      The type to resolve the accessor on
     * @param attribute The name of the attribute to read
     * @return The corresponding accessor, already made accessible
     * @throws IllegalArgumentException if no accessor exists for the attribute
     * @throws IllegalStateException    if an accessor exists but cannot be made accessible
     */
    private static AccessibleObject accessorOf(Class<?> type, String attribute) {
        String capitalized = Character.toUpperCase(attribute.charAt(0)) + attribute.substring(1);
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (String name : List.of("get" + capitalized, "is" + capitalized, attribute)) {
                try {
                    return accessible(current.getDeclaredMethod(name), attribute);
                } catch (NoSuchMethodException e) {
                    // Try the next candidate
                }
            }
            try {
                return accessible(current.getDeclaredField(attribute), attribute);
            } catch (NoSuchFieldException e) {
                // Try the superclass
            }
        }
        throw new IllegalArgumentException("Cannot read attribute " + attribute + " on " + type);
    }

    private static <A extends AccessibleObject> A accessible(A accessor, String attribute) {
        try {
            accessor.setAccessible(true);
            return accessor;
        } catch (InaccessibleObjectException | SecurityException e) {
            // Thrown by setAccessible itself, neither of them being a ReflectiveOperationException
            throw new IllegalStateException("Cannot read attribute " + attribute, e);
        }
    }

}
