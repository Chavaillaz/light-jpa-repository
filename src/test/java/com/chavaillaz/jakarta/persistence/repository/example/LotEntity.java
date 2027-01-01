package com.chavaillaz.jakarta.persistence.repository.example;

import static jakarta.persistence.GenerationType.IDENTITY;
import static java.time.ZoneOffset.UTC;
import static org.hibernate.annotations.TimeZoneStorageType.COLUMN;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.UUID;

import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TimeZoneStorage;
import org.hibernate.type.NumericBooleanConverter;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

import com.chavaillaz.jakarta.persistence.Identifiable;

/**
 * A lot of green coffee, whose keys Java does not hold, or does not send back, as the database stores them.
 */
@Getter
@Setter
@Entity(name = "Lot")
@Table(name = "lot")
public class LotEntity implements Identifiable<Long> {

    @Id
    @GeneratedValue(strategy = IDENTITY)
    private @Nullable Long id;

    @Column(nullable = false)
    private String farm;

    /**
     * Deliberately a {@code Float} on a decimal column, which holds more digits than it: 1234567.89 reads back as
     * 1234567.9.
     */
    @Column(nullable = false, columnDefinition = "numeric(10,2)")
    private float price;

    /**
     * Deliberately a {@code double} on a {@code real} column, which the driver of PostgreSQL reads as 11.3 at first, then
     * as 11.300000190734863.
     */
    @Column(nullable = false, columnDefinition = "real")
    private double moisture;

    @Column(nullable = false)
    private LocalDateTime shippedAt = LocalDateTime.of(2024, 1, 1, 0, 0);

    /**
     * Kept in two columns, the second one holding the offset.
     */
    @TimeZoneStorage(COLUMN)
    @Column(nullable = false)
    private OffsetDateTime roastedAt = OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, UTC);

    @Column(nullable = false)
    private UUID reference = new UUID(0, 0);

    private int bags;

    private boolean organic;

    @Convert(converter = NumericBooleanConverter.class)
    private boolean washed;

    /**
     * Deliberately an {@code int} kept in a text, which the criteria API takes for an integer column.
     */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 11)
    private int altitude;

    /**
     * Deliberately of a type only a codec of the repository can write into a token.
     */
    @Convert(converter = MonthConverter.class)
    @Column(nullable = false, length = 7)
    private YearMonth harvestedIn = YearMonth.of(2023, 11);

    public static LotEntity lot(String farm, float price) {
        LotEntity lot = new LotEntity();
        lot.setFarm(farm);
        lot.setPrice(price);
        return lot;
    }

    @Override
    public String toString() {
        return "Lot[%d, %s, %s, %s]".formatted(id, farm, price, shippedAt);
    }

    @Converter
    static class MonthConverter implements AttributeConverter<YearMonth, String> {

        @Override
        public String convertToDatabaseColumn(YearMonth month) {
            return month.toString();
        }

        @Override
        public YearMonth convertToEntityAttribute(String column) {
            return YearMonth.parse(column);
        }

    }

}
