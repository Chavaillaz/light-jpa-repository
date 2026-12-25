package com.chavaillaz.jakarta.persistence.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Cursors")
class CursorsTest {

    private static final CursorCodec CODEC = new Base64CursorCodec();
    private static final Sort SORT = Sort.parse("name");
    private static final List<Bean> BEANS = List.of(
            new Bean("Arabica"), new Bean("Liberica"), new Bean("Robusta"), new Bean("Excelsa"));

    private static CursorPosition position(List<String> values, boolean backward) {
        return new CursorPosition(values, backward, Cursors.fingerprint(SORT));
    }

    /**
     * A minimal bean, whose record accessor is read back by the reflective key reader.
     */
    private record Bean(@Nullable String name) {
    }

    @Nested
    @DisplayName("decoding the requested position")
    class Position {

        @Test
        @DisplayName("returns no position for the first page")
        void returnsNoPositionForTheFirstPage() {
            assertThat(Cursors.position(CODEC, Cursor.first(10, SORT), SORT)).isNull();
            assertThat(Cursors.position(CODEC, Cursor.of("   ", 10, SORT), SORT)).isNull();
        }

        @Test
        @DisplayName("decodes a token issued for the very same ordering")
        void decodesAToken() {
            String token = CODEC.encode(position(List.of("Arabica"), false));

            CursorPosition decoded = Cursors.position(CODEC, Cursor.of(token, 10, SORT), SORT);

            assertThat(decoded.values()).containsExactly("Arabica");
            assertThat(decoded.backward()).isFalse();
        }

