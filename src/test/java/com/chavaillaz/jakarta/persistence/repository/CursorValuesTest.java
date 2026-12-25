package com.chavaillaz.jakarta.persistence.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Year;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.chavaillaz.jakarta.persistence.repository.example.Roast;

@DisplayName("CursorValues")
class CursorValuesTest {

    static Arguments[] keys() {
        return new Arguments[]{
                Arguments.of(String.class, "Yirgacheffe"),
                Arguments.of(Boolean.class, true),
                Arguments.of(Character.class, 'C'),
                Arguments.of(Byte.class, (byte) 7),
                Arguments.of(Short.class, (short) 250),
                Arguments.of(Integer.class, 42),
                Arguments.of(Long.class, 9_000_000_000L),
                Arguments.of(Float.class, 1.5F),
                Arguments.of(Double.class, 2.25D),
                Arguments.of(BigDecimal.class, new BigDecimal("25.50")),
                Arguments.of(BigInteger.class, new BigInteger("123456789012345678901234567890")),
                Arguments.of(UUID.class, UUID.fromString("0b1d4f1e-1111-2222-3333-444455556666")),
                Arguments.of(Instant.class, Instant.parse("2024-05-05T06:30:00Z")),
                Arguments.of(LocalDate.class, LocalDate.of(2024, 5, 5)),
                Arguments.of(LocalTime.class, LocalTime.of(6, 30)),
                Arguments.of(LocalDateTime.class, LocalDateTime.of(2024, 5, 5, 6, 30)),
                Arguments.of(OffsetTime.class, OffsetTime.parse("06:30:00+02:00")),
                Arguments.of(OffsetDateTime.class, OffsetDateTime.parse("2024-05-05T06:30:00+02:00")),
                Arguments.of(ZonedDateTime.class, ZonedDateTime.parse("2024-05-05T06:30:00+02:00")),
                Arguments.of(Year.class, Year.of(2024)),
                Arguments.of(Duration.class, Duration.ofMinutes(4)),
                Arguments.of(Date.class, new Date(1_715_000_000_000L)),
                Arguments.of(Timestamp.class, new Timestamp(1_715_000_000_123L)),
                Arguments.of(java.sql.Date.class, new java.sql.Date(1_715_000_000_000L)),
                Arguments.of(java.sql.Time.class, new java.sql.Time(1_715_000_000_000L)),
        };
    }

    @ParameterizedTest(name = "a {0} key round trips")
    @MethodSource("keys")
    @DisplayName("formats and parses back every supported type")
    void roundTripsEveryType(Class<?> type, Object value) {
        assertThat(CursorValues.parse(CursorValues.format("brew", value), type)).isEqualTo(value);
    }

    @Test
    @DisplayName("formats a date as its epoch millis, exact to the millisecond and free of any time zone")
    void formatsADate() {
        Date date = new Date(1_715_000_000_000L);

        assertThat(CursorValues.format("roastedAt", date)).isEqualTo("1715000000000");
        assertThat(CursorValues.parse("1715000000000", Date.class)).isEqualTo(date);
    }

    @Test
    @DisplayName("formats a timestamp whose precision is a whole number of milliseconds")
    void formatsAWholeMillisecondTimestamp() {
        Timestamp timestamp = new Timestamp(1_715_000_000_123L);

        assertThat(CursorValues.format("roastedAt", timestamp)).isEqualTo("1715000000123");
    }

