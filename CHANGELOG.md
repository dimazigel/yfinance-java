# Changelog

Breaking changes are listed per major version, with what to change in code that used the version
before. The design behind 2.0.0 is
[`docs/superpowers/specs/2026-11-30-yfinance-2-0-fixes-design.md`](docs/superpowers/specs/2026-11-30-yfinance-2-0-fixes-design.md).

## 4.2.0 (2027-01-02)

- **New:** `equity.reportsInAnotherCurrency()` tells when a company's price and accounts are in two currencies (pence
  and pounds are one), and `QuoteCurrency.major()` gives the currency a minor unit belongs to.
- **Documented:** for such companies Yahoo's `priceToSales`, `enterpriseValue`, `enterpriseToRevenue` and
  `enterpriseToEbitda` are wrong, and `valuationHistory`, where it has rows, has them converted (#80).
- **Documented:** a fund's `equityValuation()` and `trailingPE` can be wrong by a large factor at Yahoo (#78). The
  README shows how to check one against the fund's largest holdings. No behaviour changes.

## 4.1.0 (2027-01-02)

New calls; nothing that compiled against 4.0.0 changes, except that `ScreenField`, a sealed interface, permits
a third type: a `switch` over it without a `default` needs the case `EtfScreenField`.

- **Earnings dates:** `ticker.earningsDates()` gives a company's past reports (moment, fiscal period, EPS
  estimate, actual and surprise) and its next date; `yf.earningsDates(symbols, from, to)` does it for many
  symbols, 200 to a request.
- **Calendars:** `yf.earningsCalendar(from, to)` and `yf.splitCalendar(from, to)`, every listing worldwide, in
  the new package `calendar`.
- **Whole option chains:** `ticker.allOptions()` and `yf.allOptions(symbols)` read every expiration in one
  request per symbol.
- **ETF screener:** `yf.screenEtfs(query)` with `EtfScreenField`.
- **Fixed:** CME Group futures (`ES=F`, `NQ=F`, `CL=F`, `GC=F`) were skipped as `INCOMPLETE` since 2027-01-02, when Yahoo
  stopped sending their daily change. `change` and `changePercent` are now computed from the price and the
  previous close wherever Yahoo leaves them out.

## 4.0.0 (2027-01-01)

Corrections that change types or values, found by comparing the library with other Yahoo clients and
checking each difference against Yahoo.

- **Breaking, fixed:** a fund's `equityValuation()` was upside down. Yahoo sends earnings/price under the name
  `priceToEarnings`, and the same for book, sales and cash flow: SPY's was 0.045 and is now 22.2. The four
  are `Optional`, empty where Yahoo sends 0 (a bond or gold fund); a fund without them keeps its detail. Code
  that inverted the values itself must stop.
- **Breaking, fixed:** `Equity.nextEarnings()` named the last release for most companies. `expected` is gone;
  `nextEarnings()` is now `Optional`, a window (`windowStart`, `windowEnd`, `isEstimate`) that is still ahead,
  and the new `lastEarnings()` is the last release. Replace `nextEarnings().expected()` with
  `nextEarnings().map(NextEarnings::windowStart)`. An equity for which Yahoo has no date is no longer downgraded.
- **Breaking, fixed:** histories of symbols without a currency (LUCYW) or a first trade date (SIWA.F) threw.
  `HistoryMetadata.currency()` and `firstTradeDate()` are `Optional`.
- **Breaking, fixed:** mutual funds without an average volume (FBCCX, FOTDX) were `UNKNOWN_SYMBOL`.
  `Core.averageVolume10Day()` and `averageVolume3Month()` are `Optional<Long>`, and a symbol Yahoo quotes
  without some other basic field (SWVXX) is skipped with the new reason `SkipReason.INCOMPLETE`. A `switch`
  over `SkipReason` needs the new case.
