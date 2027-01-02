# yfinance-java

[![Build](https://github.com/dimazigel/yfinance-java/actions/workflows/build.yml/badge.svg)](https://github.com/dimazigel/yfinance-java/actions/workflows/build.yml)

A type-safe **Java 21** reimplementation of the Python
[`yfinance`](https://github.com/ranaroussi/yfinance) library, built on
**OpenFeign 13** / OkHttp 5 / Jackson 3 and **Gradle 9**.

It talks to Yahoo Finance's (undocumented) JSON endpoints and exposes the data as immutable
**records** whose types state what Yahoo guarantees for each kind of instrument: an `Equity` has a
non-null `valuation()`, an `Index` has no such field, and anything Yahoo only sometimes reports —
an equity's market cap included — is an `Optional`. Values use specific types — `BigDecimal` for money, `Instant`/`LocalDate`/`ZoneId` for
time, `java.net.URI` for URLs, and value records like `Symbol` and `QuoteCurrency`. Package root:
`io.github.dimazigel.yfinance`.

**Requires Java 21+.** No framework dependencies — plain library, safe to use from Spring, Quarkus,
or a bare `main`.

## Quick start

```java
try (var yf = YFinance.create()) { // cookie+crumb handshake; close() releases the HTTP client
    Ticker aapl = yf.ticker("AAPL");

    // One snapshot; the sealed hierarchy makes the switch exhaustive without a default.
    Instrument instrument = aapl.instrument();
    String line = switch (instrument) {
        case Equity e -> e.symbol() + " market cap " + e.valuation().marketCap().map(Object::toString).orElse("n/a");
        case Etf etf -> etf.symbol() + " YTD " + etf.ytdReturn();
        case MutualFund mf -> mf.symbol() + " expense ratio " + mf.expenseRatio();
        case Index i -> i.symbol() + " " + i.core().price();
        case Crypto c -> c.symbol() + " circulating " + c.supply().circulating();
        case FxPair fx -> fx.symbol() + " " + fx.core().price();
        case Future f -> f.symbol() + " expires " + f.contract().expireDate();
        case Unclassified u -> u.symbol() + " not classified, missing " + u.missing();
    };

    Equity equity = aapl.as(Equity.class);      // YFClassMismatchException if AAPL were not an equity
    EquityDetail detail = yf.detail(equity);    // profile, statistics, financials, analysts, ownership
    PriceHistory history = aapl.history(Range.ONE_MONTH, Interval.ONE_DAY);
    List<Dividend> dividends = aapl.dividends();          // full-history corporate actions
    Optional<OptionChain> chain = aapl.options();          // empty when the instrument has no listed options
    FinancialStatement income = yf.statements(equity, StatementType.INCOME, Frequency.ANNUAL);
    Map<StatementType, Map<Frequency, FinancialStatement>> statements = yf.statements(equity,   // 4 requests
            Set.of(StatementType.INCOME, StatementType.BALANCE_SHEET, StatementType.CASH_FLOW), Set.of(Frequency.ANNUAL, Frequency.QUARTERLY));
    Optional<BigDecimal> revenue = income.latest(LineItem.TOTAL_REVENUE);   // most recent period; row(...) for all periods
    List<SharesOutstanding> shares = yf.sharesOutstanding(equity);   // default window: last 548 days
    List<ValuationMeasures> valuation = yf.valuationHistory(equity); // latest five quarter ends; (equity, Frequency.ANNUAL) for fiscal years
    List<AnalystRating> analysts = aapl.topAnalysts(equity); // each firm's rating and Yahoo's score of it
    List<NewsItem> news = aapl.news();                     // latest ten; news(NewsTab.PRESS_RELEASES, 20) picks tab and count

    SearchResult results = yf.search("apple");
    List<LookupQuote> lookup = yf.lookup("apple", LookupType.EQUITY);

    Sector tech = yf.sector(SectorKey.TECHNOLOGY);         // overview, performance, top companies and funds, industries
    Industry industry = yf.industry(detail.profile().industryKey());   // the equity's own industry page

    ScreenResult gainers = yf.screen(PredefinedScreen.DAY_GAINERS);    // typed instruments, one request
    ScreenResult largeUsTech = yf.screenEquities(ScreenQuery.and(
            ScreenQuery.eq(EquityScreenField.REGION, "us"),
            ScreenQuery.eq(EquityScreenField.SECTOR, "Technology"),
            ScreenQuery.gt(EquityScreenField.INTRADAYMARKETCAP, 100_000_000_000L)));
    Batch<Instrument> listings = yf.listings(Isin.of("US0378331005"));   // AAPL first, then its other exchanges

    List<EarningsEvent> earnings = aapl.earningsDates();   // past reports with EPS surprise, then the next date
}
```

`Ticker` methods return a value or throw. `as(Class)` throws `YFClassMismatchException` (carrying
the actual `AssetClass`) when the symbol is something else, including `Unclassified`; `instrument()`
throws `YFMissingDataException` for a symbol Yahoo does not know. `detail(...)` and
`statements(...)` take the instrument itself as proof of its class, so the compiler stops you from
asking for a company profile of an index or the income statement of an ETF. The instrument in hand
is the natural argument: `yf.detail(equity)`, `yf.detail(etf)`, `yf.detail(fund)`, `yf.detail(crypto)`
and `yf.statements(equity, type, frequency)` take it directly (one request each). The `Ticker`
forms do the same after checking that the proof is for the ticker's own symbol.

### Batches

Every `YFinance` batch call is N in → N out: one `Outcome` per input symbol, in input order, never
throwing for an individual symbol. Duplicates in the input yield duplicate outcomes; an empty input
makes no request.

```java
List<Symbol> symbols = Stream.of("AAPL", "SPY", "VFIAX", "BTC-USD", "NOSUCHSYMBOL").map(Symbol::of).toList();

Batch<Instrument> batch = yf.instruments(symbols);   // one request per 100 symbols
for (Outcome<Instrument> outcome : batch) {          // Batch is Iterable<Outcome<T>>
    switch (outcome) {
        case Outcome.Ok<Instrument> ok -> store(ok.value());
        case Outcome.Skipped<Instrument> s -> log.info("{} skipped: {} ({})", s.symbol(), s.reason(), s.detail());
        case Outcome.Failed<Instrument> f -> retryLater(f.symbol(), f.error());
    }
}
log.info(batch.summary());                           // "5 symbols: 4 ok, 1 skipped, 0 failed"
Map<Symbol, Instrument> bySymbol = batch.toMap();    // Ok values only, input order, first wins on a duplicate
List<Instrument> all = batch.orElseThrowAll();        // all-or-nothing: throws the first skip/failure
Batch<BigDecimal> prices = batch.map(i -> i.core().price());   // Skipped/Failed pass through retyped

Batch<Equity> equities = yf.instruments(symbols, Equity.class);   // others → Skipped(WRONG_ASSET_CLASS)
Batch<EquityDetail> details = yf.equityDetails(equities.values()); // one quoteSummary request each
// Classify once, then fetch details: 1 v7 request per 100 symbols + 1 quoteSummary per equity.
// tickers(symbols).fetch(t -> t.detail(t.as(Equity.class))) gives the same outcomes but costs two
// requests per symbol, because each as(...) classifies its symbol alone instead of in the batch.
Batch<PriceHistory> histories = yf.histories(symbols, Range.ONE_YEAR, Interval.ONE_DAY);
Batch<Optional<OptionChain>> chains = yf.options(symbols);
Batch<List<OptionChain>> allChains = yf.allOptions(symbols);      // every expiration, still one request per symbol
Batch<List<EarningsEvent>> dates = yf.earningsDates(symbols, from, to);   // one request per 200 symbols and 250 events
Batch<FinancialStatement> statements = yf.statements(equities.values(), StatementType.INCOME, Frequency.ANNUAL);
// Several statements per equity in as few timeseries requests as the key count allows
// (≤ 320 keys each; one per statement in practice; type → frequency → statement):
Batch<Map<StatementType, Map<Frequency, FinancialStatement>>> multi = yf.statements(equities.values(),
        Set.of(StatementType.INCOME, StatementType.CASH_FLOW), Set.of(Frequency.ANNUAL, Frequency.QUARTERLY));

// Fan out any Ticker call with bounded concurrency (virtual threads); a Ticker's non-answer
// (unknown symbol, wrong class for as(...), absent module) comes back as Skipped, not Failed:
Batch<List<Dividend>> dividends = yf.tickers("AAPL", "MSFT", "GOOG").withConcurrency(8).fetch(Ticker::dividends);
Batch<Equity> viaFetch = yf.tickers(symbols).fetch(t -> t.as(Equity.class));   // same outcomes as instruments(symbols, Equity.class)
```

`Outcome<T>` is sealed:

| Outcome | Meaning | Retry? |
|---|---|---|
| `Ok(symbol, value)` | the value | — |
| `Skipped(symbol, reason, detail)` | Yahoo answered, but there is nothing to return for this symbol | no |
| `Failed(symbol, error)` | a `YFinanceException`: no complete answer (transport), 429 after retries, another HTTP status (5xx after retries, 4xx), a failed auth handshake, or an answer the library cannot use | `isRetryable()`: yes for transport, 429 and HTTP 500/502/503/504; no for other 4xx/5xx statuses, auth and unusable data |

`SkipReason` is `UNKNOWN_SYMBOL` (not in Yahoo's quote response, or quoteSummary's own `Not Found`
answer for a detail), `INCOMPLETE` (Yahoo quotes it but leaves out a field every instrument has, as
for the money market fund SWVXX; `detail` names the fields), `WRONG_ASSET_CLASS`
(`instruments(symbols, Equity.class)` met an ETF),
`DOWNGRADED` (see below), `NOT_AVAILABLE_FOR_CLASS`, `MODULE_ABSENT` (a detail request lacked a
guaranteed module; `detail` names the fields) and `NO_DATA` (the chart or options endpoint answered
that it has no data for the symbol: unknown, delisted or never traded; `detail` is Yahoo's
description when it gave one, its code otherwise, or `Yahoo returned no option chain` when the
options endpoint answered with no result).
`Outcome.Failed.isRetryable()` is `error().isRetryable()` (see the error table below), so a queue
consumer can re-enqueue without an `instanceof` chain.
`Batch` is `Iterable<Outcome<T>>` and offers `outcomes()`, `stream()`, `values()` (the `Ok` values
only), `ok()`, `skipped()`, `failed()`, `allOk()`, `toMap()` (`Ok` values by symbol, input order,
first wins on a duplicate; skipped and failed symbols are absent), `orElseThrowAll()` (every value,
or the first non-`Ok` outcome's exception), `map(fn)` (transforms the `Ok` values, passes the rest
through), `get(symbol)` (first occurrence, a linear scan) and `summary()`; each `Outcome` has
`optional()`, `map(fn)` and `orElseThrow()` (`Skipped` throws `YFSkippedException`, a
`YFMissingDataException` carrying the `SkipReason`; `Failed` rethrows its error). The mapping is symmetric: `Tickers.fetch` turns a `YFSkippedException` or a
`YFClassMismatchException` thrown inside the fetcher back into `Skipped`, so `fetch(t -> t.as(Equity.class))`
skips for the same reasons as `instruments(symbols, Equity.class)`.

### Price history

`HistoryQuery` is the general price-history request: a `Range` **or** an explicit `[start, end)`
period, plus `includePrePost` and `events`. `Ticker.history(Range, Interval)` and
`Ticker.history(start, end, Interval)` are shorthand for the common cases and build one under the
hood; reach for `HistoryQuery` directly for pre/post bars, a subset of corporate-action events, or
an open-ended period.

```java
// Range form — same as ticker.history(Range.ONE_MONTH, Interval.ONE_DAY).
PriceHistory month = aapl.history(HistoryQuery.range(Range.ONE_MONTH, Interval.ONE_DAY));

// Explicit window, pre/post-market bars, dividends only (no splits/capital gains).
PriceHistory extended = aapl.history(HistoryQuery.of(Interval.ONE_HOUR)
        .period(Instant.now().minus(Duration.ofDays(5)), Instant.now())
        .includePrePost(true)
        .events(EventType.DIVIDENDS)
        .build());

// Batch backfill: the same explicit window for every symbol, one Outcome each.
Batch<PriceHistory> backfill = yf.histories(symbols,
        HistoryQuery.period(Instant.now().minus(Duration.ofDays(30)), Instant.now(), Interval.ONE_DAY));
```

`HistoryQuery.of(interval)` starts a builder; `range(...)` and `period(...)` are mutually exclusive
(each clears the other) and one of them is required before `build()`. An open-ended
`period(start)` (no `end`) resolves to "now" at request time, not at build time.

An explicit period holds the bars that begin in it (a `1d` or coarser bar when its first session opens)
and the events dated in it. Yahoo's answers hold more, and the library drops it: the latest price as
an extra row after an intraday window of the past, a bar or an event at `end`, and the last session's row
when `start` is after it. Two things to know:

- A bar that began before `start` stays when part of it may be in the window: the week `start` falls in,
  the day unless its session was over, an intraday bar (not at `30m`). Yahoo does not send the month
  `start` falls in, so a `1mo` history begins with the first month that starts in the window.
- The last bar can hold trades after `end`: a `1d` bar is the whole session, and a `1mo` bar the whole month.

`end` is an instant, so mind the zone: `2026-12-22T00:00:00Z` is the evening of the 21st in New York.

### Coming from Python yfinance

| Python `yfinance` | `yfinance-java` |
|---|---|
| `Ticker("AAPL").info` | `ticker.instrument()` (snapshot, typed by class) + `yf.detail(equity)` / `ticker.detail(equity)` (profile, statistics, analysts, ownership); two requests, because Yahoo's v7 quote and quoteSummary are two endpoints |
| `history(period="1mo", interval="1d")` | `ticker.history(Range.ONE_MONTH, Interval.ONE_DAY)`; `history(start, end, interval)` for a window; `history(HistoryQuery.of(interval)....build())` for `includePrePost`/`events` (see [Price history](#price-history)) |
| `history(auto_adjust=True)` (the Python default) | `ticker.history(...).adjusted()` — bars are raw OHLC + `adjClose` until you ask |
| `dividends` / `splits` / `actions` / `capital_gains` | `ticker.dividends()` / `ticker.splits()`; `history(...).dividends()` / `.splits()` / `.capitalGains()` on any fetched window |
| `corporate_actions` / `get_corporate_actions()` | `equity.corporateActions()` on the snapshot (`ticker.instrument()`, `yf.instruments(...)`, screener rows): the dividends and splits Yahoo shows as announced, each a `CorporateAction` (`type` `DIVIDEND` \| `SPLIT`, `date` — the ex-date for a dividend —, `amount`, `splitRatio`, `header`, `description`); empty when none is announced. Read from the v7 quote row, which carries the `corporateActions` module's list, so no extra request; on `Equity` only (a listing Yahoo serves without a field `Equity` requires, such as a thin regional listing without a financial currency, is `Unclassified` and has none) |
| `options` / `option_chain(date)` | `ticker.options()` → `Optional<OptionChain>` (nearest expiration; `expirationDates()` lists the rest), `ticker.options(expiration)` for one of them, `ticker.allOptions()` for all of them in one request |
| `financials` / `balance_sheet` / `cashflow` (+ `quarterly_*`, `ttm_*`) | `yf.statements(equity, StatementType.INCOME \| BALANCE_SHEET \| CASH_FLOW, Frequency.ANNUAL \| QUARTERLY \| TRAILING)`; several at once in as few requests as the key count allows (≤ 320 keys each): `yf.statements(equity, Set.of(...types), Set.of(...frequencies))` |
| `get_shares_full()` | `yf.sharesOutstanding(equity[, start, end])` / `ticker.sharesOutstanding(equity[, start, end])` — default window `[now - 548 days, now]` |
| `Ticker.valuation` | `yf.valuationHistory(equity[, Frequency])` / `ticker.valuationHistory(equity[, Frequency])` — typed rows per period end, without the "Current" column (current values are on `Equity` / `EquityDetail`) |
| `Tickers("AAPL MSFT")` / `download([...])` | `yf.instruments(symbols)` (one request per 100 symbols) / `yf.histories(symbols, range, interval)`; `yf.tickers(...).fetch(Ticker::...)` fans any call out (`tickers` takes strings or any `Collection<Symbol>`, a set included) |
| `Search("apple")` / `Lookup("apple")` | `yf.search("apple")` (`quotes()` + `news()`) / `yf.lookup("apple", LookupType.EQUITY)` |
| `screen("day_gainers")` / `screen(EquityQuery(...))` / `screen(FundQuery(...))` / `screen(ETFQuery(...))` | `yf.screen(PredefinedScreen.DAY_GAINERS)` / `yf.screenEquities(ScreenQuery...)` / `yf.screenFunds(ScreenQuery...)` / `yf.screenEtfs(ScreenQuery...)` — the result's quotes are typed `Instrument`s; `size`/`offset`/`sortField`/`sortAsc` are `ScreenOptions` |
| `Ticker.isin` (symbol → ISIN, from a third-party site) | not available: Yahoo does not serve a symbol's ISIN. The other direction is: `yf.listings(Isin.of("US0378331005"))` → every equity listing of that ISIN |
| `Sector("technology")` / `Industry("semiconductors")` | `yf.sector(SectorKey.TECHNOLOGY)` / `yf.industry("semiconductors")` — typed records in place of DataFrames; `info["sectorKey"]` / `info["industryKey"]` are `detail.profile().sectorKey()` / `industryKey()` |
| `get_earnings_estimate` / `get_earnings_history` / `get_eps_trend` / `get_eps_revisions(methodology=...)` | `detail.analysts().earningsEstimates()` / `earningsHistory()` / `epsTrend()` / `epsRevisions()`, on the ticker's default basis, named by `epsMethodology()`; `yf.detail(equity, EpsMethodology.GAAP \| NORMALIZED)` / `ticker.detail(equity, methodology)` / `yf.equityDetails(equities, methodology)` for a chosen basis, still one request |
| `Ticker.earnings` / `quarterly_earnings` / `get_earnings(freq)` | `detail.financials().yearlyRevenueEarnings()` / `quarterlyRevenueEarnings()` — revenue, net income and profit margin per fiscal year (`fiscalYear`) and per quarter (Yahoo's `quarter` and `fiscalQuarter` labels), in `revenueEarningsCurrency()` (empty when Yahoo does not name it, never defaulted to USD); part of the equity detail request |
| `Ticker.top_analysts` | `ticker.topAnalysts(equity)` — scores are Yahoo's, 0 to 100 |
| `Ticker.news` / `get_news(count, tab)` | `ticker.news()` / `ticker.news(NewsTab.PRESS_RELEASES, 20)` — tabs `ALL`, `NEWS`, `PRESS_RELEASES`; newest first, paged by 50 up to Yahoo's stream of about 200 |
| `get_earnings_dates()` | `ticker.earningsDates()` / `yf.earningsDates(symbols, from, to)` — from the table Yahoo keeps up to date; the one Python asks stopped in mid-2025 |
| `Calendars().get_earnings_calendar()` / `get_splits_calendar()` | `yf.earningsCalendar(from, to)` / `yf.splitCalendar(from, to)` — the whole range, not a page of 12 to 100 rows |
| `history(repair=True)`, `WebSocket`, the IPO and economic-event calendars, `Market`, `Ticker("US0378331005")` | not covered |

Three defaults differ from Python: history is **not** auto-adjusted (call `adjusted()`), a symbol
Yahoo does not know is a `YFSkippedException` on `Ticker` and a `Skipped` outcome in a batch (never
an empty frame; the reason is `NO_DATA` for history and options, `UNKNOWN_SYMBOL` for snapshots and
details), and percents are stored as fractions.

## The model

### Hierarchy and tiers

```
Instrument            core(), assetClass(), symbol(), fetchedAt()
├── Equity            IntradayTraded, Quoted
├── Etf               IntradayTraded, Quoted, Fund
├── MutualFund        Fund                     (no intraday session, no order book)
├── Index             IntradayTraded, Quoted
├── Crypto            IntradayTraded           (no order book)
├── FxPair            IntradayTraded, Quoted
├── Future            Quoted                   (session Optional)
└── Unclassified      the universal core only
```

All interfaces are sealed. `Core` (22 fields, all non-null except the `Optional` `longName` and average volumes) is
the universal tier: symbol, names, `QuoteCurrency`, exchange and time zone, `MarketState`, price,
change, previous close, 52-week range, moving averages, average volumes, first trade date. The tier
interfaces add what a group shares: `IntradayTraded.session()` (open, day low/high, `Optional` volume),
`Quoted.book()` (an `Optional<TopOfBook>` — bid/ask, with `Optional` sizes), `Fund.ytdReturn()` /
`threeMonthReturn()`. Match on a tier when you only need that slice:

```java
if (instrument instanceof IntradayTraded traded) {
    Optional<Long> volume = traded.session().volume();   // some indices come without one
}
```

### Guarantees, `Optional`, and the downgrade

There is **no `@Nullable` anywhere in the public model.** A field is one of three things:

- **Absent from the class** — an `Index` has no `marketCap` accessor at all.
- **Guaranteed** — a plain non-null component. Guaranteed means *intrinsic to the class*: a field
  is non-null only if every miss in the 282-instrument survey was an instrument we accept
  downgrading. A miss on an ordinary member — Samsung lacking `bookValue`, Costco lacking `beta` —
  makes the field `Optional` whatever its percentage, so you never lose Samsung's snapshot because
  Yahoo omitted its book value. That includes fields Yahoo withholds by client region: from a US
  client on 2026-12-08, RELIANCE.NS and TCS.NS came without market cap or share counts and ^BSESN
  without volume, all of which a client in the UAE got, so `Equity.Valuation`'s `marketCap`,
  `sharesOutstanding` and `impliedSharesOutstanding` and `Session.volume` are `Optional`. When the
  quote row lacks one of these four, it stays empty and costs no further request: a probe of about
  420 symbols found `quoteSummary` never holding one the quote row lacked. A market cap or share count of 0 is Yahoo's
  placeholder and reads as empty; a volume of 0 is kept as sent — Yahoo serves 0 for FX pairs and
  most indices.
- **`Optional<T>`** — Yahoo reports it for some members of the class, or only at some times of day
  (`postMarket`). Fields whose absences always co-occur are grouped into a cluster record
  (`TopOfBook`, `TrailingDividend`, `Equity.CurrentDividend`, `PostMarket`, `EquityLikeStats`,
  `EquityDetail.Targets`, …): a cluster is `Optional.of(cluster)` only when **every** member is
  present, so inside it nothing is optional again.

When a guaranteed field is missing anyway — Yahoo drifted, or the instrument is an odd one — the
snapshot **downgrades to `Unclassified`** instead of returning a null or throwing. `Unclassified`
still carries the full `Core`, plus `reportedQuoteType()`, `attempted()` (the class it failed to be)
and `missing()` (the field names). `instruments(symbols, Equity.class)` reports such a symbol as
`Skipped(DOWNGRADED)`; `as(Equity.class)` throws `YFClassMismatchException`. Downgrades log once at
`DEBUG` with the missing list. Lists (holders, holdings, trends, filings, officers) are never
`Optional`: empty when Yahoo omits the module.

### Two depths, and what they cost

| Depth | Types | Requests |
|---|---|---|
| **Snapshot** | the `Instrument` hierarchy | one `/v7/finance/quote` request per 100 distinct symbols (a chunk that fails marks only its own symbols `Failed`; the others proceed), plus at most one `quoteSummary` request per symbol whose v7 row left a guaranteed field short (the modules requested depend on the class); those fallbacks run `fanOutConcurrency()` at a time and the batch's INFO line reports `fallbacks=N` |
| **Detail** | `EquityDetail`, `EtfDetail`, `MutualFundDetail`, `CryptoDetail` | one `quoteSummary` request per instrument; `equityDetails(...)` and friends keep at most `EndpointConfig.fanOutConcurrency()` requests in flight (4 by default — raise it with `withFanOutConcurrency(n)`); `tickers(...).withConcurrency(n)` overrides the bound for one `fetch`/`histories` call |

Each snapshot field is assembled from both endpoints in a fixed precedence (v7 first, then the
quoteSummary modules) before it counts as missing, which is what lifts e.g. ETF trailing returns
from ~82 % to 100 %. `Index`, `FxPair` and `Future` have no detail tier: Yahoo has nothing beyond
price data for them. Detail records are fetched with the instrument as proof, so
`yf.ticker("SPY").detail(etf)` only compiles for an `Etf`.

### Units and values

- Percentages that Yahoo serves as percents (v7 `changePercent`, `postMarketChangePercent`,
  `dividendYield`, fund `expenseRatio`/`ytdReturn`/`threeMonthReturn`; `debtToEquity`,
  `fiveYearAvgDividendYield`, option `changePercent`) are **stored as fractions** (`0.0098`, not
  `0.98`), so every yield, margin, return and held-percent in the model is a fraction. The
  `quoteSummary` counterparts of the v7 percents already arrive as fractions, and the unit
  conversion is applied per source, so a value is the same fraction whichever endpoint supplied it.
- Epoch seconds and milliseconds become `Instant`; date-only epochs (fiscal year end, ex-dividend
  date, dividend payment date, fund inception) become `LocalDate` (UTC). Corporate-action dates in a
  `PriceHistory` are best read as exchange-local dates: `dividend.localDate(history.zoneId())`.
- Currencies are `QuoteCurrency(code, Optional<Currency> iso)`. Pence-quoted instruments (`GBp` on
  the LSE, also `ZAc`, `ILA`, `KWF`, and `USX`, the US cents of coffee and cotton futures) keep their code with an empty `iso()` and `isPence()` true;
  `unitsPerMajor()` says how many make a pound (100; 1,000 fils make a dinar). Prices are in that unit,
  exactly as Yahoo reports them; a dividend `rate` is in pounds. Yahoo divides the one by the other, so
  its trailing yield is 100 times too small there, and the library corrects it. Where a company declares
  in another currency than its price (ULVR.L in euros), the trailing yield is still off by the exchange
  rate; `currentDividend().yield()` is right.
  Crypto `toCurrency` arrives as an FX ticker (`USD=X`) and is normalised to `USD`.
- Ratios are Yahoo's, which do not convert currencies either. For a company that reports in another currency
  than its price (TM: dollars and yen), `equity.reportsInAnotherCurrency()` is true and four figures of
  `EquityDetail.statistics()` are wrong: `priceToSales` is off by the exchange rate (0.0049 instead of 0.80 on
  2027-01-02), and `enterpriseValue`, with `enterpriseToRevenue` and `enterpriseToEbitda`, adds a market value
  in one currency to debt in the other, so no rate repairs it. `priceToBook` is right for most such
  companies and off by the exchange rate for some (TEVA.TA: 19.2 instead of 5.7). `yf.valuationHistory(equity)` has them
  converted, as of the last quarter's end, for about two in three such companies:

  ```java
  Optional<BigDecimal> priceToSales = equity.reportsInAnotherCurrency()
      ? yf.valuationHistory(equity).stream().flatMap(row -> row.priceToSales().stream()).reduce((older, newer) -> newer)
      : yf.detail(equity).statistics().priceToSales();
  ```

  Where that is empty (UL, DGE.L, RIO.L; a few, such as BHP.AX, have `Frequency.ANNUAL` rows only), multiply
  `priceToSales` by the exchange rate from the price's currency to `valuation().financialCurrency()`: for
  DGE.L, in pounds and dollars, by the price of `GBPUSD=X`. The market cap times that rate, plus `totalDebt`
  less `totalCash`, is roughly the enterprise value in the reporting currency.

  To compare currencies yourself, compare `currency.major()`: Tesco's price is in `GBp` and its accounts are
  in `GBP`. For some depositary receipts Yahoo's enterprise value, its two ratios, `bookValue` and
  `priceToBook` are wrong by a large factor even in one currency. DEO's enterprise value was 981bn dollars,
  while its market cap plus debt less cash, a good check for any company but a bank, is 74bn; its price to book was
  88, its London share's 5.2.
- `"Infinity"`, `"-Infinity"` and `"NaN"`, which Yahoo sends for some old adjusted closes and ratios,
  read as no value. `PriceBar.adjusted()` returns a bar without an `adjClose` unchanged. Where
  Yahoo sends such values its other adjusted closes can be wrong too (SSNLF's are up to 1e38, and negative,
  until September 2026): use the raw bars of such a symbol, not its adjusted history.
- Bars carry Yahoo's **raw** OHLC (non-null; a bar missing any of the four is dropped, except the
  bar of the latest completed session that Yahoo serves without its close — seen for Paris and
  London listings between two sessions, at `1d` and `1wk` — which gets the chart's
  `regularMarketPrice` as its close and `adjClose` when the chart's `regularMarketTime` falls in
  that bar's day, week, month or quarter and the price lies within its low and high; at `1d` and
  `5d` Yahoo's live row after such a bar, on the same exchange date, is that session and is dropped) plus
  `Optional` `adjClose` and `volume` (never coerced to 0). `PriceBar.adjusted()` /
  `PriceHistory.adjusted()` give Python yfinance's `auto_adjust=True` view by scaling OHLC by
  `adjClose / close`; nothing is adjusted silently. 30m history is fetched as 15m and resampled
  (Yahoo has returned 60m bars for 30m requests; Python yfinance applies the same workaround), so a
  30m request's errors and limits are those of 15m: Yahoo's error names 15m, and the library passes
  it on unchanged. A 30m bar's volume is the sum of its 15m volumes, and absent unless every one of
  them is present. 30m boundaries are counted from each day's session open, so a market that opens
  at 09:15 has bars at 09:15 and 09:45. A 30m window that starts off such a boundary (an explicit start, or
  `Range.MAX`'s lookback) begins at the next boundary, so its first bar is whole and none is stamped
  before the start. `Range.MAX` is sent as an explicit period: from 1900-01-01 for `1d` and coarser
  intervals, so Yahoo serves the bars requested rather than weekly or monthly ones, and a fixed
  lookback for intraday ones (a minute under 8 days for 1m; 59 days for 2m, 5m, 15m, 30m and 90m; 729 days for
  60m and 1h). For CME Group futures (`ES=F`, `GC=F`, `CL=F`) Yahoo has answered requests of seven days
  or less without bars since December 2026 ([yfinance#3208](https://github.com/ranaroussi/yfinance/issues/3208)):
  the library then sends a second, longer request and returns the bars of the window asked for
  (`1wk`, `1mo` and `3mo` bars are then built from that window's daily ones). Every non-empty history is
  checked against the interval Yahoo reports it served (when it reports one): a mismatch
  throws `YFGranularityMismatchException` instead of returning the bars.
- Yahoo ends a `1wk`, `1mo` or `3mo` history with a separate row stamped at the last trade time,
  inside the period of the bar before it (the same ISO week in the exchange timezone; the same
  month; the three months from that bar's month). The library folds it into that bar, as Python
  yfinance does: when the bar's close is the row's, the session is taken to be in the bar already
  and the row is dropped, since adding it would count the session twice; otherwise it is merged as
  one more session (higher high, lower low, the row's close and `adjClose`, summed volume). Every
  coarse bar is therefore one whole period, stamped at its start. Yahoo rolls a session into the
  coarse bar hours or days after the close, so a completed session is often merged too. A bar that
  already holds the session but closes at a slightly different price than the row gets the session
  merged a second time (its volume counted twice for that session). Yahoo can also lag an earlier
  session (the Tokyo December 1mo bars lacked 12-07 on 2026-12-08, while their 1wk bars held it): such
  a bar has the right close but lacks that session's volume, high and low, which only the daily bars
  show. `5d` bars are left alone: each
  one Yahoo serves is a single session, so the last row is no duplicate, except after a bar whose
  missing close was filled (see above), where the row is that bar's session and is dropped. Dividends, splits and
  capital gains are separate lists and unaffected.

### Per-class notes

- **ETF** — `expenseRatio`, `netAssets` and `yield` are `Optional`: in the survey about one ETF
  in ten lacked the expense ratio in every source (which listings varies over time — CSPX.L, once
  a documented miss, now reports it). `ytdReturn` and
  `threeMonthReturn` are guaranteed. Equity-like stats (book value, P/B, shares, financial
  currency) come as one `Optional<EquityLikeStats>` cluster.
- **Mutual fund** — no intraday session and no order book (Yahoo prices funds once a day), so
  `MutualFund` is not `IntradayTraded`/`Quoted`. Net assets, expense ratio, yield, dividend rate
  and the two returns are guaranteed. The guarantees rest on US funds; non-US funds may downgrade
  until surveyed.
- **Fund multiples can be wrong at Yahoo.** `equityValuation()` of a fund's detail and `trailingPE` of an
  `Etf` or `MutualFund` are Yahoo's averages over all the fund's stocks, and for some funds they are off by a
  large factor: on 2027-01-02 EWZ (Brazil) had a P/E of 0.26, VEUR.L (Europe) a P/B of 0.07 and EEM
  (emerging markets) a P/E of 4.40. The pattern suggests one holding with bad data, which distorts every fund
  that owns it. The library passes the values on: no limit would catch the believable ones. To judge a
  value, compare it with a similar fund, or roughly with the fund's largest holdings (at most ten, so often
  a small part of it; loss-makers have no P/E and are left out):

  ```java
  static Optional<BigDecimal> largestHoldingsPE(YFinance yf, FundDetail detail) {
      var stocks = yf.instruments(
          detail.holdings().stream().map(h -> Symbol.of(h.symbol())).toList(), Equity.class).toMap();
      BigDecimal weight = BigDecimal.ZERO;
      BigDecimal earnings = BigDecimal.ZERO;
      for (var holding : detail.holdings()) {
          var pe = Optional.ofNullable(stocks.get(Symbol.of(holding.symbol()))).flatMap(Equity::trailingPE);
          if (pe.isPresent() && pe.get().signum() > 0) {
              weight = weight.add(holding.weight());
              earnings = earnings.add(holding.weight().divide(pe.get(), MathContext.DECIMAL64));
          }
      }
      return earnings.signum() > 0 ? Optional.of(weight.divide(earnings, MathContext.DECIMAL64)) : Optional.empty();
  }
  ```

  On that day it gave 12.8 for EWZ, 19.8 for EEM, and 23.4 for SPY, whose own P/E was 22.2.
- **Options** are a discovered capability, never a class promise: `options()` is `Optional` and
  empty when the instrument has no listed expirations (`SAP.DE` and `^GSPC` have none, `^SPX` has
  hundreds). Within a chain, `bid`, `openInterest` and `volume` are `Optional`; a contract missing
  any other field is dropped.
- **Financial statements** exist for equities only (the timeseries endpoint returns empty series
  for every other class), hence the `Equity` proof. `LineItem` mirrors every key from Python
  yfinance's `const.py` `fundamentals_keys` (375 constants total), so consumers bind to typed
  symbols instead of magic strings. `FinancialStatement.value(item, period)`,
  `latest(item)` (at `latestPeriod()`, the last of the ascending `periods()`) and `row(item)`
  (period → value, ascending, absent values omitted) return `Optional<BigDecimal>` / an immutable
  map. Since December 2026 Yahoo's named series can end a period early after a report, or miss a
  quarter. The library fills such gaps for 172 line items from the coded series Yahoo's own pages
  read, or a sum of them (free cash flow is operating cash flow less capital expenditure), where the code
  agrees with the company's named values (and, for a trailing figure, equals the sum of its four quarters). Items without a code, such as `EBIT`, `EBITDA` and
  `NORMALIZED_INCOME`, can still be empty at `latestPeriod()` for weeks; `latestReported(item)` gives the
  item's own newest value with its period (`Optional<ReportedValue>`). Compare the periods before
  combining two items. The typed forms throw `IllegalArgumentException` for a `LineItem` of another statement
  (`TOTAL_ASSETS` asked of an income statement); the raw-key `value(String, period)` stays lenient. `statements(equity,
  Set<StatementType>, Set<Frequency>)` fetches every requested pair in as few timeseries requests
  as the key count allows (≤ 320 keys each; one per statement in practice) and returns
  `type → frequency → FinancialStatement`; the trailing balance sheet (which Yahoo does not
  publish) is skipped when other pairs remain and an `IllegalArgumentException` when it is the
  only one, as it is for the single form. `LineItem.TOTAL_REVENUE` is requested as Yahoo's coded
  series `EQ2CG_12M`/`EQ2CG_3M`/`EQ2CG_TTM`, since early December 2026 the only form in which Yahoo
  serves revenue (the named `annualTotalRevenue` and its siblings answer without values); the row
  key stays `TotalRevenue`. The trailing coded series holds the latest quarter end only.
- **Shares outstanding history** (`yf.sharesOutstanding(equity[, start, end])` /
  `ticker.sharesOutstanding(equity[, start, end])`, Python's `get_shares_full()`) is a separate
  fundamentals-timeseries request (`type=shares_out`, plain-long series, not the
  `{reportedValue}` shape statements use) returning `List<SharesOutstanding>` — one reported count
  per date, in wire order; Yahoo occasionally reports two values for the same date (an amendment)
  and both are kept. The no-args overload defaults to `[now - 548 days, now]` (18 months, mirrors
  yfinance's own default); a symbol Yahoo has no history for comes back an empty list, not an
  error.
- **Valuation measures history** (`yf.valuationHistory(equity[, Frequency])` /
  `ticker.valuationHistory(equity[, Frequency])`, Python's `Ticker.valuation`) is one
  fundamentals-timeseries request for nine series — market cap, enterprise value, trailing and
  forward P/E, PEG, price/sales, price/book, EV/revenue, EV/EBITDA — returning
  `List<ValuationMeasures>`, one row per period end, oldest first. `QUARTERLY` (the default) is
  the latest five quarter ends, `ANNUAL` the latest four fiscal year ends; Yahoo serves no more
  per request. Each measure is `Optional` (Yahoo has gaps per measure and period), `currency` is
  that of the row's market cap or enterprise value, and `TRAILING` is an
  `IllegalArgumentException`: Yahoo's trailing series is an irregular set of snapshot dates, not
  a history by period. A symbol Yahoo has no series for comes back an empty list. Since early
  December 2026 Yahoo serves market cap, enterprise value, forward P/E and PEG only as coded series,
  which the same request asks for. It restates their history: AAPL's PEG at 2026-06-30 was 2.34 then and is
  2.68 now.
- **`HistoryMetadata`** is non-null except `currency` (the warrant LUCYW has none), `firstTradeDate` (SIWA.F)
  and `dataGranularity` (`Optional<Interval>`), the
  interval of the returned bars, as Yahoo labels them. For a non-empty history the library verifies
  it matches the interval fetched (15m for a 30m request, which then reports 30m) and throws
  `YFGranularityMismatchException` otherwise. `60m` and `1h` count as one and the label is Yahoo's,
  so a 60m request may report `1h`. An empty history is not checked: the value is Yahoo's label, unverified, except on the
  30m path, where a present label is reported as 30m. It is absent when Yahoo omits it or names an interval this version does
  not know. An incomplete chart
  response throws rather than returning a half-filled record.

The normative list of every field, its kind (required / optional / cluster / list), its wire
sources in precedence order and the survey coverage behind it is
[Appendix A](docs/superpowers/specs/2026-09-26-typed-instrument-model-appendix.md) of the
[design](docs/superpowers/specs/2026-09-26-typed-instrument-model-design.md); a unit test keeps the
code's field tables identical to it. A weekly live test (`GuaranteeDriftTest`) re-classifies the
282-symbol survey and fails, naming the field, if Yahoo stops sending a guaranteed one — the
library itself degrades to `Unclassified` rather than breaking — or if more than a tenth of a
class (at least four instruments) come without a market cap, share count or volume.

## What's covered

Per asset class — what the snapshot guarantees beyond the universal `Core`, what is `Optional`,
and which deeper calls exist. History and `options()` exist for every class (options may be empty).

| Class | Guaranteed (snapshot) | `Optional` (snapshot) | Detail | Statements |
|---|---|---|---|---|
| `Equity` | `session`, `valuation` (financial currency; with `Optional` market cap, shares and implied shares) | `nextEarnings` (a release window that is still ahead), `lastEarnings`, `book`, `bookValue`, `priceToBook`, `trailingEps`, `forwardEps`, `forwardPE`, `trailingPE`, `trailingDividend`, `currentDividend`, `currentYearEps`, `averageAnalystRating`, `postMarket`; the list `corporateActions` (announced dividends and splits, empty when none) | `EquityDetail` | yes |
| `Etf` | `session`, `ytdReturn`, `threeMonthReturn` | `book`, `netAssets`, `expenseRatio`, `yield`, `navPrice`, `beta3Year`, `trailingThreeMonthNavReturns`, `trailingPE`, `equityLikeStats`, `trailingDividend`, `postMarket` | `EtfDetail` | — |
| `MutualFund` | `netAssets`, `expenseRatio`, `yield`, `dividendRate`, `ytdReturn`, `threeMonthReturn` | `equityLikeStats`, `trailingPE`, `trailingDividend` | `MutualFundDetail` | — |
| `Index` | `session` | `book` | — | — |
| `Crypto` | `session`, `marketCap`, `supply`, `volume24Hr`, `volumeAllCurrencies`, `fromCurrency`, `toCurrency`, `startDate`, `lastMarket`, `branding` | — | `CryptoDetail` | — |
| `FxPair` | `session` | `book` | — | — |
| `Future` | `contract` (expiry, underlying, continuous root) | `session`, `book`, `contract.openInterest` (Yahoo sends none of the three for CME Group contracts such as `ES=F` since December 2026) | — | — |

**Screener.** `yf.screen(PredefinedScreen)` runs one of Yahoo's fifteen saved screens (nine of
equities, six of mutual funds); `yf.screenEquities(query)`, `yf.screenFunds(query)` and `yf.screenEtfs(query)` run a custom
`ScreenQuery`: conditions (`eq`, `gt`, `gte`, `lt`, `lte`, `between`, `isIn`) joined by `and` / `or`,
nested as needed. The fields are enums generated from Yahoo's own catalogue — `EquityScreenField`
(124), `FundScreenField` (27) and `EtfScreenField` (33), named after Yahoo's field ids — so a query cannot name a field
Yahoo does not have, mix equity and fund fields, or compare a text field numerically. Deprecated,
premium-only and per-locale ranking fields are left out. Text values (`"us"`, `"Technology"`,
`"NMS"`) are Yahoo's and are not checked; a value Yahoo rejects is a `YFHttpException` with status
400 and Yahoo's reason in `yahooCode()` and `yahooDescription()`.
`ScreenOptions` picks the page (`withOffset`, `withSize` up to 250) and the order (`sortedBy`).
A `ScreenResult` carries `total`, `offset`, the saved screen's own `Info` for a predefined screen,
and `instruments()`: a `Batch<Instrument>` built from the quote rows Yahoo returns, classified by
the rules of `yf.instruments(...)` with no second request. A page is always exactly one request:
a row that lacks a field its class guarantees (thin regional listings often come without a
financial currency) is an `Unclassified` naming what is missing, and a row without a market cap,
share count or volume keeps it empty — neither is completed from another endpoint; pass such a
symbol to `yf.instruments(...)` for the snapshot's fallback. Among ETFs the large US ones come complete;
about three in four German and British ones lack the returns an `Etf` guarantees.

**Earnings dates and calendars.** An `EarningsEvent` is a report that happened (`epsActual` present) or a
date announced or expected. `timing` says what its time of day is worth: `EXACT` for the moment of a
report, otherwise a placeholder before the open, after the close or for a day without a known time (one
past report in twelve, which Yahoo stamps midnight), so that only the day counts.
`epsSurprise` is a fraction, positive when better than expected; the EPS figures are adjusted for later splits and rounded to two decimals by
Yahoo. Coverage is Yahoo's: AAPL goes back to 1999, GOOG to 2010, VOD.L has a gap from 2016, and a secondary
listing usually has its next date only. A date whose report is in the same answer is left out, as Yahoo
sometimes keeps both. Ranges are half-open, `[from, to)`. `yf.earningsCalendar(from, to)` and
`yf.splitCalendar(from, to)` cover every listing worldwide and read as many pages of 250 as the range
holds, about ten for a week of the reporting season. A `SplitEvent` has no `ratio` where Yahoo's whole
numbers have lost it (a 0.85 % stock dividend is sent as 1 to 1). Yahoo answers the whole table when it does
not understand a filter; the library checks every row and throws `YFDataException` instead.

**ISIN.** `yf.listings(Isin.of("US0378331005"))` is a screen on Yahoo's `isin` field: every equity
listing of that security, one per exchange, the most traded first, so the primary listing leads.
`Isin` checks the shape and the check digit. Yahoo's screener knows ISINs for equities only (an ETF's or fund's ISIN
gives an empty batch; `yf.search("IE00B5BMR087")` finds one listing of it) and does not serve the ISIN of a symbol, so there is no lookup in the other
direction.

**Sectors and industries.** `yf.sector(SectorKey)` and `yf.industry(key)` are one request each and
return the page Yahoo shows: `Overview` (company count, market cap, weight, employees), `Performance`
over five horizons with the same for its `Benchmark`, up to 50 `TopCompany` rows and recent
`ResearchReport`s; a `Sector` adds its top ETFs and mutual funds and its industries (each with the
key that opens it), an `Industry` adds its best performers and fastest growers. Every percentage is
a fraction. The eleven sectors are the `SectorKey` enum; industry keys are strings, because Yahoo
has about 145 and adds to them — an unknown key throws `YFMissingDataException`, whose cause is
Yahoo's 404 as a `YFHttpException`. The head of a page
was complete for all 11 sectors and 145 industries surveyed, so it is non-`Optional`; in the lists,
a row's name, rating, target price and returns are `Optional` (Yahoo omits them for some rows) and
a row missing anything else is dropped. From an equity, `detail.profile().industryKey()` and
`sectorKey()` lead to its pages.

Detail contents: `EquityDetail` = `CompanyProfile`, `Statistics`, `FinancialHealth` (with revenue and earnings per fiscal year and quarter), `AnalystView`
(recommendation, targets, trends, estimates, the EPS basis, upgrades/downgrades, SEC filings), `Ownership`
(breakdown, institutions, funds, insiders, transactions, net purchase activity). `EtfDetail` /
`MutualFundDetail` share `FundDetail`: family, inception, trailing returns, annual returns,
allocation, equity valuation, holdings, sector weightings, bond ratings, category; the mutual-fund
record adds Morningstar ratings, turnover, minimums, load-adjusted returns and category ranks.
`CryptoDetail` = name, description, website, start date, fully diluted value, optional whitepaper,
Twitter and proof-of-work stats.

Yahoo serves each equity's EPS estimates, trend, revisions and history on a default basis, GAAP or
normalized (non-GAAP), and `analysts().epsMethodology()` says which (in the captures AAPL is GAAP;
PLUG, TSLA, TTE.PA, 005930.KS and 1299.HK are normalized). `yf.detail(equity, EpsMethodology.GAAP)`
(or `NORMALIZED`, also on `Ticker` and `equityDetails`) asks for that basis in the same single
request; when Yahoo has none on it, the four EPS lists and `epsMethodology` are empty. Revenue and
growth estimates do not depend on it.

| Area | Endpoint | API |
|---|---|---|
| Snapshot, every asset class | `/v7/finance/quote` + `/v10/finance/quoteSummary` fallback | `Ticker.instrument()`, `as(...)`, `YFinance.instruments(...)` |
| Detail per class | `/v10/finance/quoteSummary` | `Ticker.detail(...)`, `YFinance.equityDetails(...)`, `etfDetails`, `mutualFundDetails`, `cryptoDetails` |
| Price history, dividends, splits, capital gains, metadata | `/v8/finance/chart` | `Ticker.history(...)`, `dividends()`, `splits()`, `YFinance.histories(...)` |
| Income / balance sheet / cash flow (annual, quarterly, trailing) | `/ws/fundamentals-timeseries` | `Ticker.statements(...)`, `YFinance.statements(...)` (single, multi-statement, and batch forms) |
| Valuation measures per quarter end or fiscal year end | `/ws/fundamentals-timeseries` | `Ticker.valuationHistory(...)`, `YFinance.valuationHistory(...)` |
| Options chain | `/v7/finance/options` | `Ticker.options(...)`, `allOptions()`, `YFinance.options(...)`, `allOptions(...)` |
| Earnings dates per symbol; earnings and split calendars | `POST /v1/finance/visualization` | `Ticker.earningsDates()`, `YFinance.earningsDates(...)`, `earningsCalendar(...)`, `splitCalendar(...)` |
| Search | `/v1/finance/search` | `YFinance.search(...)` (`quotes()` + `news()`) |
| Analyst ratings ("Top Analysts": rating, price target and Yahoo's scores per firm) | `/v2/ratings/` | `Ticker.topAnalysts(equity)`, `YFinance.topAnalysts(...)` |
| Per-symbol news stream (news, press releases, all) | `POST nexus-gateway-prod.media.yahoo.com/` (GraphQL, the quote page's `TickerNews` query, ranked by recency and paged with its cursor) | `Ticker.news()`, `Ticker.news(tab, count)`, `YFinance.news(...)` |
| Lookup | `/v1/finance/lookup` | `YFinance.lookup(...)` |
| Sector and industry pages | `/v1/finance/sectors/{key}`, `/v1/finance/industries/{key}` | `YFinance.sector(SectorKey)`, `YFinance.industry(key)` |
| Screener: predefined screens and custom equity / fund / ETF queries; listings by ISIN | `/v1/finance/screener/predefined/saved`, `POST /v1/finance/screener` | `YFinance.screen(...)`, `screenEquities(...)`, `screenFunds(...)`, `screenEtfs(...)`, `listings(Isin)` |

Not covered: live WebSocket streaming, price repair, the IPO calendar (Yahoo sends almost no prices) and the
economic one (most events vanish once released), market status and summary, and ESG / sustainability
scores — Yahoo stopped serving the `esgScores` module (verified 2026-10-01: HTTP 200 with the module
omitted for every symbol tried), so there is nothing to port.

## Configuration

Everything is tuned through `EndpointConfig` (an immutable record with `with...` copies):

```java
var config = EndpointConfig.production()
        .withCallTimeout(Duration.ofSeconds(10))    // bounds the whole call, paced waits and retries included
        .withFanOutConcurrency(8)                   // detail batches and the Tickers default; 4 if unset
        .withAdaptiveRateLimit(AdaptiveRateLimitConfig.defaults()
                .withMaxDelay(Duration.ofSeconds(5))   // pace cap (10 s if unset; clamped to callTimeout when longer)
                .withMaxAttempts(3))                   // attempts per request (1 = never retry a 429)
        .withTransientRetry(RetryConfig.defaults().withMaxAttempts(5))   // 5xx retries; 3 if unset
        .withCookieJar(myPersistentCookieJar)       // keep Yahoo's session cookies across restarts; in-memory if unset
        .withClock(Clock.systemUTC());              // the services' "now" (fetchedAt, period2); fix it in as-of tests

try (var yf = YFinance.create(config)) {
    // ...
}
```

Derive variants from `production()` with `withHosts(...)`, `withUserAgent(...)`, `withCallTimeout(...)`,
`withAdaptiveRateLimit(...)`, `withTransientRetry(...)`, `withFanOutConcurrency(...)`,
`withClientCustomizer(...)`, `withCookieJar(...)` and `withClock(...)`.
`AdaptiveRateLimitConfig.defaults()` is what `EndpointConfig.production()` uses (on, 500 ms → 10 s,
×2 per 429, ×0.5 per success, ±20 % jitter, 3 attempts); each field has a wither
(`withEnabled`, `withInitialDelay`, `withMaxDelay`, `withBackoffMultiplier`, `withRecoveryFactor`,
`withJitterFactor`, `withMaxAttempts`), as do `RetryConfig`'s three (`withMaxAttempts`,
`withInitialDelay`, `withMaxDelay`); validation runs on every copy.
`AdaptiveRateLimitConfig.disabled()` turns throttling and 429-retries off entirely.
A cookie jar you supply must be thread-safe (both clients write to it), and every `YFinance`
created from the same `EndpointConfig` instance shares it; `production()` gives each config a
fresh `InMemoryCookieJar`, which is also why two `production()` configs are never `equals`.
`callTimeout` (30 s by default) bounds the **whole** call, rate-limit pacing and retry backoffs
included. A `maxDelay` (10 s by default) longer than the call timeout could never be waited out,
so `YFinance.create` clamps it to the call timeout and logs one `WARN`
(`rate-limit maxDelay PT10S clamped to callTimeout PT5S`); set `maxDelay` explicitly, as above, to
silence it. Withers can be applied in any order.

To customise the underlying OkHttp clients (proxy, extra interceptors, metrics, connection pool),
supply a customizer; it runs last, after the library's own interceptors and timeouts. The two
clients (handshake and data) share one dispatcher and one connection pool; `close()` shuts those
down, but a dispatcher or pool the customizer installs is left running, since it is typically
shared with your other clients and is yours to close. (The dispatcher's `maxRequestsPerHost` is set
to `fanOutConcurrency` for calls you `enqueue` through that client; the library's own calls are
synchronous, and only the fan-out semaphore bounds them.)

```java
var config = EndpointConfig.production()
        .withClientCustomizer(b -> b
                .proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("proxy.corp", 8080)))
                .addInterceptor(myMetricsInterceptor));
```

### Rate limiting and retries

`YFinance` is thread-safe — hold one instance (e.g. a singleton) and `close()` it on shutdown.
The shared client adaptively throttles on HTTP 429: a throttled request is retried up to
`maxAttempts` times (waiting the adapted, jittered delay, honoring `Retry-After`), and while
degraded **every** request is paced by the current delay (capped at `maxDelay`, 10 s by default)
until traffic recovers — no burst-429 oscillation. A burst of concurrent 429s for requests that were
already in flight raises the pace once, not once per response. Every paced wait stays inside the
call's `callTimeout`: a wait that could not fit in what is left of the budget fails immediately with
`YFRateLimitException("Rate-limit pacing of N ms exceeds the remaining call timeout for <path>")`,
whose `retryAfter()` is that wait, instead of sleeping and then timing out unsent. Otherwise only
after retries are exhausted is `YFRateLimitException` (with Yahoo's `retryAfter()`) thrown. A stale
crumb (401/403) is automatically invalidated and the request retried once; when several requests are
rejected at the same time, the first one's handshake refreshes the crumb and the others reuse it,
and a request that went out without a crumb is not retried while none is available. The handshake
itself is paced by the same limiter — a cold handshake inside an already-paced request rides in that
request's slot — and any failed handshake starts a cooldown of 30 s, doubling per consecutive failure
up to 5 min, or `Retry-After` when longer, during which no handshake is attempted (one `WARN` on
entering the cooldown, `DEBUG` after): a 429 or unreachable crumb endpoint means the client continues
without a crumb; a rejected handshake (403, blank or HTML crumb) throws `YFAuthException` once and
then stays quiet for the cooldown. **Cookie consent:** where Yahoo requires consent before it serves
data (the EU), the crumb request is rejected; the library then opens Yahoo's consent entry point
(`EndpointConfig.consentUrl()`, `https://guce.yahoo.com/consent`) and, if that leads to the consent
form, **accepts it on your behalf** and requests the crumb again — the same thing Python yfinance
does. Where no consent is required the entry point leads elsewhere and nothing is submitted. This
path follows upstream and is tested against a stub server, but has not been run against Yahoo from
a network that shows the consent wall. Transient server errors (HTTP 500/502/503/504 — Yahoo's lookup
endpoint is known to hiccup) are retried with exponential backoff, honouring `Retry-After` and the
same call budget: 3 attempts by default, tunable or disabled via
`EndpointConfig.withTransientRetry(RetryConfig)`.

### Nullability

The public API is annotated with [JSpecify](https://jspecify.dev): every package is `@NullMarked`,
so an unannotated type is never null, and the model has no `@Nullable` at all — absence is an
`Optional` or a downgrade, as described above. IDEs, Kotlin and NullAway pick this up automatically;
the annotations are verified by NullAway on every build.

### Serialization

Every data type the facade (`YFinance`, `Ticker`, `Tickers`) returns writes to JSON through a Jackson 3
`JsonMapper` and reads back into an equal value, on a default mapper and on one with
`FAIL_ON_UNKNOWN_PROPERTIES` enabled. That covers instruments, details, histories, statements,
options, news, search, sectors, industries, analyst ratings, screen results, `Batch` and `Outcome`, failures
included. A `Failed`'s error is rebuilt as the same exception type with the same message,
`isRetryable()` and typed fields, but exceptions compare by identity, so a `Batch` or `Outcome`
holding a `Failed` is not `equals` to the original: compare a `Failed` through `error().toError()`.
The library ships no Jackson `Module` and no mapper: the model carries Jackson
annotations, so `jackson-annotations` is an `api` dependency (and a `requires transitive` module),
while databind stays the consumer's choice. Only JSON the library's types wrote is guaranteed;
hand-written or partial JSON is not validated. Inputs and configuration (`EndpointConfig` and the
other `http` records, `ScreenQuery`, `ScreenOptions`, the screen fields, `HistoryQuery`) and the
`logging` package are not part of the guarantee.

```java
JsonMapper mapper = JsonMapper.builder().build();      // tools.jackson.databind.json.JsonMapper
String json = mapper.writeValueAsString(yf.instruments(symbols));
Batch<Instrument> back = mapper.readValue(json, new TypeReference<Batch<Instrument>>() {});
```

- **Generic types need a `TypeReference`** (`Batch<Instrument>`, `List<Quoted>`, …): erasure hides
  the type argument from Jackson. The written JSON names each value's concrete type itself.
- **Discriminators.** An `Instrument` names its record in `assetClass` (`EQUITY`, `ETF`, …); an
  `Outcome` in `status` (`OK`, `SKIPPED`, `FAILED`); a `Failed` also writes `retryable`, which is
  ignored on read. The tier interfaces `Fund`, `Quoted` and `IntradayTraded` carry the same
  information, so a `List<Quoted>` reads back too. JSON without the discriminator does not read.
  `Symbol` and `Isin` are plain strings, validated again on read; `QuoteCurrency` writes `pence`,
  ignored on read.
- **Exceptions** are written as their `YFError` record: `kind` (one per exception class),
  `message`, `retryable`, and the fields of that type (`http`, `path`, `retryAfter`, `missing`,
  `skip`, `mismatch` or `granularity`). There is no stack trace, cause or suppressed exception.
  Reading rebuilds the exact type wherever the declared type is `YFinanceException`, as in
  `Outcome.Failed`. Reading a subtype directly, such as `readValue(json, YFHttpException.class)`,
  is not supported and fails, whatever the kind written: read a `YFinanceException`, or read a
  `YFError` and call `toException()`.
- **On the module path** no `opens` is needed: the model packages are exported, not opened, and
  that is enough (`./gradlew moduleSmokeTest` round-trips a result of every endpoint family there).
- **Jackson 2** is not supported. The annotations used exist in Jackson 2, so it is expected to work
  with the `jdk8` and `jsr310` modules registered, but it is not tested.

### Logging

The library logs through **SLF4J** (`slf4j-api` is its only logging dependency); bind whichever
backend your application uses (Logback, Log4j 2, `slf4j-simple`, …). Loggers are named after the
classes under `io.github.dimazigel.yfinance`. A healthy production log from this library is
**empty at `WARN`**:

| level | when | examples |
|---|---|---|
| `WARN` | degraded, or gave up | cookie/crumb unavailable (once, on entering the cooldown); still 429 or 5xx after all retries |
| `INFO` | once per client, once per multi-symbol batch (a single `Ticker` lookup logs its summary at `DEBUG`) | effective config at `create()`; rate limiter entering/leaving degraded mode; `instruments: 500 symbols: 497 ok, 2 skipped, 1 failed; fallbacks=12`; `Fetched 20 symbols: 20 ok, 0 skipped, 0 failed in 1 812 ms` |
| `DEBUG` | once per request or per dropped datum | `GET /v8/finance/chart/AAPL?range=1mo&interval=1d -> 200 (23 KB) in 412 ms`; `APC.SG downgraded from EQUITY: missing [financialCurrency]`; `Dropped 4 of 390 bars without a complete OHLC`; each retry; each failed symbol in a batch |

The library never logs an error it also throws: the exception message carries Yahoo's reason and
the request path, and the caller decides what to do with it.

Every call runs inside an MDC scope so log lines can be correlated without parsing messages:
`yf.op` (`instruments`, `details`, `history`, `statements`, `options`, `earnings`, `splits`, `search`, `lookup`,
`fetch`), `yf.symbol` (for a batch the first five symbols, then `,…+N`; the per-symbol scope is
opened on the worker thread that serves that symbol) and, while an HTTP request is in flight,
`yf.endpoint` (e.g. `/v8/finance/chart/AAPL`). Fan-out workers start with a copy of the calling
thread's MDC, so your own `traceId`/`requestId` appears on the per-symbol lines too. Event-specific
facts such as `status`, `attempt`, `delayMs`, `fallbacks` and `missing` are attached as SLF4J
key-value pairs. (Note: `slf4j-simple` has a no-op MDC, so use
Logback, Log4j 2 or another full backend to see them.) A Logback pattern that shows them:

```
%d %-5level [%X{yf.op}] %X{yf.symbol} %X{yf.endpoint} %logger{0} - %msg %kvp%n
```

## Error handling

All failures surface as `YFinanceException` subtypes (unchecked):

| Exception | Meaning | `isRetryable()` |
|---|---|---|
| `YFTransportException` | no complete answer: I/O failure, timeout, reset, truncated body, or an interrupt (the thread's interrupt flag stays set: test `Thread.currentThread().isInterrupted()`, not the cause); `path()` when a request was in hand | yes |
| `YFRateLimitException` | HTTP 429 after all adaptive retries (`retryAfter()` when Yahoo sent it), or a paced wait that cannot fit the call timeout (`retryAfter()` is that wait) | yes |
| `YFAuthException` | the cookie/crumb handshake failed (after the consent fallback, where one applied), or Yahoo answered an HTML page instead of JSON (consent redirect or access blocked; the message names the path) | no |
| `YFHttpException` | a non-2xx status not classified otherwise; `status()`, `path()`, and Yahoo's error envelope as `yahooEnvelope()`, `yahooCode()`, `yahooDescription()` | 500, 502, 503, 504 |
| `YFDataException` | Yahoo answered, the answer is unusable: an error envelope, a malformed or incomplete response | no |
| ↳ `YFMissingDataException` | `Ticker` asked for something Yahoo has nothing for: unknown symbol, or a detail whose guaranteed module is absent; `field()` and `subject()` | no |
| ↳↳ `YFSkippedException` | what `Outcome.Skipped.orElseThrow()` (and so every `Ticker` non-answer) actually throws; adds `reason()` (`SkipReason`) and `symbol()` | no |
| ↳ `YFClassMismatchException` | `as(Equity.class)` on an instrument of another class; `symbol()`, `actual()` and `requested()` | no |
| ↳ `YFGranularityMismatchException` | Yahoo served bars of another interval than requested; `symbol()`, `requested()`, `fetched()` and `served()` | no |

The hierarchy is sealed, so the table lists every type. `YFinanceException.isRetryable()` says
whether repeating the same call later may succeed; it depends on the type (and an HTTP error's
status) only, never on the cause.
`Outcome.Failed.isRetryable()` delegates to it. Batch calls never throw per symbol: a failure
becomes `Outcome.Failed` and a non-answer becomes `Outcome.Skipped` (never retryable). Passing an instrument of a different symbol as
proof to `Ticker.detail(...)`/`statements(...)` is a programming error and throws
`IllegalArgumentException`.

## Architecture

```
YFinance / Ticker / Tickers — the facade; batch calls return Batch<T> (one Outcome<T> per symbol)

exported (the API)
  instrument/    the sealed snapshot hierarchy and its value records
  detail/        EquityDetail, EtfDetail, MutualFundDetail, CryptoDetail (+ rows/)
  batch/         Batch, Outcome, SkipReason
  market/        HistoryQuery, PriceHistory, PriceBar, HistoryMetadata, OptionChain, corporate actions
  fundamentals/  FinancialStatement, SharesOutstanding, ValuationMeasures
  search/        SearchResult, LookupQuote;   news/  NewsItem
  sector/        Sector, Industry, Overview, Performance, Benchmark, TopCompany, ResearchReport
  screener/      ScreenQuery, ScreenOptions, ScreenResult, EquityScreenField, FundScreenField
  http/          EndpointConfig, AdaptiveRateLimitConfig, RetryConfig, InMemoryCookieJar
  enums/         closed sets implementing WireEnum (Interval, Range, LineItem, ...)
  valueobject/   Symbol, Isin;   exception/  the YFinanceException hierarchy;   logging/  LogContext (MDC keys)

internal/ (encapsulated, may change in any release)
  service/       one service per concern (InstrumentService, DetailService, HistoryService, ...)
  http/          client factory, interceptors (UA, crumb, auth-retry, adaptive rate limit),
                 RawQuoteClient (batched v7 rows + per-symbol quoteSummary modules), Feign/Jackson glue
  api/           Feign interfaces (one per endpoint) + YahooApis bundle
  assembly/      FieldSpec tables per class (specs/, mirrored from Appendix A), Resolver, builders (build/)
  dto/ + mapper/ raw records and mappers for chart, options, timeseries, search, lookup, news,
                 sectors and industries
  auth/          CrumbStore — cookie (fc.yahoo.com) then crumb handshake, consent-form fallback,
                 invalidate-on-401/403 (by identity), cooldown after a failure
  batch/         FanOut
```

The library is a JPMS module, `io.github.dimazigel.yfinance`. Its `module-info.java` exports only
the API packages above; everything under `io.github.dimazigel.yfinance.internal` is not exported,
is left out of the published Javadoc and may change in any release. On the module path the
internal packages cannot be reached at all; on the classpath they are visible but still not API.
A build step (`./gradlew moduleSmokeTest`, part of `check`) runs the library as a named module
against a local stub server, so a missing `exports` or `opens` fails the build.

## Building, testing, consuming

```bash
./gradlew test                # fast, deterministic unit tests (MockWebServer + captured JSON) + JaCoCo
./gradlew integrationTest     # opt-in: hits the real Yahoo Finance API (@Tag("live"))
                              # also runs weekly in CI (.github/workflows/live.yml) to catch API drift
./gradlew build               # compile + unit tests + Spotless check + coverage floor + assemble jar
./gradlew spotlessApply       # fix import order / whitespace
./gradlew publishToMavenLocal # install io.github.dimazigel:yfinance-java:0.1.0-SNAPSHOT locally
```

### Consuming

Coordinates: **`io.github.dimazigel:yfinance-java:<version>`** — pick the version from the
[releases page](https://github.com/dimazigel/yfinance-java/releases). Breaking changes, and how to
migrate across them, are listed per version in [CHANGELOG.md](CHANGELOG.md).

Releases are published to **GitHub Packages**, which requires authentication even for public
packages: a GitHub username plus a [personal access token](https://github.com/settings/tokens)
with the `read:packages` scope.

```kotlin
repositories {
    mavenCentral()
    maven {
        url = uri("https://maven.pkg.github.com/dimazigel/yfinance-java")
        credentials {
            username = providers.gradleProperty("gpr.user").orElse(providers.environmentVariable("GITHUB_ACTOR")).get()
            password = providers.gradleProperty("gpr.key").orElse(providers.environmentVariable("GITHUB_TOKEN")).get()
        }
    }
}
dependencies { implementation("io.github.dimazigel:yfinance-java:<version>") }
```

The library is deliberately not published to Maven Central; GitHub Packages is the only
distribution channel. See [RELEASING.md](RELEASING.md) for how releases are cut.

Unit tests never touch the network; they replay captured Yahoo responses from
`src/test/resources/fixtures/` (one snapshot per asset class plus edge cases such as a UCITS ETF,
a preferred share, a dead symbol and listings Yahoo serves thinner to a US client). The live suite (`src/integrationTest`) verifies shape against
real responses and includes the guarantee-drift detector; it is excluded from `build` and runs
weekly in CI so that Yahoo API drift shows up as a failed run.

CI (GitHub Actions, `.github/workflows/build.yml`) runs `./gradlew build` on every push/PR and
uploads the JaCoCo coverage report as an artifact; CodeQL scans on every push, PR and weekly. The
build compiles main code with Error Prone, NullAway and `-Werror`, so a nullness mistake or an
Error Prone finding is a compile error. The Gradle configuration cache is enabled via
`gradle.properties`.

## License

Apache License 2.0 — see [LICENSE](LICENSE).

> Note: Yahoo Finance has no public/supported API. This library mirrors what the
> Python `yfinance` project does and is for personal/research use; endpoints and
> response shapes can change without notice.