    @Test
    @DisplayName("rejects a timestamp finer than the millisecond, which a truncated key would seek to the very same row")
    void rejectsASubMillisecondTimestamp() {
        Timestamp timestamp = new Timestamp(1_715_000_000_000L);
        timestamp.setNanos(123_456_789);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.format("roastedAt", timestamp))
                .withMessageContaining("finer than the millisecond");
    }

    @Test
    @DisplayName("formats an enum as its name and parses it back")
    void roundTripsAnEnum() {
        assertThat(CursorValues.format("roast", Roast.MEDIUM)).isEqualTo("MEDIUM");
        assertThat(CursorValues.parse("MEDIUM", Roast.class)).isEqualTo(Roast.MEDIUM);
    }

    @Test
    @DisplayName("rejects an unknown enum constant")
    void rejectsAnUnknownConstant() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.parse("BURNT", Roast.class))
                .withMessageContaining("Unknown constant BURNT");
    }

    @Test
    @DisplayName("parses a primitive type through its wrapper")
    void parsesAPrimitive() {
        assertThat(CursorValues.parse("8", int.class)).isEqualTo(8);
        assertThat(CursorValues.parse("true", boolean.class)).isEqualTo(true);
    }

    @Test
    @DisplayName("rejects a null key, the databases not agreeing on where the nulls sort")
    void rejectsANullKey() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.format("decafLabel", null))
                .withMessage("Cannot build a cursor on null property decafLabel: a cursor key must be non nullable");
    }

    @Test
    @DisplayName("rejects formatting a key its own parsers cannot read back")
    void rejectsFormattingAnUnsupportedType() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.format("roaster", new Object()))
                .withMessageContaining("Cannot build a cursor on property roaster")
                .withMessageContaining("java.lang.Object is not a supported cursor key type");
    }

    @Test
    @DisplayName("rejects an unsupported key type")
    void rejectsAnUnsupportedType() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.parse("whatever", Object.class))
                .withMessageContaining("Unsupported cursor key type java.lang.Object");
    }

    @Test
    @DisplayName("rejects a value that cannot be parsed for its type as a malformed cursor")
    void failsOnAnInvalidValue() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.parse("not-a-number", Integer.class))
                .withMessageContaining("Invalid cursor key value not-a-number")
                .withCauseInstanceOf(NumberFormatException.class);
    }

    @ParameterizedTest(name = "{0} is refused")
    @ValueSource(strings = {"1E+999999999", "1E-999999999", "-5E+131073"})
    @DisplayName("rejects a decimal key whose exponent no database holds, rather than binding it for a driver to expand")
    void rejectsAnExcessiveExponent(String value) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.parse(value, BigDecimal.class))
                .withMessageContaining("Invalid cursor key value " + value);
    }

    @Test
    @DisplayName("parses a decimal key up to the largest scale a database holds, either way")
    void parsesTheWidestDecimal() {
        assertThat(CursorValues.parse("1E+131072", BigDecimal.class)).isEqualTo(new BigDecimal("1E+131072"));
        assertThat(CursorValues.parse("1E-131072", BigDecimal.class)).isEqualTo(new BigDecimal("1E-131072"));
    }

    @Test
    @DisplayName("rejects formatting a decimal key its own parser would refuse")
    void rejectsFormattingAnExcessiveDecimal() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.format("price", new BigDecimal("1E+131073")))
                .withMessage("Cannot build a cursor on property price: decimal 1E+131073 has a scale beyond 131072");
    }

    @ParameterizedTest(name = "a {0} key is refused")
    @ValueSource(classes = {BigDecimal.class, BigInteger.class})
    @DisplayName("rejects a number key longer than any worth ordering on, rather than binding it for the square of its length")
    void rejectsAnExcessivelyLongNumber(Class<?> type) {
        String value = "9".repeat(5_001);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.parse(value, type))
                .withMessageEndingWith("for type " + type.getName())
                .havingCause()
                .withMessage("Expected a number of at most 5000 characters, got 5001");
    }

    @Test
    @DisplayName("parses back the longest number key it formats")
    void parsesTheLongestNumber() {
        BigDecimal longest = new BigDecimal("-" + "9".repeat(2_499) + "." + "9".repeat(2_499));

        assertThat(CursorValues.parse(CursorValues.format("price", longest), BigDecimal.class)).isEqualTo(longest);
    }

    @Test
    @DisplayName("rejects formatting a number key its own parser would refuse")
    void rejectsFormattingAnExcessivelyLongNumber() {
        BigInteger tooLong = BigInteger.TEN.pow(5_000);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.format("serial", tooLong))
                .withMessage("Cannot build a cursor on property serial: number of 5001 characters is longer than 5000");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CursorValues.format("price", new BigDecimal(tooLong)))
                .withMessage("Cannot build a cursor on property price: number of 5001 characters is longer than 5000");
    }

    @Test
    @DisplayName("rejects an empty or multiple character value of a character key, rather than overflowing")
    void failsOnAnInvalidCharacter() {
        assertThat(CursorValues.parse("a", Character.class)).isEqualTo('a');

        assertThatIllegalArgumentException().isThrownBy(() -> CursorValues.parse("", Character.class));
        assertThatIllegalArgumentException().isThrownBy(() -> CursorValues.parse("ab", Character.class));
    }

    @Test
    @DisplayName("rejects anything but true or false for a boolean key, rather than silently reading it as false")
    void failsOnAnInvalidBoolean() {
        assertThat(CursorValues.parse("true", Boolean.class)).isTrue();
        assertThat(CursorValues.parse("false", Boolean.class)).isFalse();

        assertThatIllegalArgumentException().isThrownBy(() -> CursorValues.parse("garbage", Boolean.class));
    }

}