- **Breaking, fixed:** CME Group futures (`ES=F`, `GC=F`, `CL=F`) came back as `Unclassified`, in 3.3.0 too: since
  2026-12-31 Yahoo quotes them without open, high, low, volume and open interest. `Future.session()` and
  `Contract.openInterest()` are `Optional`, and `Future` is no longer `IntradayTraded`.
  **The compiler does not point to this one:** `instrument instanceof IntradayTraded` still compiles but no longer
  matches a future, not even one with a session (`KC=F`). Handle `Future` by itself, with `future.session()`.
- **Changed value, fixed:** `trailingDividend().yield()` was 100 times too small for prices in pence, South
  African cents and agorot, and 1,000 times for Kuwaiti fils: LLOY.L's was 0.0004 and is now 0.042. Code that
  multiplied it itself must stop. `rate` is unchanged, in pounds. `QuoteCurrency` knows `KWF` and `USX` (US cents, as for
  `KC=F`) as minor units, so `isPence()` is true for them, and the new `unitsPerMajor()` gives the factor.
- **Stored JSON:** JSON written by 3.x still reads, except a future stored as `IntradayTraded` (read it as `Instrument`
  or `Quoted`), but keeps the old values: inverted fund multiples, small trailing
  yields, earnings windows that are over. Discard stored snapshots and fund details, or convert them.
- Fixed: valuation history has market cap, enterprise value, forward P/E, PEG and the currency again. Yahoo
  emptied the named series in December 2026; they are read from the coded ones. Past values are as Yahoo
  restated them.
- Fixed: after a report, statements also have cost of revenue, operating and total expenses, tax, R&D, SG&A,
  interest expense, free cash flow, end cash position, net PPE, goodwill and common equity of the new period;
  capital expenditure, total debt and operating revenue for more companies. As in 3.3.0 a value is filled only
  where the company's known ones agree. On 56 companies, hiding each known quarter in turn, 0.2 % of the values
  filled differed by more than 0.1 %; for free cash flow and capital expenditure 2.5 %, mostly restatements of a few
  per cent or less. `EBIT`, `EBITDA` and normalized income still have no usable code.
- Fixed: a history with `"Infinity"` or `"NaN"` in it (SSNLF at `Range.MAX`) threw; those values are now absent.
  Use its raw bars: many of Yahoo's other adjusted closes for it are nonsense too.
- Fixed: a renamed listing Yahoo answers without bars, price or currency (MT.PA) is `NO_DATA`, not an error.
- A statement call sends up to 320 keys per request, from 300, so the added codes cost no further request.
- Docs: the README said the screener and ISIN search were not covered, and now names what is not; the currency
  of price targets, and ratios that mix currencies, are explained.

## 3.3.0 (2027-01-01)

