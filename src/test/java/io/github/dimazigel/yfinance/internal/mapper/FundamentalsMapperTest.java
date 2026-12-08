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
        // timeseries_revenue_coded_aapl.json, the December 2026 one (EQT07_12M for FY2023–FY2026).
        var results = new ArrayList<TimeseriesResponse.Result>();
        results.addAll(results("timeseries_income_annual.json"));
        results.addAll(results("timeseries_revenue_coded_aapl.json"));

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
        var coded = result("EQT07_12M", point("2025-09-30", "200", null));

        for (var order : List.of(List.of(old, coded), List.of(coded, old))) {
            FinancialStatement statement = FundamentalsMapper.toStatement(response(order), StatementType.INCOME, Frequency.ANNUAL);
            assertThat(statement.latest(LineItem.TOTAL_REVENUE).orElseThrow()).isEqualByComparingTo("200");
        }
    }

    @Test
    void aCodedPointWithOnlyAReportedValueIsRead() {
        var coded = result("EQT07_3M", point("2025-09-30", null, "300"));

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
        var coded = result("EQT07_3M", point("2025-09-30", "null", "300"));

        FinancialStatement statement = FundamentalsMapper.toStatement(response(List.of(coded)), StatementType.INCOME, Frequency.QUARTERLY);

        assertThat(statement.latest(LineItem.TOTAL_REVENUE).orElseThrow()).isEqualByComparingTo("300");
    }

    @Test
    void anotherFrequencysCodeAndAnUnwantedCodeStayOut() {
        var annual = result("EQT07_12M", point("2025-09-30", "1", null));
        var quarterly = result("EQT07_3M", point("2025-12-31", "2", null));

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
            json.append(",\"dataIdV2\":\"EQT07\",\"restatedValue\":{\"raw\":").append(restated).append("}");
        }
        if (reported != null) {
            json.append(",\"dataId\":20100,\"reportedValue\":{\"raw\":").append(reported).append("}");
        }
        return json.append('}').toString();
    }
}