        @Test
        @DisplayName("rejects a token issued for another ordering")
        void rejectsAReplayedToken() {
            String token = CODEC.encode(position(List.of("Arabica"), false));
            Sort other = Sort.parse("-name");

            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Cursors.position(CODEC, Cursor.of(token, 10, other), other))
                    .withMessageContaining("issued for another ordering");
        }

    }

    @Nested
    @DisplayName("choosing the direction")
    class Direction {

        @Test
        @DisplayName("keeps the ordering for the first page and for a forward walk")
        void keepsTheOrdering() {
            assertThat(Cursors.direction(SORT, null)).isEqualTo(SORT);
            assertThat(Cursors.direction(SORT, position(List.of("a"), false))).isEqualTo(SORT);
        }

        @Test
        @DisplayName("reverses the ordering for a backward walk")
        void reversesTheOrdering() {
            assertThat(Cursors.direction(SORT, position(List.of("a"), true))).hasToString("-name");
        }

        @Test
        @DisplayName("detects a backward walk")
        void detectsABackwardWalk() {
            assertThat(Cursors.isBackward(null)).isFalse();
            assertThat(Cursors.isBackward(position(List.of("a"), true))).isTrue();
        }

    }

    @Nested
    @DisplayName("assembling the result")
    class Result {

        @Test
        @DisplayName("drops the extra row and reports the following page")
        void dropsTheExtraRow() {
            CursorResult<Bean> result = Cursors.toResult(CODEC, BEANS, Cursor.first(3, SORT), SORT, null, CursorKeyCodec.DEFAULT);

            assertThat(result.items()).extracting(Bean::name).containsExactly("Arabica", "Liberica", "Robusta");
            assertThat(result.size()).isEqualTo(3);
            assertThat(result.hasNext()).isTrue();
            assertThat(result.next()).isNotBlank();
            assertThat(result.hasPrevious()).isFalse();
            assertThat(result.previous()).isNull();
        }

        @Test
        @DisplayName("reports no following page when no extra row was fetched")
        void reportsNoFollowingPage() {
            CursorResult<Bean> result = Cursors.toResult(CODEC, BEANS.subList(0, 2), Cursor.first(3, SORT), SORT, null, CursorKeyCodec.DEFAULT);

            assertThat(result.items()).hasSize(2);
            assertThat(result.hasNext()).isFalse();
            assertThat(result.next()).isNull();
        }

        @Test
        @DisplayName("reports no following page when exactly the requested size was fetched, no extra row beyond it")
        void reportsNoFollowingPageOnAnExactBoundary() {
            CursorResult<Bean> result = Cursors.toResult(CODEC, BEANS.subList(0, 3), Cursor.first(3, SORT), SORT, null, CursorKeyCodec.DEFAULT);

            assertThat(result.items()).hasSize(3);
            assertThat(result.hasNext()).isFalse();
            assertThat(result.next()).isNull();
        }

        @Test
        @DisplayName("reports a preceding page as soon as a position was requested")
        void reportsAPrecedingPage() {
            CursorResult<Bean> result = Cursors.toResult(
                    CODEC, BEANS.subList(0, 2), Cursor.first(3, SORT), SORT, position(List.of("A"), false), CursorKeyCodec.DEFAULT);

            assertThat(result.hasPrevious()).isTrue();
            assertThat(result.previous()).isNotBlank();
        }

        @Test
        @DisplayName("puts a backward page back in the natural ordering")
        void reversesABackwardPage() {
            CursorResult<Bean> result =
                    Cursors.toResult(CODEC, BEANS, Cursor.first(3, SORT), SORT, position(List.of("Zambia"), true), CursorKeyCodec.DEFAULT);

            assertThat(result.items()).extracting(Bean::name).containsExactly("Robusta", "Liberica", "Arabica");
            assertThat(result.hasNext()).as("we come from the following page").isTrue();
            assertThat(result.hasPrevious()).as("an extra row was fetched backwards").isTrue();
        }

        @Test
        @DisplayName("reports no preceding page when the backward walk reaches the beginning")
        void reachesTheBeginning() {
            CursorResult<Bean> result = Cursors.toResult(
                    CODEC, BEANS.subList(0, 2), Cursor.first(3, SORT), SORT, position(List.of("Zambia"), true), CursorKeyCodec.DEFAULT);

            assertThat(result.hasPrevious()).isFalse();
            assertThat(result.hasNext()).isTrue();
        }

        @Test
        @DisplayName("returns an empty result, with no token, when nothing was fetched")
        void returnsAnEmptyResult() {
            CursorResult<Bean> result = Cursors.toResult(CODEC, List.of(), Cursor.first(3, SORT), SORT, null, CursorKeyCodec.DEFAULT);

            assertThat(result).isEqualTo(CursorResult.empty(3));
        }

        @Test
        @DisplayName("keeps a way forward when a backward walk lands on an emptied page")
        void keepsAWayForwardFromAnEmptyBackwardPage() {
            // The rows preceding the position were deleted in between: without a token, the consumer would be
            // stranded on an empty page, unable to walk back to the one it came from
            CursorResult<Bean> result = Cursors.toResult(
                    CODEC, List.of(), Cursor.first(3, SORT), SORT, position(List.of("Robusta"), true), CursorKeyCodec.DEFAULT);

            assertThat(result.items()).isEmpty();
            assertThat(result.hasPrevious()).isFalse();
            assertThat(result.hasNext()).isTrue();
            assertThat(CODEC.decode(result.next())).isEqualTo(position(List.of("Robusta"), false));
        }

        @Test
        @DisplayName("keeps a way back when a forward walk lands on an emptied page")
        void keepsAWayBackFromAnEmptyForwardPage() {
            // The rows following the position were deleted in between: the consumer is on an empty page it can
            // only leave backwards, which the mirror token makes possible
            CursorResult<Bean> result = Cursors.toResult(
                    CODEC, List.of(), Cursor.first(3, SORT), SORT, position(List.of("Robusta"), false), CursorKeyCodec.DEFAULT);

            assertThat(result.items()).isEmpty();
            assertThat(result.hasNext()).isFalse();
            assertThat(result.hasPrevious()).isTrue();
            assertThat(CODEC.decode(result.previous())).isEqualTo(position(List.of("Robusta"), true));
        }

        @ParameterizedTest(name = "at {0}")
        @ValueSource(strings = {"Arabica", "Liberica", "Robusta", "Excelsa"})
        @DisplayName("refuses a page holding the row it was requested after, wherever it came back, in either direction")
        void refusesAPageThatCannotAdvance(String boundary) {
            // The seek predicate excludes the boundary row: only a key reading back as another value brings it back
            assertThatIllegalStateException()
                    .isThrownBy(() -> Cursors.toResult(CODEC, BEANS, Cursor.first(3, SORT), SORT, position(List.of(boundary), false), CursorKeyCodec.DEFAULT))
                    .withMessageContaining("cannot advance past its boundary row");
            assertThatIllegalStateException()
                    .isThrownBy(() -> Cursors.toResult(CODEC, BEANS, Cursor.first(3, SORT), SORT, position(List.of(boundary), true), CursorKeyCodec.DEFAULT))
                    .withMessageContaining("cannot advance past its boundary row");
        }

        @Test
        @DisplayName("accepts a row no token can be issued for, as long as none has to be")
        void acceptsAnUnusableKeyWithinAPage() {
            List<Bean> beans = List.of(new Bean("Arabica"), new Bean(null), new Bean("Robusta"));

            CursorResult<Bean> result = Cursors.toResult(CODEC, beans, Cursor.first(3, SORT), SORT, position(List.of("A"), false), CursorKeyCodec.DEFAULT);

            assertThat(result.items()).containsExactlyElementsOf(beans);
        }

        @Test
        @DisplayName("issues tokens bound to the ordering, on the boundary rows")
        void issuesBoundTokens() {
            CursorResult<Bean> result =
                    Cursors.toResult(CODEC, BEANS, Cursor.first(3, SORT), SORT, position(List.of("A"), false), CursorKeyCodec.DEFAULT);

            assertThat(CODEC.decode(result.next())).isEqualTo(position(List.of("Robusta"), false));
            assertThat(CODEC.decode(result.previous())).isEqualTo(position(List.of("Arabica"), true));
        }

    }

    @Nested
    @DisplayName("walking the pages as a stream")
    class Walk {

        private CursorResult<Bean> page(List<Bean> items, @Nullable String next) {
            return new CursorResult<>(items, 2, next, null, next != null, false);
        }

        @Test
        @DisplayName("fetches nothing until the stream is consumed")
        void fetchesNothingUntilConsumed() {
            List<Cursor> requested = new ArrayList<>();

            Stream<Bean> stream = Cursors.stream(cursor -> {
                requested.add(cursor);
                return page(BEANS.subList(0, 2), null);
            }, SORT, 2);

            assertThat(requested).as("not even the first page is fetched on the call").isEmpty();
            // Bounded, so that a walk that never ends fails the test rather than hangs it
            assertThat(stream.limit(BEANS.size()).toList()).hasSize(2);
            assertThat(requested).containsExactly(Cursor.first(2, SORT));
        }

        @Test
        @DisplayName("fetches only the pages a short circuiting operation needs, each with the token of the previous one")
        void fetchesOnlyTheNeededPages() {
            List<Cursor> requested = new ArrayList<>();

            List<Bean> walked = Cursors.stream(cursor -> {
                requested.add(cursor);
                return page(BEANS.subList(0, 2), "page" + (requested.size() + 1));
            }, SORT, 2).limit(3).toList();

            assertThat(walked).hasSize(3);
            assertThat(requested)
                    .as("the third item comes from the second page, asked for with the token of the first one, the third one is never asked for")
                    .containsExactly(Cursor.first(2, SORT), Cursor.of("page2", 2, SORT));
        }

        @Test
        @DisplayName("stops on a page announcing a successor it hands no token for, instead of walking forever")
        void stopsOnAMissingToken() {
            List<Cursor> requested = new ArrayList<>();

            // Bounded, so that a walk that never ends fails the test rather than hangs it
            List<Bean> walked = Cursors.stream(cursor -> {
                requested.add(cursor);
                return new CursorResult<>(BEANS.subList(0, 2), 2, null, null, true, false);
            }, SORT, 2).limit(BEANS.size()).toList();

            assertThat(walked).hasSize(2);
            assertThat(requested)
                    .as("requesting the same page again would restart the walk from the first one")
                    .containsExactly(Cursor.first(2, SORT));
        }

        @ParameterizedTest(name = "of {1} pages after {0} others")
        @CsvSource({"0, 1", "1, 2", "5, 3", "3, 7"})
        @DisplayName("refuses to go round the same pages forever, as keys reading back as other values may make it")
        void refusesToGoRound(int before, int round) {
            // The token of a page is its number, the last page of the round handing the one of the first
            Stream<Bean> stream = Cursors.stream(cursor -> {
                int following = cursor.token() == null ? 1 : Integer.parseInt(cursor.token()) + 1;
                return page(BEANS.subList(0, 2), String.valueOf(following < before + round ? following : before));
            }, SORT, 2);

            // Bounded, so that a walk that never ends fails the test rather than hangs it
            assertThatIllegalStateException()
                    .isThrownBy(() -> stream.limit(100).toList())
                    .withMessageContaining("came back to a page it already fetched");
        }

        @Test
        @DisplayName("fetches only the pages an iterator pulls, rather than buffering the whole walk")
        void fetchesOnlyThePagesAnIteratorPulls() {
            List<Cursor> requested = new ArrayList<>();

            Iterator<Bean> iterator = Cursors.stream(cursor -> {
                requested.add(cursor);
                return page(BEANS.subList(0, 2), requested.size() < 3 ? "page" + (requested.size() + 1) : null);
            }, SORT, 2).iterator();

            assertThat(iterator.next()).isEqualTo(BEANS.getFirst());
            assertThat(requested).as("a flat mapped walk pushes all three pages into the buffer of its iterator").hasSize(1);

            iterator.next();
            iterator.next();
            assertThat(requested)
                    .as("the third item is the first one of the second page, asked for with the token of the first one")
                    .containsExactly(Cursor.first(2, SORT), Cursor.of("page2", 2, SORT));
        }

    }

    @Nested
    @DisplayName("fingerprinting an ordering")
    class Fingerprint {

        @Test
        @DisplayName("is stable and discriminates the direction and the order of the criteria")
        void discriminatesTheOrderings() {
            assertThat(Cursors.fingerprint(Sort.parse("name,id")))
                    .isEqualTo(Cursors.fingerprint(Sort.parse("name,id")))
                    .isNotEqualTo(Cursors.fingerprint(Sort.parse("-name,id")))
                    .isNotEqualTo(Cursors.fingerprint(Sort.parse("id,name")));
        }

        @Test
        @DisplayName("separates the orderings a 32 bit hash would have collided")
        void separatesTheHashCollisions() {
            assertThat("Aa".hashCode())
                    .as("the classic pair, which the textual ordering of two such attributes would inherit")
                    .isEqualTo("BB".hashCode());
            assertThat(Cursors.fingerprint(Sort.parse("Aa,id")))
                    .isNotEqualTo(Cursors.fingerprint(Sort.parse("BB,id")));
        }

    }

}