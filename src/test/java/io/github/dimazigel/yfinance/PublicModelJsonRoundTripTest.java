package io.github.dimazigel.yfinance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonValue;
import io.github.dimazigel.yfinance.batch.Batch;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.calendar.EarningsEvent;
import io.github.dimazigel.yfinance.calendar.SplitEvent;
import io.github.dimazigel.yfinance.detail.CryptoDetail;
import io.github.dimazigel.yfinance.detail.EquityDetail;
import io.github.dimazigel.yfinance.detail.EtfDetail;
import io.github.dimazigel.yfinance.detail.FundDetail;
import io.github.dimazigel.yfinance.detail.MutualFundDetail;
import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.LookupType;
import io.github.dimazigel.yfinance.enums.PredefinedScreen;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.enums.SectorKey;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.exception.YFAuthException;
import io.github.dimazigel.yfinance.exception.YFError;
import io.github.dimazigel.yfinance.exception.YFRateLimitException;
import io.github.dimazigel.yfinance.exception.YFTransportException;
import io.github.dimazigel.yfinance.exception.YFinanceException;
import io.github.dimazigel.yfinance.fundamentals.AnalystRating;
import io.github.dimazigel.yfinance.fundamentals.FinancialStatement;
import io.github.dimazigel.yfinance.fundamentals.SharesOutstanding;
import io.github.dimazigel.yfinance.fundamentals.ValuationMeasures;
import io.github.dimazigel.yfinance.instrument.Crypto;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.Fund;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.instrument.IntradayTraded;
import io.github.dimazigel.yfinance.instrument.MutualFund;
import io.github.dimazigel.yfinance.instrument.Quoted;
import io.github.dimazigel.yfinance.market.CapitalGain;
import io.github.dimazigel.yfinance.market.Dividend;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.OptionChain;
import io.github.dimazigel.yfinance.market.PriceBarResampler;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.market.Split;
import io.github.dimazigel.yfinance.news.NewsItem;
import io.github.dimazigel.yfinance.screener.EquityScreenField;
import io.github.dimazigel.yfinance.screener.EtfScreenField;
import io.github.dimazigel.yfinance.screener.FundScreenField;
import io.github.dimazigel.yfinance.screener.ScreenField;
import io.github.dimazigel.yfinance.screener.ScreenOptions;
import io.github.dimazigel.yfinance.screener.ScreenQuery;
import io.github.dimazigel.yfinance.screener.ScreenResult;
import io.github.dimazigel.yfinance.search.LookupQuote;
import io.github.dimazigel.yfinance.search.SearchResult;
import io.github.dimazigel.yfinance.sector.Industry;
import io.github.dimazigel.yfinance.sector.Sector;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.JsonMappers;
import io.github.dimazigel.yfinance.testsupport.YahooDispatcher;
import io.github.dimazigel.yfinance.valueobject.Isin;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestInstance;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JSON guarantee (design D17): every type the facade returns writes through a consumer Jackson 3
 * {@code JsonMapper} and reads back into an equal value, on {@link JsonMappers#DEFAULT} and {@link JsonMappers#STRICT}.
 *
 * <p>The covered set is discovered, not listed: a walk from the generic return types of every public method of
 * {@link YFinance}, {@link Ticker} and {@link Tickers}. Every covered record must be reached by a sample, so a new
 * public result type fails here until it has one. Lives in the root package for {@code YFinance.fromApis}.
 *
 * <p>Walk rules (D17 is silent on them): a type variable resolves to its bound, and an unbounded one (the caller-chosen
 * {@code T} of {@link Tickers#fetch}, a record's own {@code T}) is skipped — its argument is walked where the type is
 * parameterised. A type with a {@link JsonValue} method is replaced by that method's return type, in the type walk and
 * in the sample walk alike: {@code YFinanceException} becomes {@link YFError} (D15), {@code Symbol} and {@code Isin}
 * become {@code String}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PublicModelJsonRoundTripTest {

    private static final String LIBRARY = "io.github.dimazigel.yfinance";

    /** What D17 leaves out of the guarantee, each with its reason. The walk stops at these types. */
    private static final List<Exclusion> EXCLUDED = List.of(
            Exclusion.inPackage(LIBRARY + ".http", "configuration records and InMemoryCookieJar, not results"),
            Exclusion.inPackage(LIBRARY + ".logging", "log support, not results"),
            Exclusion.of(ScreenQuery.class, "a screen input"),
            Exclusion.of(ScreenOptions.class, "a screen input"),
            Exclusion.of(ScreenField.class, "a screen input"),
            Exclusion.of(EquityScreenField.class, "a screen input"),
            Exclusion.of(FundScreenField.class, "a screen input"),
            Exclusion.of(EtfScreenField.class, "a screen input"),
            Exclusion.of(HistoryQuery.class, "a history input"),
            Exclusion.of(FundDetail.class,
                    "not a declared polymorphic type (D13); no result declares it, its nested records are covered"
                            + " through EtfDetail and MutualFundDetail"),
            Exclusion.of(PriceBarResampler.class, "not a record"),
            Exclusion.of(YFinance.class, "the facade (create, withConcurrency), not a result"),
            Exclusion.of(Ticker.class, "the facade (ticker), not a result"),
            Exclusion.of(Tickers.class, "the facade (tickers, withConcurrency), not a result"));

    private static final List<JsonMapper> MAPPERS = List.of(JsonMappers.DEFAULT, JsonMappers.STRICT);

    private MockWebServer server;
    private List<Sample> samples;

    @BeforeAll
    void fetchSamples() throws Exception {
        server = new MockWebServer();
        server.start();
        server.setDispatcher(new YahooDispatcher());
        samples = samples(YFinance.fromApis(Fixtures.apis(server)));
    }

    @AfterAll
    void shutDown() throws Exception {
        server.shutdown();
    }

    // ---- discover (section 9 JSON item 1)

    @Test
    void coveredTypesAreDiscoveredFromTheFacade() {
        assertThat(covered()).contains(Equity.class, PriceHistory.class, YFError.class, Outcome.Failed.class)
                .doesNotContain(HistoryQuery.class, YFinanceException.class, Ticker.class, Symbol.class)
                .allSatisfy(type -> assertThat(type.getPackageName()).doesNotContain(".internal"));
    }

    // ---- coverage (item 3)

    @Test
    void everyCoveredTypeIsReachedByASample() {
        assertThat(reachedRecordClasses(samples)).containsExactlyInAnyOrderElementsOf(coveredRecordClasses());
    }

    // ---- round trip (item 4)

    @TestFactory
    Stream<DynamicTest> everyResultRoundTripsOnDefaultAndStrictMappers() {
        return samples.stream().flatMap(sample -> MAPPERS.stream().map(mapper -> DynamicTest.dynamicTest(
                sample.name() + (mapper == JsonMappers.STRICT ? " (strict)" : " (default)"),
                () -> sample.roundTrip(mapper))));
    }

    // ---- annotations (item 5)

    @Test
    void sealedTypesCarryTypeInfoCoveringTheirPermits() {
        // P14: the tier interfaces are checked explicitly; no facade returns them, so the walk never meets them.
        Set<Class<?>> sealed = Stream.concat(covered().stream().filter(Class::isSealed),
                        Stream.of(Fund.class, Quoted.class, IntradayTraded.class))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertThat(sealed).as("D13 primary branch (Task 15): nothing is exempt")
                .containsExactlyInAnyOrder(Instrument.class, Outcome.class, Fund.class, Quoted.class, IntradayTraded.class);

        for (Class<?> type : sealed) {
            assertThat(type.getAnnotation(JsonTypeInfo.class)).as("@JsonTypeInfo on %s", type.getName()).isNotNull();
            JsonSubTypes subTypes = type.getAnnotation(JsonSubTypes.class);
            assertThat(subTypes).as("@JsonSubTypes on %s", type.getName()).isNotNull();
            assertThat(Arrays.stream(subTypes.value()).map(JsonSubTypes.Type::value))
                    .as("@JsonSubTypes of %s cover its permits", type.getName())
                    .contains(type.getPermittedSubclasses());
        }
    }

    // ---- the type walk

    private static Set<Class<?>> covered() {
        Set<Class<?>> covered = new LinkedHashSet<>();
        Deque<Type> pending = new ArrayDeque<>();
        for (Class<?> facade : List.of(YFinance.class, Ticker.class, Tickers.class)) {
            for (Method method : facade.getDeclaredMethods()) {
                if (Modifier.isPublic(method.getModifiers()) && !method.isSynthetic()
                        && method.getReturnType() != void.class) {
                    pending.add(method.getGenericReturnType());
                }
            }
        }
        Set<Type> seen = new HashSet<>();
        while (!pending.isEmpty()) {
            Type type = pending.pop();
            if (seen.add(type)) {
                walkType(type, covered, pending);
            }
        }
        return covered;
    }

    private static void walkType(Type type, Set<Class<?>> covered, Deque<Type> pending) {
        switch (type) {
            case ParameterizedType parameterized -> {
                pending.add(parameterized.getRawType());
                pending.addAll(Arrays.asList(parameterized.getActualTypeArguments()));
            }
            case TypeVariable<?> variable -> Arrays.stream(variable.getBounds())
                    .filter(bound -> bound != Object.class)
                    .forEach(pending::add);
            case Class<?> cls -> walkClass(cls, covered, pending);
            default -> throw new AssertionError("unexpected type in a facade signature: " + type);
        }
    }

    private static void walkClass(Class<?> cls, Set<Class<?>> covered, Deque<Type> pending) {
        if (cls.isPrimitive() || !cls.getName().startsWith(LIBRARY + ".")) {
            if (cls.isArray() || !(cls.isPrimitive() || isJdkLeaf(cls) || isJdkContainer(cls))) {
                throw new AssertionError("unexpected non-library type in a result: " + cls.getName());
            }
            return;   // a JDK leaf, or a container whose arguments the ParameterizedType case walked
        }
        if (EXCLUDED.stream().anyMatch(e -> e.matches(cls))) {
            return;
        }
        if (cls.getName().startsWith(LIBRARY + ".internal.")) {
            throw new AssertionError("an internal type is reachable from the facade: " + cls.getName());
        }
        Optional<Method> jsonValue = jsonValueMethod(cls);
        if (jsonValue.isPresent()) {
            pending.add(jsonValue.get().getGenericReturnType());
        } else if (cls.isRecord()) {
            covered.add(cls);
            Arrays.stream(cls.getRecordComponents()).map(RecordComponent::getGenericType).forEach(pending::add);
        } else if (cls.isSealed()) {
            covered.add(cls);
            pending.addAll(Arrays.asList(cls.getPermittedSubclasses()));
        } else if (cls.isEnum()) {
            covered.add(cls);
        } else {
            throw new AssertionError("a result type that is no record, sealed type or enum: " + cls.getName());
        }
    }

    private static boolean isJdkLeaf(Class<?> cls) {
        return cls == String.class || cls == Boolean.class || Number.class.isAssignableFrom(cls)
                || cls.getPackageName().equals("java.time") || cls == java.net.URI.class
                || cls == java.util.Currency.class;
    }

    private static boolean isJdkContainer(Class<?> cls) {
        return cls == Optional.class || cls == List.class || cls == Map.class;
    }

    private static Optional<Method> jsonValueMethod(Class<?> cls) {
        return Arrays.stream(cls.getMethods()).filter(m -> m.isAnnotationPresent(JsonValue.class)).findFirst();
    }

    private static Set<Class<?>> coveredRecordClasses() {
        return covered().stream().filter(Class::isRecord).collect(Collectors.toSet());
    }

    // ---- the sample walk

    private static Set<Class<?>> reachedRecordClasses(List<Sample> samples) {
        Set<Class<?>> reached = new HashSet<>();
        samples.forEach(sample -> reach(sample.value(), reached));
        return reached;
    }

    private static void reach(Object value, Set<Class<?>> reached) {
        Optional<Method> jsonValue = jsonValueMethod(value.getClass());
        if (jsonValue.isPresent()) {
            reach(invoke(jsonValue.get(), value), reached);
        } else if (value instanceof Optional<?> optional) {
            optional.ifPresent(v -> reach(v, reached));
        } else if (value instanceof Collection<?> collection) {
            collection.forEach(v -> reach(v, reached));
        } else if (value instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                reach(k, reached);
                reach(v, reached);
            });
        } else if (value instanceof Record) {
            reached.add(value.getClass());   // walk every instance: a later one may carry what this one lacks
            for (RecordComponent component : value.getClass().getRecordComponents()) {
                reach(invoke(component.getAccessor(), value), reached);
            }
        }
    }

    private static Object invoke(Method method, Object target) {
        try {
            method.setAccessible(true);
            return method.invoke(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(method + " on " + target.getClass().getName(), e);
        }
    }

    // ---- samples

    /**
     * One sample per facade family, fetched over the captures (section 9 JSON items 2 and 7). Built by hand: the
     * {@code Skipped} and {@code Failed} wrappers, the exceptions Yahoo cannot be made to produce offline (transport,
     * rate limit, auth) and one {@code CapitalGain} (no capture carries a {@code capitalGains} event, Task 1 I1).
     */
    private static List<Sample> samples(YFinance yf) {
        List<Sample> samples = new ArrayList<>();
        // TTE.PA: an equity whose row carries an announced dividend (CorporateAction); BAC-PL and RELIANCE.NS: equities
        // without market cap (empty Optionals); ^BSESN: an index without volume; APC.SG: an Unclassified
        Batch<Instrument> instruments = yf.instruments(symbols("AAPL", "SPY", "VFIAX", "^GSPC", "BTC-USD", "EURUSD=X",
                "ES=F", "BAC-PL", "RELIANCE.NS", "^BSESN", "APC.SG", "TTE.PA", YahooDispatcher.UNKNOWN));
        samples.add(new Sample("instruments", new TypeReference<Batch<Instrument>>() {}, instruments));
        samples.add(new Sample("instruments as Equity", new TypeReference<Batch<Equity>>() {},
                yf.instruments(symbols("AAPL", "SPY"), Equity.class)));
        samples.add(new Sample("listings", new TypeReference<Batch<Instrument>>() {},
                yf.listings(Isin.of("US0378331005"))));
        Ticker aaplTicker = yf.ticker("AAPL");
        samples.add(new Sample("ticker instrument", new TypeReference<Instrument>() {}, aaplTicker.instrument()));
        samples.add(new Sample("ticker symbol", new TypeReference<Symbol>() {}, aaplTicker.symbol()));
        samples.add(new Sample("tickers symbols", new TypeReference<List<Symbol>>() {},
                yf.tickers("AAPL", "SPY").symbols()));

        // the tier interfaces no facade returns (section 9 JSON item 6, D13 primary branch)
        List<Instrument> values = instruments.values();
        samples.add(new Sample("tier Quoted", new TypeReference<List<Quoted>>() {}, only(values, Quoted.class)));
        samples.add(new Sample("tier Fund", new TypeReference<List<Fund>>() {}, only(values, Fund.class)));
        samples.add(new Sample("tier IntradayTraded", new TypeReference<List<IntradayTraded>>() {},
                only(values, IntradayTraded.class)));

        Equity aapl = aaplTicker.as(Equity.class);
        samples.add(new Sample("ticker as Equity", new TypeReference<Equity>() {}, aapl));
        samples.add(new Sample("equity details", new TypeReference<Batch<EquityDetail>>() {},
                yf.equityDetails(List.of(aapl))));
        samples.add(new Sample("etf details", new TypeReference<Batch<EtfDetail>>() {},
                yf.etfDetails(List.of(yf.ticker("SPY").as(Etf.class)))));
        samples.add(new Sample("mutual fund details", new TypeReference<Batch<MutualFundDetail>>() {},
                yf.mutualFundDetails(List.of(yf.ticker("VFIAX").as(MutualFund.class)))));
        samples.add(new Sample("crypto details", new TypeReference<Batch<CryptoDetail>>() {},
                yf.cryptoDetails(List.of(yf.ticker("BTC-USD").as(Crypto.class)))));

        Batch<PriceHistory> histories = yf.histories(symbols("AAPL", "VFIAX", YahooDispatcher.UNKNOWN,
                YahooDispatcher.COARSE), Range.MAX, Interval.ONE_DAY);
        samples.add(new Sample("histories", new TypeReference<Batch<PriceHistory>>() {}, histories));
        samples.add(new Sample("intraday history", new TypeReference<PriceHistory>() {},
                aaplTicker.history(Range.FIVE_DAYS, Interval.SIXTY_MINUTES)));
        PriceHistory vfiax = histories.get(Symbol.of("VFIAX")).orElseThrow().orElseThrow();
        samples.add(new Sample("history with a capital gain", new TypeReference<PriceHistory>() {},
                new PriceHistory(vfiax.metadata(), vfiax.bars(), vfiax.dividends(), vfiax.splits(),
                        List.of(new CapitalGain(vfiax.dividends().getLast().date(), new BigDecimal("1.2345"))))));
        samples.add(new Sample("dividends", new TypeReference<List<Dividend>>() {}, aaplTicker.dividends()));
        samples.add(new Sample("splits", new TypeReference<List<Split>>() {}, aaplTicker.splits()));

        samples.add(new Sample("statements", new TypeReference<Batch<FinancialStatement>>() {},
                yf.statements(List.of(aapl), StatementType.INCOME, Frequency.ANNUAL)));
        samples.add(new Sample("statements by type and frequency",
                new TypeReference<Batch<Map<StatementType, Map<Frequency, FinancialStatement>>>>() {},
                yf.statements(List.of(aapl), Set.of(StatementType.INCOME, StatementType.BALANCE_SHEET,
                        StatementType.CASH_FLOW), Set.of(Frequency.ANNUAL, Frequency.QUARTERLY))));
        samples.add(new Sample("options", new TypeReference<Batch<Optional<OptionChain>>>() {},
                yf.options(symbols("AAPL", "EURUSD=X", YahooDispatcher.UNKNOWN))));
        samples.add(new Sample("all options", new TypeReference<Batch<List<OptionChain>>>() {},
                yf.allOptions(symbols("PLUG", "EURUSD=X", YahooDispatcher.UNKNOWN))));
        samples.add(new Sample("earnings dates", new TypeReference<Batch<List<EarningsEvent>>>() {},
                yf.earningsDates(symbols("TTE.PA", "SPY", "AAPL", "VOD.L", "1299.HK", "RELIANCE.NS"),
                        Instant.parse("2026-06-01T00:00:00Z"), Instant.parse("2027-07-01T00:00:00Z"))));
        samples.add(new Sample("split calendar", new TypeReference<List<SplitEvent>>() {},
                yf.splitCalendar(LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 5))));
        samples.add(new Sample("shares outstanding", new TypeReference<List<SharesOutstanding>>() {},
                yf.sharesOutstanding(aapl, Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L))));
        samples.add(new Sample("valuation history", new TypeReference<List<ValuationMeasures>>() {},
                yf.valuationHistory(aapl, Frequency.QUARTERLY)));
        samples.add(new Sample("news", new TypeReference<List<NewsItem>>() {}, aaplTicker.news()));
        samples.add(new Sample("analyst ratings", new TypeReference<List<AnalystRating>>() {}, aaplTicker.topAnalysts(aapl)));
        samples.add(new Sample("search", new TypeReference<SearchResult>() {}, yf.search("apple")));
        samples.add(new Sample("lookup", new TypeReference<List<LookupQuote>>() {},
                yf.lookup("apple", LookupType.ALL)));
        samples.add(new Sample("sector", new TypeReference<Sector>() {}, yf.sector(SectorKey.TECHNOLOGY)));
        samples.add(new Sample("industry", new TypeReference<Industry>() {}, yf.industry("semiconductors")));
        samples.add(new Sample("predefined screen", new TypeReference<ScreenResult>() {},
                yf.screen(PredefinedScreen.DAY_GAINERS)));
        samples.add(new Sample("equity screen", new TypeReference<ScreenResult>() {},
                yf.screenEquities(ScreenQuery.gt(EquityScreenField.INTRADAYMARKETCAP, 100_000_000_000L))));
        samples.add(new Sample("ETF screen", new TypeReference<ScreenResult>() {},
                yf.screenEtfs(ScreenQuery.eq(EtfScreenField.REGION, "us"))));
        samples.add(new Sample("fund screen", new TypeReference<ScreenResult>() {},
                yf.screenFunds(ScreenQuery.gte(FundScreenField.PERFORMANCERATINGOVERALL, 4))));

        samples.add(new Sample("skipped and failed outcomes", new TypeReference<Batch<Instrument>>() {},
                new Batch<>(Stream.concat(skippedForEveryReason(), failedForEveryKind(yf, histories)).toList())));
        return samples;
    }

    private static Stream<Outcome<Instrument>> skippedForEveryReason() {
        return Arrays.stream(SkipReason.values())
                .map(reason -> Outcome.skipped(Symbol.of("AAPL"), reason, "hand-built " + reason));
    }

    /**
     * One {@code Failed} per {@link YFError.Kind}. HTTP, DATA, MISSING_DATA, SKIPPED, CLASS_MISMATCH and
     * GRANULARITY_MISMATCH are what the facade throws or fails with over the captures; TRANSPORT, RATE_LIMIT and AUTH
     * are built by hand, with and without their optional parts.
     */
    private static Stream<Outcome<Instrument>> failedForEveryKind(YFinance yf, Batch<PriceHistory> histories) {
        Symbol aapl = Symbol.of("AAPL");
        List<YFinanceException> errors = List.of(
                new YFTransportException("Connection reset on /v8/finance/chart/AAPL", "/v8/finance/chart/AAPL",
                        new IOException("Connection reset")),
                new YFTransportException("Connection reset", null, new IOException("Connection reset")),
                new YFRateLimitException("Rate limited by Yahoo", Duration.ofSeconds(30)),
                new YFRateLimitException("Rate limited by Yahoo"),
                new YFAuthException("Yahoo rejected the crumb"),
                thrown(() -> yf.screen(PredefinedScreen.DAY_LOSERS)),   // the predefined-screen "Not Found" 404
                yf.tickers("AAPL").fetch(ticker -> null).failed().getFirst().error(),   // a fetcher returning null
                thrown(() -> yf.industry("no-such-industry")),
                thrown(() -> yf.ticker(YahooDispatcher.UNKNOWN).instrument()),
                thrown(() -> yf.ticker("AAPL").as(Etf.class)),
                histories.failed().getFirst().error());   // C1: coarse bars under interval=1d
        assertThat(errors).extracting(e -> e.toError().kind()).as("one Failed per YFError kind")
                .containsAll(Arrays.asList(YFError.Kind.values()));
        return errors.stream().map(error -> Outcome.failed(aapl, error));
    }

    private static YFinanceException thrown(Runnable call) {
        try {
            call.run();
        } catch (YFinanceException e) {
            return e;
        }
        throw new AssertionError("expected the call to throw");
    }

    private static <T> List<T> only(List<Instrument> instruments, Class<T> tier) {
        return instruments.stream().filter(tier::isInstance).map(tier::cast).toList();
    }

    private static List<Symbol> symbols(String... symbols) {
        return Arrays.stream(symbols).map(Symbol::of).toList();
    }

    // ---- types

    private record Exclusion(Predicate<Class<?>> matcher, String what, String reason) {

        static Exclusion of(Class<?> type, String reason) {
            return new Exclusion(cls -> cls == type, type.getName(), reason);
        }

        static Exclusion inPackage(String packageName, String reason) {
            return new Exclusion(cls -> cls.getPackageName().equals(packageName), packageName + ".*", reason);
        }

        boolean matches(Class<?> cls) {
            return matcher.test(cls);
        }
    }

    private record Sample(String name, TypeReference<?> type, Object value) {

        /**
         * Equal after the round trip. A value holding an exception is compared piecewise, because exceptions have
         * identity {@code equals} (D17); everything else must also be {@code equals} as a whole.
         *
         * <p>The value is written untyped, as a consumer writes it ({@code writeValueAsString(value)}, no declared
         * type), and read back with its declared type: erasure hides {@code Outcome.Ok<T>.value}'s and every list
         * element's declared type from the writer, so only the untyped write proves that the discriminators are
         * written from the value itself (D13, {@code EXISTING_PROPERTY}). The write with the declared type must
         * produce the same JSON.
         */
        void roundTrip(JsonMapper mapper) {
            String json = mapper.writeValueAsString(value);
            assertThat(mapper.writerFor(type).writeValueAsString(value))
                    .as("%s written with its declared type equals the untyped write", name)
                    .isEqualTo(json);
            Object back = mapper.readValue(json, type);
            assertEquivalent(name, value, back);
            if (!holdsAnException(value)) {
                assertThat(back.equals(value)).as("%s equals what was written", name).isTrue();
            }
        }
    }

    /** Walks both values in step; leaves compare with {@code equals}, exceptions piecewise. */
    private static void assertEquivalent(String path, Object expected, Object actual) {
        assertThat(actual).as(path).isNotNull();
        switch (expected) {
            case YFinanceException error -> assertSameError(path, error, actual);
            case Optional<?> optional -> {
                assertThat(actual).as(path).isInstanceOf(Optional.class);
                Optional<?> other = (Optional<?>) actual;
                assertThat(other.isPresent()).as("%s present", path).isEqualTo(optional.isPresent());
                optional.ifPresent(v -> assertEquivalent(path + ".get", v, other.orElseThrow()));
            }
            case List<?> list -> {
                assertThat(actual).as(path).isInstanceOf(List.class);
                List<?> other = (List<?>) actual;
                assertThat(other).as("%s size", path).hasSameSizeAs(list);
                for (int i = 0; i < list.size(); i++) {
                    assertEquivalent(path + "[" + i + "]", list.get(i), other.get(i));
                }
            }
            case Map<?, ?> map -> {
                assertThat(actual).as(path).isInstanceOf(Map.class);
                Map<?, ?> other = (Map<?, ?>) actual;
                assertThat(other.keySet()).as("%s keys", path).isEqualTo(map.keySet());
                map.forEach((k, v) -> assertEquivalent(path + "[" + k + "]", v, other.get(k)));
            }
            case Record record when jsonValueMethod(record.getClass()).isEmpty() -> {
                assertThat(actual.getClass()).as("%s class", path).isEqualTo(record.getClass());
                for (RecordComponent component : record.getClass().getRecordComponents()) {
                    assertEquivalent(path + "." + component.getName(), invoke(component.getAccessor(), record),
                            invoke(component.getAccessor(), actual));
                }
            }
            default -> assertThat(actual).as(path).isEqualTo(expected);
        }
    }

    /** D17: class, message, {@code isRetryable()} and every typed accessor the exception declares. */
    private static void assertSameError(String path, YFinanceException expected, Object actual) {
        assertThat(actual.getClass()).as("%s class", path).isEqualTo(expected.getClass());
        YFinanceException other = (YFinanceException) actual;
        assertThat(other.getMessage()).as("%s message", path).isEqualTo(expected.getMessage());
        assertThat(other.isRetryable()).as("%s retryable", path).isEqualTo(expected.isRetryable());
        Arrays.stream(expected.getClass().getMethods())
                .filter(m -> m.getDeclaringClass().getPackageName().equals(YFinanceException.class.getPackageName()))
                .filter(m -> m.getParameterCount() == 0 && !Modifier.isStatic(m.getModifiers()))
                .forEach(accessor -> assertThat(invoke(accessor, other)).as("%s.%s()", path, accessor.getName())
                        .isEqualTo(invoke(accessor, expected)));
    }

    private static boolean holdsAnException(Object value) {
        return switch (value) {
            case YFinanceException e -> true;
            case Optional<?> optional -> optional.map(PublicModelJsonRoundTripTest::holdsAnException).orElse(false);
            case Collection<?> collection -> collection.stream().anyMatch(PublicModelJsonRoundTripTest::holdsAnException);
            case Map<?, ?> map -> map.values().stream().anyMatch(PublicModelJsonRoundTripTest::holdsAnException);
            case Record record -> Arrays.stream(record.getClass().getRecordComponents())
                    .anyMatch(c -> holdsAnException(invoke(c.getAccessor(), record)));
            default -> false;
        };
    }
}