- Fixed: statements have the newest period, and a missing quarter in the middle, for most line items
  ([yfinance#3147](https://github.com/ranaroussi/yfinance/issues/3147)). Yahoo's named series of a
  company that has just reported end a period early; 160 line items are now filled from the coded series
  Yahoo's own pages read. MU's quarter to 2026-11-30 has net income, operating cash flow and total assets,
  so `latest(...)` is no longer empty for them. A code fills only dates the named series lacks, only where it
  agrees with the company's named values, and a trailing figure only when it is the sum of its four
  quarters. `FREE_CASH_FLOW`, `EBIT`, `TAX_PROVISION`, `COST_OF_REVENUE` and others have no known code.
  **Check your `latest(...)` calls for those:** `periods()` of cash flow statements and balance sheets can
  now end a period later than before, so `latest(FREE_CASH_FLOW)` is empty after a report where 3.2.0 gave
  the previous quarter's value; `latestReported(...)` still gives it, with its period.
- Fixed: short histories of CME Group futures (`ES=F`, `GC=F`, `CL=F`) have bars again
  ([yfinance#3208](https://github.com/ranaroussi/yfinance/issues/3208)). Yahoo answers them without bars
  when the request spans seven days or less; the library then sends a second, longer request and returns
  the window asked for. `1wk`, `1mo` and `3mo` bars are then built from the window's daily bars, so such a
  month holds only the days asked for.
- Fixed: the current week of a CME future's `1wk` history had a low of 0. Yahoo's live row for these
  symbols has 0 for open, high and low, and was merged into the week; such a row
  is now dropped, so the week closes at the settlement price, as its daily bars do.
- A statement call sends up to 300 keys per request, from 150: three statements at all frequencies take
  five requests instead of seven.

## 3.2.0 (2027-01-01)

- New: `FinancialStatement.latestReported(item)`, the line item's own newest value with its period (new
  type `fundamentals.ReportedValue`). Yahoo now fills a new period row by row, so after a report
  `latest(NET_INCOME)` can be empty while revenue is there: on 2026-12-31 it was for the quarterly
  statements of MU, ORCL, COST, AVGO, NVDA and WMT
  ([yfinance#3147](https://github.com/ranaroussi/yfinance/issues/3147)). `latest(item)` is unchanged.
- Fixed: `Range.MAX` at `1m` returns bars for CME futures (`ES=F`, `GC=F`) again. Yahoo answers them
  with no bars when asked for seven days or less
  ([yfinance#3208](https://github.com/ranaroussi/yfinance/issues/3208)); the library asked for exactly
  seven and now asks for a minute under eight, the most Yahoo allows, which gives every symbol up to a
  day more. Shorter requests for these futures, such as `5d`, still come back empty.
- Docs: revenue is read from `EQ2CG` (the README still named `EQT07`), and a missing size field of
  `Equity.Valuation` causes no second request.

## 3.1.2 (2026-12-22)

- Fixed: a history over an explicit `[start, end)` period no longer holds rows Yahoo adds outside it
  ([yfinance#3091](https://github.com/ranaroussi/yfinance/pull/3091)). The worst was an intraday window of
  the past ending with the latest price: AAPL's hour from 10:00 on 18 November came back with a flat row
  from 21 December. Also dropped: a bar stamped exactly at `end`, dividends, splits and capital gains
  dated at or after it, a week or month whose first session opens at or after `end` (December for a
  Tokyo window ending on 1 December at 00:00 UTC), trading after `end` merged into the last `1wk` or
  `1mo` bar or used as its close, and the last session's `1d` or coarser row when `start` is after that
  session. `range` queries are not cut, and an open-ended period only at its start. Code that relied on
  the bar at `end` needs a later `end`.
- Fixed: the date of an announced dividend or split (`Equity.corporateActions()`) is the ex-date for
  every exchange from Honolulu to Auckland; in New Zealand during daylight saving time it was a day
  early ([yfinance#3125](https://github.com/ranaroussi/yfinance/pull/3125)).

## 3.1.1 (2026-12-22)

- Dependencies: Feign 13.18 → 13.19 and Jackson 3.3.0 → 3.3.1 (the versions consumers resolve), plus
  Error Prone 2.54.0 and Gradle 9.9.4 for the build. No API change.

## 3.1.0 (2026-12-20)

- New: `Ticker.topAnalysts(equity)` and `YFinance.topAnalysts(equity)`, each analyst firm's current rating
  and split-adjusted price target with Yahoo's scores of the firm on that symbol
  ([yfinance#3072](https://github.com/ranaroussi/yfinance/pull/3072)). New type
  `fundamentals.AnalystRating`. Yahoo has none for some listings (TTE.PA),
  which give an empty list.
- Fixed: 30m bars start at the session open, so a market that opens off the half-hour (NSE at 09:15,
  Tel Aviv at 09:50) gets bars at 09:15 and 09:45 instead of 09:00 and 09:30, the first of which held
  15 minutes only ([yfinance#3096](https://github.com/ranaroussi/yfinance/pull/3096)). Each day uses
  its own session times. Rows at or after a day's close are counted from the close, so NSE's 15:30
  row stays separate, as in Yahoo's own 30m bars.
- `PriceBarResampler.resample(bars, bucket, anchor)` puts the bucket boundaries at `anchor` instead of
  the epoch.

## 3.0.2 (2026-12-17)

- `LineItem.TOTAL_REVENUE` is the reported revenue for banks too. Since December 2026 the library
  read it from Yahoo's coded series `EQT07`, which for a bank is operating revenue (JPM FY2025:
  181.847 bn instead of the 10-K's 182.447 bn); it now reads `EQ2CG`, as upstream yfinance does
  ([yfinance#3086](https://github.com/ranaroussi/yfinance/pull/3086)). For AAPL, KO and TTE.PA the
  two codes carry the same values.
- `DILUTED_EPS`, `BASIC_EPS`, `DILUTED_AVERAGE_SHARES`, `BASIC_AVERAGE_SHARES` and
  `DIVIDEND_PER_SHARE` are back in income statements at every frequency. Yahoo now answers their
  named keys with no values for every symbol probed; the library requests their coded series
  (`EQ4P8`, `EQBQ4`, `EQAFC`, `EQEZO`, `EQNN0`) in their place, in the same requests
  ([yfinance#3086](https://github.com/ranaroussi/yfinance/pull/3086),
  [#3102](https://github.com/ranaroussi/yfinance/pull/3102)). `EBITDA`, `NORMALIZED_BASIC_EPS` and
  `NORMALIZED_DILUTED_EPS` are empty too, and stay so: no code is known for them.

## 3.0.1 (2026-12-09)

- The 5d case of a European bar served without a close was never seen live: between two Paris and
  London sessions (20:45–09:47 GST, 2026-12-08/09, 14 hourly attempts) Yahoo served TTE.PA's and
  VOD.L's last 5d bar with its close every time, while the same hours give the bar without one at
  1d and 1wk. The 5d handling of the fill and of the live row after it stays as a guard, tested on
  the 1wk capture relabelled 5d.

## 3.0.0 (2026-12-08)

- **Breaking:** `Equity.Valuation`'s `marketCap` (`Optional<BigDecimal>`),
  `sharesOutstanding` and `impliedSharesOutstanding` (`Optional<Long>`), and `Session.volume`
  (`Optional<Long>`, on every class with a session) are optional. Yahoo withholds them by client
  region: on 2026-12-08 a client on a GitHub US runner got RELIANCE.NS and TCS.NS without market
  cap or share counts, in the quote row and in every quoteSummary module alike, and the BSE Sensex
  (^BSESN) without volume, while a client in the UAE got all of them. As required fields they
  downgraded those equities and that index to `Unclassified` for US users. A missing value no
  longer downgrades, and one the quote row lacks no longer costs the quoteSummary fallback request
  it did while required: it stays empty (a probe of about 420 symbols on 2026-12-08 found
  quoteSummary never holding one the quote row lacked). A market cap or share count of 0 is Yahoo's placeholder for "no value" and is
  now empty rather than 0; a volume of 0 is kept (Yahoo serves 0 for FX pairs and most indices).
  The preferred share BAC-PL, which Yahoo serves without market cap or implied share count and
  with a share count of 0 from both regions, is now an `Equity` with all three empty rather than
  `Unclassified`. To migrate: read the four fields as `Optional`s
  (`valuation().marketCap().orElse(...)`, `session().volume().ifPresent(...)`), and add
  `Optional.of(...)` where code constructs `Equity.Valuation` or `Session`.

## 2.1.0 (2026-12-08)

- Fixed: income statements carry `TOTAL_REVENUE` again. Since early December 2026 Yahoo answers
  `annualTotalRevenue`, `quarterlyTotalRevenue` and `trailingTotalRevenue` without values, for
  every symbol probed, so the row was missing from every income statement. finance.yahoo.com now
  reads revenue from coded series (`EQT07_12M`, `EQT07_3M`, `EQT07_TTM`) on the same endpoint; the
  library requests those in place of the named keys and maps them to `TotalRevenue`. Their values
  match the old ones (AAPL FY2023, and the four quarters to 2026-06-30 of AAPL and TTE.PA against
  the quote summary's trailing revenue); banks (JPM) have them too. The trailing series holds the
  latest quarter end only, where the named trailing series (e.g. `trailingNetIncome`) hold two, so
  the earlier trailing period has no revenue.
- Yahoo stopped serving the market-cap, enterprise-value, forward-P/E and PEG history in early
  December 2026 (the series answer without values, and the statistics page dropped its Valuation
  Measures table). `valuationHistory(...)` rows keep trailing P/E, price/sales, price/book,
  EV/revenue and EV/EBITDA; `marketCap`, `enterpriseValue`, `forwardPE`, `pegRatio` and
  `currency` (read from the money values only) come back empty. The API is unchanged, so the
  values return if Yahoo serves them again.
- Fixed: the bar of the latest completed session is no longer dropped from daily and weekly
  history when Yahoo serves it without a close, as it did for Paris and London listings (TTE.PA,
  MC.PA, VOD.L) between two sessions on 2026-12-08, at `1d` and `1wk`. Such a bar was dropped as
  incomplete, so the last session was missing from daily history and the current week from weekly
  history (or, where Yahoo's live row followed, replaced by that row stamped mid-week). The bar now
  keeps its open, high, low and volume and gets the chart's `regularMarketPrice` as its close and
  `adjClose` (nothing after it to adjust for), only when it is the last bar (or the last but one,
  followed by Yahoo's live row in its period), the chart's `regularMarketTime` falls in its period in
  the exchange's zone (the day at `1d`/`5d`; the week, month or quarter at `1wk`/`1mo`/`3mo`; never at
  an intraday interval) and the price lies within its low and high. Otherwise it is dropped as
  before. Upstream yfinance keeps such a row with a NaN close. At `1d` and `5d`, when the filled
  bar is followed by Yahoo's live row on the same exchange date, that row is the same session and
  is dropped, which would otherwise appear twice (upstream keeps the live row at `1d` and merges it
  at `5d`; here the bar stamped at the session's open stays, with its own volume). At `1wk`, `1mo`
  and `3mo` the row goes through the live-row fold below, like any other. When the bar cannot be
  filled, the row is kept as before. The live-row fold now compares closes at the bars' float
  precision, so a filled close equal to the row's drops the row instead of merging it and counting
  the session's volume twice.
- `WireEnum.find(values, wire)` resolves a wire value to `Optional<E>`, empty when no constant
  matches: the non-throwing companion of `fromWire`, which now delegates to it (same exception and
  message).
- `Ticker.news(tab, count)` / `YFinance.news(...)` honour counts above ten again, and the items come
  newest first ([yfinance#3018](https://github.com/ranaroussi/yfinance/pull/3018)). Yahoo's news
  gateway now stops a stream at ten entries unless the request sizes it (`mlRecsInput.count`), so
  any count above ten returned ten items; the request now sizes the stream at 200 and reads it in
  pages of fifty with Yahoo's cursor, one request per page, at most five. A count of fifty or less
  is one request unless Yahoo drops entries from that page (an entry it could not hydrate or one
  missing a required field); then further pages are read until the count is met or the stream
  ends. An item published or updated between two page requests can make a page repeat an item
  already read: the repeat is skipped, so each item comes back once in Yahoo's order, and paging
  goes on until `count` distinct items are in hand. A failed request on any page fails the whole
  call; the items of earlier pages are not returned. A single larger request leaves the entries
  past about the first fifty unserved. The ranking is now recency only, where it was the quote page's mix of recency,
  relevance and a few featured items at the head: items are newest first by the time Yahoo last
  updated them, so an item updated after publication can come before a newer one by `published`.
  `Ticker.news()`'s Javadoc no longer promises "the ten latest items" of a stream that was not
  ordered. Upstream's `Outlink` items are not mapped: none appeared in a live probe of eleven
  symbols on 2026-12-07.
- `Equity` gains `corporateActions` (`List<CorporateAction>`), after `postMarket`: the dividends and
  splits Yahoo shows as announced, Python's `Ticker.corporate_actions`
  ([yfinance#3073](https://github.com/ranaroussi/yfinance/pull/3073)). New types
  `instrument.CorporateAction` (`type`, `date`, `amount`, `splitRatio`, `header`, `description`) and
  `enums.CorporateActionType` (`DIVIDEND`, `SPLIT`). Upstream requests the `corporateActions`
  quoteSummary module; the v7 quote row the snapshot already reads carries the same list, so no
  request is added. The date is Yahoo's midnight in the exchange's zone rounded to the nearest UTC
  day, upstream's rule (the ex-date for a dividend). An entry with an unknown or missing type, or
  without a date, is dropped at DEBUG. Code that calls `Equity`'s constructor or deconstructs it in
  a record pattern must add the component.
- `YFinance.tickers` takes any `Collection<Symbol>` (was `List<Symbol>`), as `instruments`,
  `histories` and `options` already did, so a `Set<Symbol>` needs no `List.copyOf`
  ([yfinance#3055](https://github.com/ranaroussi/yfinance/pull/3055)). `Tickers.symbols()` and the
  outcomes follow the collection's iteration order. Source-compatible; code compiled against 2.0.0
  must be recompiled.
- `1wk`, `1mo` and `3mo` histories no longer end with Yahoo's extra row stamped at the last trade
  time inside the last bar's period ([yfinance#3013](https://github.com/ranaroussi/yfinance/pull/3013)).
  When the bar's close is the row's, the bar is taken to hold the row's session and the row is
  dropped (it was a duplicate bar whose volume counted the session twice). Otherwise the row is
  merged into the bar (higher high, lower low, the row's close and `adjClose`, summed volume): the
  bar holds only the sessions Yahoo has rolled into it, which lags the close by hours to days (on
  2026-12-08, thirteen hours after the close, the December 1mo bars of AAPL and other symbols still
  stopped at 12-04), so a completed session is merged like an open one. Known limitation: a bar that
  already holds the session but closes at another price than the row (the row's last price and the
  bar's session close can differ slightly) gets the session merged a second time, doubling that
  session's volume; dropping by any other rule would instead leave the bar a whole session stale.
  Yahoo can also lag an earlier session (on 2026-12-08 the Tokyo December 1mo bars still lacked
  12-07, which their 1wk bars held); such a bar keeps the right close but lacks that session's
  volume, high and low, and the library cannot see it without the daily bars.
  The week test is the ISO week in the exchange timezone, so a week bar that starts on a Tuesday after a holiday does not absorb the next Monday. `5d` keeps
  its last row: each 5d bar Yahoo serves is a single session (except the row after a bar whose
  missing close was filled, which is that bar's session and is dropped at `5d`; see above).
- `InsiderHolder` gains `positionIndirect` (`Optional<Long>`) and `positionIndirectDate`
  (`Optional<Instant>`), after `positionDirectDate`
  ([yfinance#3051](https://github.com/ranaroussi/yfinance/pull/3051)). The indirect holding was
  dropped before, so an insider who holds only indirectly (several of TSLA's directors) showed no
  position at all. Code that calls the record's constructor or deconstructs it in a record pattern
  must add the two components.
- `EquityDetail.AnalystView` gains `epsMethodology` (`Optional<EpsMethodology>`, new enum `GAAP` /
  `NORMALIZED`), after `growthEstimates`: the accounting basis of the EPS lists, read from the
  `defaultMethodology` Yahoo sends beside them
  ([yfinance#2999](https://github.com/ranaroussi/yfinance/pull/2999)). Yahoo serves each ticker's
  EPS on its own default basis (GAAP for AAPL, normalized for PLUG, TSLA and TTE.PA), and nothing
  said which. Code that calls the record's constructor or deconstructs it in a record pattern must
  add the component.
- `YFinance.detail(Equity, EpsMethodology)`, `YFinance.equityDetails(Collection<Equity>,
  EpsMethodology)` and `Ticker.detail(Equity, EpsMethodology)` fetch equity detail with the EPS lists
  on a chosen basis, Python's `methodology=` on the four EPS getters
  ([yfinance#2999](https://github.com/ranaroussi/yfinance/pull/2999)). The request asks for Yahoo's
  `earningsTrendGaap`/`…NonGaap` and `earningsHistoryGaap`/`…NonGaap` modules alongside the
  default two, still one request per equity. The four EPS lists are read from those variants only:
  when Yahoo answers none, they are empty and `epsMethodology` is empty, never the default basis
  under the requested label. Revenue and growth estimates, the same on either basis, come from the
  default `earningsTrend`, so they are there whatever the variants hold.
- `EquityDetail.FinancialHealth` gains `yearlyRevenueEarnings` (`List<RevenueEarningsYear>`),
  `quarterlyRevenueEarnings` (`List<RevenueEarningsQuarter>`) and `revenueEarningsCurrency`
  (`Optional<QuoteCurrency>`), after `earningsGrowth`: Python's `Ticker.earnings` /
  `quarterly_earnings`, revenue, net income and profit margin for the last four fiscal years and
  quarters, from Yahoo's quoteSummary `earnings` module
  ([yfinance#3071](https://github.com/ranaroussi/yfinance/pull/3071)). Equity detail requests that
  module with the others, so it is still one request per equity. A quarter keeps Yahoo's calendar
  label (`4Q2025`) and the issuer's fiscal one (`1Q2026` for Apple). A row without its period is
  dropped; the lists are empty when Yahoo serves none (AIA, 1299.HK, has years but no quarters).
  Code that calls the record's constructor or deconstructs it in a record pattern must add the
  three components.

## 2.0.0

### Exceptions

1. `YFinanceException` is `abstract sealed`. Every exception class is `final` or `sealed`;
   consumers can no longer subclass them or instantiate the base.
2. `YFHttpException` no longer extends `YFDataException`; `catch (YFDataException)` no longer
   catches HTTP errors.
3. New `YFTransportException` (retryable) replaces `YFDataException` for I/O failures, timeouts,
   "Canceled" and interrupts. `YFDataException.isRetryable()` is always `false`. An interrupt while
   OkHttp opens a new connection (or already pending when a call needs one) is one of them, with the
   interrupt flag set; it escaped as an `UndeclaredThrowableException` with the flag cleared, from a
   batch too. So is an interrupt while OkHttp waits for another thread's first load of its public
   suffix list (parsing a cookie); it escaped as a raw `IllegalStateException`, from a batch too.
4. `YFHttpException.isRetryable()` is `true` only for 500/502/503/504 (was `>= 500`).
5. A 5xx whose backoff cannot fit the call timeout is a `YFHttpException` with that status (was an
   I/O `YFDataException`).
6. An interrupted batch fetch is a retryable `YFTransportException` (was a non-retryable
   `YFDataException`).
7. New `YFGranularityMismatchException` (`requested()`, `fetched()`, `served()`); new constructors
   with a cause on `YFHttpException`, `YFMissingDataException`, `YFSkippedException`;
   `YFHttpException.yahooEnvelope()`/`yahooCode()`/`yahooDescription()`.
8. `YFClassMismatchException`'s constructor takes, and `requested()` returns,
   `Class<? extends Instrument>` (was `Class<?>`); new `symbol()`.
9. The transport message adds the path: `I/O error calling Yahoo Finance for <path>`.

### History

10. `Range.MAX` is sent as `period1`/`period2`. With 1d and coarser intervals it now returns daily
    (or the requested) bars where Yahoo used to coarsen. With intraday intervals it is a fixed
    lookback instead of Yahoo's own answer: 7 days for 1m; 59 days for 2m, 5m, 15m, 30m and 90m;
    729 days for 60m and 1h. A 30m history begins at the first 30-minute boundary inside the
    lookback.
11. A history whose served granularity differs from the fetched interval throws
    `YFGranularityMismatchException` instead of returning the bars.
12. Chart not-found is `YFSkippedException(NO_DATA)` on `Ticker` and `Skipped` in `histories(...)`
    (was `YFHttpException`/`YFDataException` and `Failed`). The same applies to options for an
    unknown symbol, whether Yahoo answers with the `optionChain` not-found envelope or, as it does
    today, a 200 with an empty or missing `result` (was `YFHttpException` or `YFDataException`, and `Failed`).
13. New `SkipReason.NO_DATA`; exhaustive `switch`es over `SkipReason` must handle it.
14. 30m: errors are no longer re-wrapped with `" (30m resampled from 15m)"`;
    `metadata().dataGranularity()` is `30m` (was `15m`). A 30m bar's volume is absent unless every
    15m bar in it has one (was the sum of those that did); `PriceBarResampler.resample` applies the
    same rule to any bars. A 30m window that starts off a 30-minute boundary (an explicit start, or
    `Range.MAX`'s lookback) begins at the next boundary (was a first bar built from the 15m bars
    Yahoo served after the start, stamped before it, with the wrong open, high, low or volume).

### Other behaviour

15. A quoteSummary 404 that is not quoteSummary's own not-found envelope (code `Not Found`) is a
    `YFHttpException(404)` (was treated as "no result"), so detail and the snapshot fallback report
    it as `Failed`.
16. Numeric chart volume, option volume and open interest that are not whole non-negative `long`s
    are `Optional.empty()` (were truncated, or failed the response). A non-numeric string still
    fails the response.

### JSON and modules

17. JSON: `Instrument` gains `assetClass`, `Outcome` gains `status` (and `Failed` keeps
    `retryable`). Exceptions serialize as `YFError` (no stack trace). `Symbol`/`Isin` are plain
    strings. JSON without the discriminators no longer reads. A `List<Quoted>`, `List<Fund>` or
    `List<IntradayTraded>` reads back.
18. `Outcome.Status` and `Outcome.status()` are new.
19. `jackson-annotations` is an `api` dependency and a `requires transitive` module.

### Migrating from 1.x

- Catch `YFinanceException` (or `YFHttpException` explicitly) where `catch (YFDataException)`
  caught HTTP errors.
- Catch `YFTransportException` (or `YFinanceException`) where `catch (YFDataException)` caught I/O
  failures and timeouts: they are no longer `YFDataException`s.
- Handle `YFSkippedException` with `SkipReason.NO_DATA` (`Skipped` in batches) where an unknown or
  delisted symbol's history or options came as a `YFHttpException` or `YFDataException` (`Failed`
  in batches).
- Decide whether to retry with `isRetryable()`, not with the cause: a transport failure is now its
  own type, and a `YFDataException` is never retryable.
- Handle `SkipReason.NO_DATA` in exhaustive `switch`es over `SkipReason`.
- Pass a `Class<? extends Instrument>` (a class literal such as `Etf.class` already is one) where
  code constructs a `YFClassMismatchException` from a `Class<?>`, and read `requested()` as one.
- Expect daily bars from `Range.MAX` with a `1d` interval, and a `YFGranularityMismatchException`
  where Yahoo serves other bars than requested, instead of silently coarse bars.
- Read a `Batch<X>` from JSON with a `TypeReference`
  (`mapper.readValue(json, new TypeReference<Batch<Instrument>>() {})`); see the README's
  Serialization section.
