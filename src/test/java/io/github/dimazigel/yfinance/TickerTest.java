package io.github.dimazigel.yfinance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.enums.EventType;
import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.NewsTab;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.exception.YFClassMismatchException;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Crypto;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.FxPair;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.instrument.MutualFund;
import io.github.dimazigel.yfinance.instrument.Unclassified;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.Instruments;
import io.github.dimazigel.yfinance.testsupport.YahooDispatcher;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;
import java.time.LocalDate;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TickerTest {

    private MockWebServer server;
    private YFinance yf;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        server.setDispatcher(new YahooDispatcher());
        yf = YFinance.fromApis(Fixtures.apis(server));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void instrumentIsTypedByAssetClass() {
        var ticker = yf.ticker("aapl");
        assertThat(ticker.symbol()).isEqualTo(Symbol.of("AAPL"));

        Instrument instrument = ticker.instrument();

        assertThat(instrument).isInstanceOfSatisfying(Equity.class, e -> {
            assertThat(e.symbol()).isEqualTo(Symbol.of("AAPL"));
            assertThat(e.valuation().marketCap()).hasValueSatisfying(c -> assertThat(c).isPositive());
        });
        assertThat(yf.ticker("EURUSD=X").instrument()).isInstanceOf(FxPair.class);
        assertThat(server.getRequestCount()).as("one v7 request per instrument() call").isEqualTo(2);
    }

    @Test
    void instrumentThrowsForAnUnknownSymbol() {
        assertThatThrownBy(() -> yf.ticker(YahooDispatcher.UNKNOWN).instrument())
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining(YahooDispatcher.UNKNOWN);
    }

    @Test
    void asReturnsTheInstrumentWhenTheClassMatches() {
        Equity equity = yf.ticker("AAPL").as(Equity.class);

        assertThat(equity.symbol()).isEqualTo(Symbol.of("AAPL"));
        assertThat(equity.assetClass()).isEqualTo(AssetClass.EQUITY);
        assertThat(yf.ticker("AAPL").as(Instrument.class)).isInstanceOf(Equity.class);
    }

    @Test
    void asThrowsClassMismatchWithTheActualClass() {
        assertThatThrownBy(() -> yf.ticker("AAPL").as(Etf.class))
                .isInstanceOf(YFClassMismatchException.class)
                .isInstanceOf(YFDataException.class)
                .hasMessage("AAPL is EQUITY, not Etf")
                .satisfies(e -> {
                    var mismatch = (YFClassMismatchException) e;
                    assertThat(mismatch.actual()).isEqualTo(AssetClass.EQUITY);
                    assertThat(mismatch.requested()).isEqualTo(Etf.class);
                });
    }

    @Test
    void asOnADowngradedInstrumentReportsUnclassified() {
        // APC.SG (Apple in Stuttgart) is an EQUITY row Yahoo serves without a financial currency
        assertThat(yf.ticker("APC.SG").instrument()).isInstanceOf(Unclassified.class);

        assertThatThrownBy(() -> yf.ticker("APC.SG").as(Equity.class))
                .isInstanceOf(YFClassMismatchException.class)
                .hasMessage("APC.SG is UNCLASSIFIED, not Equity")
                .satisfies(e -> assertThat(((YFClassMismatchException) e).actual()).isEqualTo(AssetClass.UNCLASSIFIED));
    }

    @Test
    void detailReturnsTheClassDetailForEveryDetailClass() {
        var aapl = yf.ticker("AAPL");
        assertThat(aapl.detail(aapl.as(Equity.class)).profile().sector()).isEqualTo("Technology");

        var spy = yf.ticker("SPY");
        assertThat(spy.detail(spy.as(Etf.class)).symbol()).isEqualTo(Symbol.of("SPY"));

        var vfiax = yf.ticker("VFIAX");
        assertThat(vfiax.detail(vfiax.as(MutualFund.class)).symbol()).isEqualTo(Symbol.of("VFIAX"));

        var btc = yf.ticker("BTC-USD");
        assertThat(btc.detail(btc.as(Crypto.class)).name()).isEqualTo("Bitcoin");
    }

    @Test
    void detailInAChosenEpsMethodology() {   // yfinance#2999
        var tte = yf.ticker("TTE.PA");
        Equity equity = tte.as(Equity.class);

        assertThat(tte.detail(equity).analysts().epsMethodology()).contains(EpsMethodology.NORMALIZED);
        assertThat(tte.detail(equity, EpsMethodology.GAAP).analysts().epsMethodology()).contains(EpsMethodology.GAAP);
        assertThatThrownBy(() -> yf.ticker("MSFT").detail(equity, EpsMethodology.GAAP))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("TTE.PA").hasMessageContaining("MSFT");
    }

    @Test
    void detailRejectsAProofForAnotherSymbol() {
        Equity aapl = yf.ticker("AAPL").as(Equity.class);
        Etf spy = yf.ticker("SPY").as(Etf.class);
        MutualFund vfiax = yf.ticker("VFIAX").as(MutualFund.class);
        Crypto btc = yf.ticker("BTC-USD").as(Crypto.class);
        int requestsSoFar = server.getRequestCount();

        var msft = yf.ticker("MSFT");
        assertThatThrownBy(() -> msft.detail(aapl)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AAPL").hasMessageContaining("MSFT");
        assertThatThrownBy(() -> msft.detail(spy)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SPY").hasMessageContaining("MSFT");
        assertThatThrownBy(() -> msft.detail(vfiax)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("VFIAX").hasMessageContaining("MSFT");
        assertThatThrownBy(() -> msft.detail(btc)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BTC-USD").hasMessageContaining("MSFT");
        assertThat(server.getRequestCount()).as("rejected before any request").isEqualTo(requestsSoFar);
    }

    @Test
    void detailThrowsWhenQuoteSummaryNoLongerKnowsTheSymbol() {
        Equity gone = Instruments.withSymbol(Instruments.equity("AAPL"), "GONE");

        assertThatThrownBy(() -> yf.ticker("GONE").detail(gone))
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining("GONE")
                .hasMessageContaining("UNKNOWN_SYMBOL");
    }

    @Test
    void optionsIsEmptyForAnInstrumentWithoutListedOptions() {
        assertThat(yf.ticker("EURUSD=X").options()).isEmpty();
        assertThat(yf.ticker("AAPL").options()).hasValueSatisfying(chain -> assertThat(chain.calls()).hasSize(36));
    }

    @Test
    void optionsForAnExpirationSendsTheDate() throws Exception {
        Instant expiration = Instant.ofEpochSecond(1790726400);

        var chain = yf.ticker("AAPL").options(expiration).orElseThrow();

        assertThat(chain.expiration()).isEqualTo(expiration);
        RecordedRequest request = server.takeRequest();
        assertThat(request.getRequestUrl().queryParameter("date")).isEqualTo("1790726400");
    }

    @Test
    void statementsUsesTheEquityProof() {
        var ticker = yf.ticker("AAPL");
        Equity equity = ticker.as(Equity.class);

        var income = ticker.statements(equity, StatementType.INCOME, Frequency.ANNUAL);

        assertThat(income.type()).isEqualTo(StatementType.INCOME);
        assertThat(income.value("TotalRevenue", LocalDate.parse("2023-09-30")).orElseThrow())
                .isEqualByComparingTo("383285000000");
        assertThat(income.value("NetIncome", LocalDate.parse("2022-09-30"))).isEmpty();
    }

    @Test
    void multiStatementsUseTheEquityProofAndRejectAMismatch() {   // batch B, item 3; chunk count updated for batch E/1
        var ticker = yf.ticker("AAPL");
        var equity = Instruments.equity("AAPL");
        var types = java.util.Set.of(StatementType.INCOME, StatementType.BALANCE_SHEET);
        var frequencies = java.util.Set.of(Frequency.ANNUAL, Frequency.QUARTERLY);
        // FundamentalsService.MAX_KEYS_PER_REQUEST = 150: with the full upstream LineItem list this
        // pair no longer fits in one request.
        int keys = io.github.dimazigel.yfinance.enums.LineItem.forStatement(StatementType.INCOME).size() * 2
                + io.github.dimazigel.yfinance.enums.LineItem.forStatement(StatementType.BALANCE_SHEET).size() * 2;
        int expectedChunks = (keys + 149) / 150;

        var result = ticker.statements(equity, types, frequencies);

        assertThat(result.get(StatementType.INCOME).get(Frequency.ANNUAL).value("TotalRevenue", LocalDate.parse("2023-09-30")).orElseThrow())
                .isEqualByComparingTo("383285000000");
        assertThat(result.get(StatementType.BALANCE_SHEET).get(Frequency.QUARTERLY).value("TotalAssets", LocalDate.parse("2024-06-30")).orElseThrow())
                .isEqualByComparingTo("331612000000");
        assertThat(server.getRequestCount()).isEqualTo(expectedChunks);
        assertThatThrownBy(() -> ticker.statements(Instruments.equity("MSFT"), types, frequencies))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("MSFT");
        assertThat(server.getRequestCount()).isEqualTo(expectedChunks);
    }

    @Test
    void statementsRejectsMismatchedEquityProof() {
        var ticker = yf.ticker("AAPL");

        assertThatThrownBy(() -> ticker.statements(Instruments.equity("MSFT"), StatementType.INCOME, Frequency.ANNUAL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MSFT")
                .hasMessageContaining("AAPL");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void sharesOutstandingUsesTheEquityProofAndRejectsAMismatch() {   // batch E/1, item 4
        var ticker = yf.ticker("AAPL");
        var equity = Instruments.equity("AAPL");

        var points = ticker.sharesOutstanding(equity, Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L));

        assertThat(points).hasSize(63);
        assertThatThrownBy(() -> ticker.sharesOutstanding(Instruments.equity("MSFT"), Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MSFT")
                .hasMessageContaining("AAPL");
    }

    @Test
    void sharesOutstandingDefaultWindowUsesTheEquityProof() {   // batch E/1, item 4
        var ticker = yf.ticker("AAPL");
        var equity = Instruments.equity("AAPL");

        var points = ticker.sharesOutstanding(equity);

        assertThat(points).hasSize(63);
        assertThatThrownBy(() -> ticker.sharesOutstanding(Instruments.equity("MSFT")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MSFT")
                .hasMessageContaining("AAPL");
    }

    @Test
    void valuationHistoryIsQuarterlyByDefaultAndTakesAFrequency() throws Exception {   // batch E/2
        var ticker = yf.ticker("AAPL");
        var equity = Instruments.equity("AAPL");

        var quarterly = ticker.valuationHistory(equity);
        var annual = ticker.valuationHistory(equity, Frequency.ANNUAL);

        assertThat(quarterly).hasSize(5);
        assertThat(quarterly.getLast().asOf()).isEqualTo(LocalDate.parse("2026-06-30"));
        assertThat(annual).hasSize(4);
        assertThat(annual.getLast().asOf()).isEqualTo(LocalDate.parse("2025-09-30"));
        assertThat(server.takeRequest().getRequestUrl().queryParameter("type")).startsWith("quarterly");
        assertThat(server.takeRequest().getRequestUrl().queryParameter("type")).startsWith("annual");
    }

    @Test
    void valuationHistoryRejectsAProofForAnotherSymbol() {   // batch E/2
        assertThatThrownBy(() -> yf.ticker("AAPL").valuationHistory(Instruments.equity("MSFT")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MSFT")
                .hasMessageContaining("AAPL");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void historyOverloadsAndDividendsAndSplits() throws Exception {
        var ticker = yf.ticker("AAPL");

        assertThat(ticker.history(Range.ONE_MONTH, Interval.ONE_DAY).bars()).hasSize(3527);
        var monthly = server.takeRequest().getRequestUrl();
        assertThat(monthly.queryParameter("range")).isEqualTo("1mo");
        assertThat(monthly.queryParameter("interval")).isEqualTo("1d");

        ticker.history(Instant.ofEpochSecond(1000), Instant.ofEpochSecond(2000), Interval.ONE_DAY);
        var window = server.takeRequest().getRequestUrl();
        assertThat(window.queryParameter("period1")).isEqualTo("1000");
        assertThat(window.queryParameter("period2")).isEqualTo("2000");

        assertThat(ticker.dividends()).first().satisfies(d -> assertThat(d.amount()).isEqualByComparingTo("921773280000"));
        // Range.MAX goes out as an explicit period from 1900, not as range=max (D1).
        var full = server.takeRequest().getRequestUrl();
        assertThat(full.queryParameter("range")).isNull();
        assertThat(full.queryParameter("period1")).isEqualTo("-2208988800");
        assertThat(ticker.splits()).first().satisfies(s -> assertThat(s.ratio()).isEqualTo("1:8"));
    }

    @Test
    void historyQueryWithPrePostAndEventsReachesTheWire() throws Exception {
        var ticker = yf.ticker("AAPL");

        ticker.history(HistoryQuery.of(Interval.ONE_HOUR)
                .range(Range.FIVE_DAYS)
                .includePrePost(true)
                .events(EventType.DIVIDENDS)
                .build());

        var url = server.takeRequest().getRequestUrl();
        assertThat(url.queryParameter("interval")).isEqualTo("1h");
        assertThat(url.queryParameter("range")).isEqualTo("5d");
        assertThat(url.queryParameter("includePrePost")).isEqualTo("true");
        assertThat(url.queryParameter("events")).isEqualTo("div");
    }

    @Test
    void newsIsTheSymbolsNewsStream() throws Exception {
        var news = yf.ticker("AAPL").news();

        assertThat(news).hasSize(10);
        assertThat(news.getFirst().title()).startsWith("Sandisk Sinks 12% as Bernstein Warns Memory Prices");
        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getRequestUrl().encodedPath()).as("the news gateway sits at the host root").isEqualTo("/");
        String body = request.getBody().readUtf8();
        assertThat(body).as("the news tab by default").contains("\"slug\":\"list=finance-US-en-US-ticker-news\"");
        assertThat(body).as("ten items by default").contains("\"first\":10").contains("\"tickerSymbol\":[\"AAPL\"]");
    }

    @Test
    void newsTakesATabAndACount() throws Exception {
        var releases = yf.ticker("AAPL").news(NewsTab.PRESS_RELEASES, 3);

        assertThat(releases).hasSize(3);
        assertThat(releases.get(2).provider().name()).isEqualTo("GlobeNewswire");
        String body = server.takeRequest().getBody().readUtf8();
        assertThat(body).contains("\"slug\":\"list=finance-US-en-US-ticker-pressrelease\"").contains("\"first\":3");
    }

    @Test
    void newsPastTheFirstPageAsksForTheNextOne() throws Exception {
        var news = yf.ticker("AAPL").news(NewsTab.NEWS, 30);

        assertThat(news).as("the dispatcher serves one page of ten, then an empty one").hasSize(10);
        assertThat(server.getRequestCount()).isEqualTo(2);
        server.takeRequest();
        assertThat(server.takeRequest().getBody().readUtf8()).as("the second request carries the first page's cursor")
                .contains("\"after\":\"eyJ").contains("\"first\":50");
    }

    @Test
    void newsIsEmptyForAnUnknownSymbol() {
        assertThat(yf.ticker(YahooDispatcher.UNKNOWN).news()).isEmpty();
    }
}
