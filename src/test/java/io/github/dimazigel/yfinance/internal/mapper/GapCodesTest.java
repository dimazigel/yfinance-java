package io.github.dimazigel.yfinance.internal.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.LineItem;
import io.github.dimazigel.yfinance.enums.StatementType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** When a coded series may fill its named one's gaps; net income and its code {@code EQ7WE} stand for all. */
class GapCodesTest {

    private static final List<String> QUARTERS = List.of("2025-09-30", "2025-12-31", "2026-03-31", "2026-06-30", "2026-09-30");

    /** One value per quarter end, a dot for none. */
    private static Map<LocalDate, BigDecimal> quarters(String values) {
        var out = new LinkedHashMap<LocalDate, BigDecimal>();
        String[] parts = values.split("\\s+");
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].equals(".")) {
                out.put(LocalDate.parse(QUARTERS.get(i)), new BigDecimal(parts[i]));
            }
        }
        return out;
    }

    @ParameterizedTest(name = "{2}: {3}")
    @CsvSource({
        "10 20 30 40 .,   10 20 30 40 50,   true,  the same figure",
        "10 20 30 40 .,   .  .  .  40 50,   true,  one common date that agrees",
        "10 20 30 40 .,   10 99 30 40 50,   true,  one restated quarter",
        "10 20 30 40 .,   10 99 99 40 50,   false, equal at half of the dates only",
        "10 20 30 40 .,   10 20 30 99 50,   false, another figure at the newest date",
        "10 20 .  .  .,   .  .  30 40 50,   false, no common date",
        "0  0  .  .  .,   0  0  30 40 50,   true,  zeros",
        "0  0  0  .  .,   0  0  5  40 50,   false, zero against a value",
        "1000 . . . .,    1001 . . . 5,     true,  a rounded value",
        "1000 . . . .,    1002 . . . 5,     false, more than a rounding apart",
        "-10 -20 . . .,   10 20 . . 5,      false, the opposite sign",
    })
    void aCodeMustAgreeWithTheNamedValues(String named, String coded, boolean agrees, String why) {
        assertThat(GapCodes.agrees(quarters(named), quarters(coded))).as(why).isEqualTo(agrees);
    }

    @ParameterizedTest(name = "{3}: {4}")
    @CsvSource({
        "10 20 30 40 .,  . 20 30 40 50,  140, true,  the sum of its four quarters",
        "10 20 30 40 .,  . 20 33 40 50,  143, true,  the sum of its coded quarters when one was restated",
        "10 20 30 40 .,  . .  30 40 50,  140, true,  a named quarter stands in for one the code lacks",
        "10 20 30 40 .,  . 20 30 40 50,  150, false, not their sum",
        "10 20 .  40 .,  . 20 .  40 50,  110, false, a quarter is missing",
        "10 20 30 40 .,  . 20 30 40 .,   140, false, its own quarter is missing",
        "10 20 30 40 .,  . 20 30 99 50,  199, false, the quarterly series disagree",
    })
    void aTrailingFigureMustBeTheSumOfItsQuarters(String named, String coded, String trailing, boolean trusted, String why) {
        LocalDate end = LocalDate.parse("2026-09-30");
        var series = Map.of("quarterlyNetIncome", quarters(named), "EQ7WE_3M", quarters(coded),
                "trailingNetIncome", Map.of(LocalDate.parse("2026-06-30"), BigDecimal.TEN),
                "EQ7WE_TTM", Map.of(end, new BigDecimal(trailing)));

        assertThat(GapCodes.trusted(LineItem.NET_INCOME, Frequency.TRAILING, series).containsKey(end)).as(why).isEqualTo(trusted);
    }

    @Test
    void nothingIsTrustedWithoutBothSeries() {
        var named = Map.of("quarterlyNetIncome", quarters("10 20 30 40 ."));
        var coded = Map.of("EQ7WE_3M", quarters("10 20 30 40 50"));
        assertThat(GapCodes.trusted(LineItem.NET_INCOME, Frequency.QUARTERLY, named)).isEmpty();
        assertThat(GapCodes.trusted(LineItem.NET_INCOME, Frequency.QUARTERLY, coded)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(StatementType.class)
    void theKeysOfAFrequencyAreItsOwnAndTrailingOnesBringTheirQuarters(StatementType type) {
        assertThat(GapCodes.wireKeys(type, Frequency.ANNUAL)).isNotEmpty().doesNotHaveDuplicates().allMatch(k -> k.matches("EQ\\w{3}_12M"));
        assertThat(GapCodes.wireKeys(type, Frequency.QUARTERLY)).isNotEmpty().allMatch(k -> k.matches("EQ\\w{3}_3M"));
        assertThat(GapCodes.wireKeys(type, Frequency.TRAILING)).doesNotHaveDuplicates()
                .containsAll(GapCodes.wireKeys(type, Frequency.QUARTERLY));
    }

    @Test
    void noRowHasBothAReplacingAndAFillingCode() {
        for (StatementType type : StatementType.values()) {
            assertThat(GapCodes.items(type)).noneMatch(item -> CodedSeries.wireKey(item.key(), Frequency.ANNUAL).isPresent());
        }
    }
}
