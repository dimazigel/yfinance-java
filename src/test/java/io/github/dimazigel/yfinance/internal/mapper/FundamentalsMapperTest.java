package io.github.dimazigel.yfinance.internal.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.LineItem;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.fundamentals.FinancialStatement;
import io.github.dimazigel.yfinance.internal.dto.timeseries.TimeseriesResponse;
import io.github.dimazigel.yfinance.internal.http.YahooJsonMapper;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FundamentalsMapperTest {

    private static final List<String> INCOME_KEYS =
            LineItem.forStatement(StatementType.INCOME).stream().map(LineItem::key).toList();

    @Test
    void aResponseCarryingBothRevenueSeriesReadsEachDateFromEither() {
        // The library no longer asks for annualTotalRevenue, but the mapper still reads it: here
        // timeseries_income_annual.json, the old answer (FY2022 and FY2023), joined with
        // timeseries_income_coded_aapl.json, the December 2026 one (EQ2CG_12M for FY2023–FY2026).
        var results = new ArrayList<TimeseriesResponse.Result>();
        results.addAll(results("timeseries_income_annual.json"));
        results.addAll(results("timeseries_income_coded_aapl.json"));

        for (FinancialStatement statement : List.of(
                FundamentalsMapper.toStatement(response(results), StatementType.INCOME, Frequency.ANNUAL),
                FundamentalsMapper.toStatement(response(results), StatementType.INCOME, Frequency.ANNUAL, INCOME_KEYS))) {
            assertThat(statement.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2022-09-30")).orElseThrow())
                    .as("old key only").isEqualByComparingTo("394328000000");
            assertThat(statement.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2023-09-30")).orElseThrow())
                    .as("both, equal").isEqualByComparingTo("383285000000");
            assertThat(statement.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2026-09-30")).orElseThrow())
                    .as("coded only").isEqualByComparingTo("478834000000");
        }
    }

    @Test
    void codedValueWinsOverTheOldKeyWhateverTheResultOrder() {
        // No capture holds two different values for one date; these points are built by hand.
        var old = result("annualTotalRevenue", point("2025-09-30", null, "100"));
        var coded = result("EQ2CG_12M", point("2025-09-30", "200", null));

        for (var order : List.of(List.of(old, coded), List.of(coded, old))) {
            FinancialStatement statement = FundamentalsMapper.toStatement(response(order), StatementType.INCOME, Frequency.ANNUAL);
            assertThat(statement.latest(LineItem.TOTAL_REVENUE).orElseThrow()).isEqualByComparingTo("200");
        }
    }

    @Test
    void aCodedPointWithOnlyAReportedValueIsRead() {
        var coded = result("EQ2CG_3M", point("2025-09-30", null, "300"));

        FinancialStatement statement = FundamentalsMapper.toStatement(response(List.of(coded)), StatementType.INCOME, Frequency.QUARTERLY);

        assertThat(statement.latest(LineItem.TOTAL_REVENUE).orElseThrow()).isEqualByComparingTo("300");
    }

    @Test
    void aNamedSeriesKeepsItsReportedValueEvenWithARestatedOne() {
        // No capture holds a named point with a restatedValue; built by hand against a future change.
        var named = result("annualNetIncome", point("2025-09-30", "999", "100"));

        FinancialStatement statement = FundamentalsMapper.toStatement(response(List.of(named)), StatementType.INCOME, Frequency.ANNUAL);

        assertThat(statement.latest(LineItem.NET_INCOME).orElseThrow()).isEqualByComparingTo("100");
    }

    @Test
    void aCodedPointWhoseRestatedValueHasNoRawFallsBackToTheReportedValue() {
        var coded = result("EQ2CG_3M", point("2025-09-30", "null", "300"));

        FinancialStatement statement = FundamentalsMapper.toStatement(response(List.of(coded)), StatementType.INCOME, Frequency.QUARTERLY);

        assertThat(statement.latest(LineItem.TOTAL_REVENUE).orElseThrow()).isEqualByComparingTo("300");
    }

    @Test
    void anotherFrequencysCodeAndAnUnwantedCodeStayOut() {
        var annual = result("EQ2CG_12M", point("2025-09-30", "1", null));
        var quarterly = result("EQ2CG_3M", point("2025-12-31", "2", null));

        FinancialStatement statement = FundamentalsMapper.toStatement(
                response(List.of(annual, quarterly)), StatementType.INCOME, Frequency.QUARTERLY);
        FinancialStatement cashFlow = FundamentalsMapper.toStatement(
                response(List.of(annual, quarterly)), StatementType.CASH_FLOW, Frequency.QUARTERLY, List.of("OperatingCashFlow"));

        assertThat(statement.row(LineItem.TOTAL_REVENUE)).containsOnlyKeys(LocalDate.parse("2025-12-31"));
        assertThat(statement.periods()).containsExactly(LocalDate.parse("2025-12-31"));
        assertThat(statement.lineItems()).containsOnlyKeys("TotalRevenue");
        assertThat(cashFlow.lineItems()).isEmpty();
        assertThat(cashFlow.periods()).isEmpty();
    }

    @Test
    void theOtherCodedRowsMapToTheirLineItemsAtEveryFrequency() {
        // The capture of 2026-12-17: the named EPS, average-share and dividend keys answer meta
        // without values, their codes carry the figures.
        var response = response(results("timeseries_income_coded_aapl.json"));

        FinancialStatement annual = FundamentalsMapper.toStatement(response, StatementType.INCOME, Frequency.ANNUAL, INCOME_KEYS);
        FinancialStatement quarterly = FundamentalsMapper.toStatement(response, StatementType.INCOME, Frequency.QUARTERLY, INCOME_KEYS);
        FinancialStatement trailing = FundamentalsMapper.toStatement(response, StatementType.INCOME, Frequency.TRAILING, INCOME_KEYS);

        LocalDate fy2026 = LocalDate.parse("2026-09-30");
        assertThat(annual.value(LineItem.DILUTED_EPS, fy2026).orElseThrow()).isEqualByComparingTo("8.98");
        assertThat(annual.value(LineItem.BASIC_EPS, fy2026).orElseThrow()).isEqualByComparingTo("9.01");
        assertThat(annual.value(LineItem.DILUTED_AVERAGE_SHARES, fy2026).orElseThrow()).isEqualByComparingTo("14720306000");
        assertThat(annual.value(LineItem.BASIC_AVERAGE_SHARES, fy2026).orElseThrow()).isEqualByComparingTo("14661935000");
        assertThat(annual.value(LineItem.DIVIDEND_PER_SHARE, fy2026).orElseThrow()).isEqualByComparingTo("1.06");
        assertThat(annual.row(LineItem.DILUTED_EPS)).hasSize(4);
        assertThat(quarterly.value(LineItem.DILUTED_EPS, fy2026).orElseThrow()).isEqualByComparingTo("2.10");
        assertThat(quarterly.value(LineItem.DIVIDEND_PER_SHARE, fy2026).orElseThrow()).isEqualByComparingTo("0.27");
        assertThat(quarterly.row(LineItem.DIVIDEND_PER_SHARE)).hasSize(5);
        assertThat(trailing.value(LineItem.DILUTED_EPS, fy2026).orElseThrow()).isEqualByComparingTo("8.98");
        assertThat(trailing.value(LineItem.DIVIDEND_PER_SHARE, fy2026).orElseThrow()).isEqualByComparingTo("1.06");
    }

    @Test
    void anUnmappedCodeIsNoRowOfItsOwn() {
        // The capture also holds EQT07, the revenue code read up to 3.0.0: no line item maps it.
        var response = response(results("timeseries_income_coded_aapl.json"));

        FinancialStatement annual = FundamentalsMapper.toStatement(response, StatementType.INCOME, Frequency.ANNUAL);

        assertThat(annual.lineItems().keySet()).noneMatch(key -> key.startsWith("EQ"));
        assertThat(annual.latest(LineItem.NET_INCOME)).isPresent();
    }

    private static List<TimeseriesResponse.Result> results(String fixture) {
        TimeseriesResponse response = YahooJsonMapper.create().readValue(Fixtures.load(fixture), TimeseriesResponse.class);
        return List.copyOf(response.timeseries().result());
    }

    private static TimeseriesResponse response(List<TimeseriesResponse.Result> results) {
        return new TimeseriesResponse(new TimeseriesResponse.Timeseries(results, null));
    }

    private static TimeseriesResponse.Result result(String key, String pointJson) {
        String json = "{\"timeseries\":{\"result\":[{\"meta\":{\"symbol\":[\"AAPL\"],\"type\":[\"" + key + "\"]},"
                + "\"timestamp\":[1],\"" + key + "\":[" + pointJson + "]}],\"error\":null}}";
        return YahooJsonMapper.create().readValue(json, TimeseriesResponse.class).timeseries().result().getFirst();
    }

    private static String point(String date, String restated, String reported) {
        var json = new StringBuilder("{\"asOfDate\":\"" + date + "\",\"currencyCode\":\"USD\"");
        if (restated != null) {
            json.append(",\"dataIdV2\":\"EQ2CG\",\"restatedValue\":{\"raw\":").append(restated).append("}");
        }
        if (reported != null) {
            json.append(",\"dataId\":20100,\"reportedValue\":{\"raw\":").append(reported).append("}");
        }
        return json.append('}').toString();
    }
}
