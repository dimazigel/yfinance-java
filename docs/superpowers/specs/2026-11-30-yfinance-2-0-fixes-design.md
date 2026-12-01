# Design: yfinance-java 2.0.0 — history, error model, JSON round-trip, volume

Date: 2026-11-30. Status: Approved by the owner 2026-11-30. Base: `origin/main` 84194ca (tag `v1.0.1` plus the dependabot bumps: Jackson 3.2.4, OkHttp 5.5.1, Feign 13.17, Error Prone 2.52.0, NullAway 0.14.3).

Paths below are relative to `src/main/java/io/github/dimazigel/yfinance/` unless they start with `src/`, `docs/` or a top-level file. Line numbers are from the tree at 84194ca. Only Gradle files differ between local `main` and `origin/main`, so the source citations hold for both.

## Calls made by the author

Every decision marked *(author's call)* below, one line each, for the owner to check.

- Jackson 2 is unsupported, though expected to work (section 3).
- No bar-spacing heuristic or backstop; ztrade's 2026-11-27 run (Yahoo reported `1wk`/`1mo`) is planning evidence only, and C1 re-captures it. If C1 echoes `1d` instead, the plan stops at step 1 and reports it (section 4, 6.2, D2).
- The intraday MAX caps take 1 day off the 60 d and 730 d limits (D1).
- `THIRTY_MINUTES` has its own `MAX_LOOKBACK` entry, equal to the 15m cap (D1).
- `5d`/`1wk`/`1mo`/`3mo` are compared literally; an alias is added only if C13/C14 show a different label, before the check is enabled (D2).
- `YFGranularityMismatchException` carries requested, fetched and served intervals (D2).
- On the 30m path, `dataGranularity` reports 30m after a passing check (D2).
- The 30m path no longer re-wraps errors; `Interval.THIRTY_MINUTES` gains Javadoc with the 15m hint (D3).
- The exception hierarchy is sealed: consumer subclasses and nearest-type JSON logic are dropped (6.3, D4, D15).
- The decoder records the envelope key; `YFHttpException.yahooEnvelope()` is public (D4, D8).
- `YFClassMismatchException`'s constructor parameter and `requested()` are `Class<? extends Instrument>`, and it gains `symbol()` (D4).
- Every public exception declares `serialVersionUID` (D4).
- `YFHttpException.isRetryable()` is true only for 500/502/503/504 (D5).
- `YFinanceExceptionTest` reads README's error table, with machine-readable cells (D5).
- An interrupted batch fetch is a retryable `YFTransportException` (D6).
- A 5xx whose backoff cannot fit the budget returns that 5xx (D7).
- New `SkipReason.NO_DATA` (D9).
- Not-found rule: a 404 is "no data" only under the endpoint's own envelope key (`chart`, `optionChain`, `quoteSummary`) with code `Not Found`; a `finance` or any other 404 stays `YFHttpException`, quoteSummary's C9 fallback aside; C15 captures a wrong path (D9).
- Options: if C8 shows an unknown symbol answers 200 with `result` empty or missing, that is `YFSkippedException(NO_DATA)`; a present result without `expirationDates` stays `Optional.empty()` (D9).
- quoteSummary: if C9 shows no `Not Found` envelope, a 404 described `Quote not found for symbol` is the no-data answer, with today's outcome (`Optional.empty()`, detail `Skipped(UNKNOWN_SYMBOL)`); any other 404 is `YFHttpException`, so detail and snapshot fallback become `Failed` (D9).
- `TransientCrumbFailure` is removed (D10).
- Tier interfaces are annotated; if the round trip fails on 3.2.4, only `Instrument` is, and the tier interfaces leave the guarantee, README and covered set (D13).
- No `requireTypeIdForSubtypes = FALSE` (D13).
- `FundDetail` is left unannotated (D13).
- New `Outcome.Status` and `status()` (D14).
- `Symbol` and `Isin` serialize as plain strings through a validating creator (D16).
- Qualified `opens` only if the module-path smoke test needs them (D17).
- A negative count is dropped (D18).
- A non-numeric string count still fails the response; no count-specific string path (goals, D18).
- The public count type stays `Optional<Long>` (D18).
- ztrade's measurements are planning evidence only; every case is re-captured through the library's capture class (D19).
- `AGENTS.md:66` compatibility wording (D20).
- Ship 2.0.0; if GitHub Packages refuses the re-upload (or the pre-check answers 200), ship 2.0.1 via the `version` input and say so in the release notes (section 11).

## 1. Intent and why

The owner asked to "fix all the issues in yfinance-java first … free to redesign and reimplement from scratch. do it properly", then ruled "breaking changes are fine, go 2.0.0". This document fixes six defects and the related defects found while mapping the same code. It takes the breaking route wherever that gives a cleaner contract than a compatible patch.

1. **`Range.MAX` returns coarse bars.** `HistoryService.fetch` sends `range=max` (`internal/service/HistoryService.java:73`). For long histories Yahoo then serves weekly or monthly bars under an `interval=1d` request. An explicit `period1=-2208988800` (1900-01-01T00:00Z) is the known way to get daily bars.
2. **Nothing checks the served granularity.** `meta.dataGranularity` is parsed (`internal/dto/chart/ChartResponse.java:37`, `internal/mapper/MapperSupport.java:87-98`) but never compared with the requested interval, so coarse bars pass as daily. `market/HistoryMetadata.java:21-24` and `README.md:324-326` even document that the granularity "may differ".
3. **A chart "No data found" is a plain HTTP error.** A 404 with Yahoo's envelope surfaces as `YFHttpException` (`HistoryService.java:70`; stub `src/test/.../testsupport/YahooDispatcher.java:137-143`). `Tickers.histories` therefore yields `Failed`. That contradicts `README.md:187-188`: "a symbol Yahoo does not know is an exception on `Ticker` and a `Skipped` outcome in a batch".
4. **Transport failures and bad data share one type.** `YFDataException.isRetryable()` is `getCause() instanceof IOException` (`exception/YFDataException.java:21-24`). An I/O failure and an unusable answer are the same class, and retryability depends on who wrapped what.
5. **The public model does not read back from its own JSON.** `Instrument` (`instrument/Instrument.java:11`) and `Outcome` (`batch/Outcome.java:16`) are sealed interfaces with no type information. `Outcome.Failed` (`Outcome.java:98`) holds a `YFinanceException`, which Jackson writes as a Throwable bean, stack trace included. On a default mapper that JSON reads back as a bare `YFinanceException`, with the subtype, status and retryability lost; on a strict mapper (`FAIL_ON_UNKNOWN_PROPERTIES`) it fails on `retryable`. `Batch<Instrument>` and `ScreenResult` cannot be read back at all.
6. **Volume decoding is lossy.** Chart volume is `List<@Nullable Long>` (`ChartResponse.java:58`), and option `volume`/`openInterest` are `@Nullable Long` (`internal/dto/options/OptionChainResponse.java:36-37`). All three decode through `RawAwareNumberModule`'s `JsonNode::asLong` (`internal/http/RawAwareNumberModule.java:22`). A probe on Jackson 3.1.8 showed a fractional value truncated (1.5 → 1) and a value beyond the `long` range failing the whole response as "malformed JSON". The behaviour on the pinned 3.2.4 is unverified (no 3.2.x jar is cached offline): it either truncates or fails the response. A red test pins whichever it is before the fix. The design below is correct in both cases. *Correction after the build (2026-11-30):* the red run on 3.2.4 showed both: a fractional option count was truncated (`1.5` decoded as `1`), and a chart volume of `9.3e18` failed the whole response (`asLong()` "not in 64-bit long range"). A non-numeric `"N/A"` already failed the response on the `Long` DTO.

**Found during mapping** (same areas, also fixed here):

- **F1.** The 30m path re-wraps every `YFDataException` as a new plain `YFDataException` (`HistoryService.java:48-51`). A 5xx loses `status()` and its retryability, and an I/O failure becomes non-retryable because its direct cause is no longer an `IOException`. This is the only place in the library that re-wraps a library exception into a different type, losing its status and retryability. (`internal/auth/CrumbStore.java:191` re-wraps a `YFAuthException` as a `YFAuthException`, which loses neither.)
- **F2.** `YFHttpException.isRetryable()` is `status >= 500` (`exception/YFHttpException.java:20-24`), but `TransientErrorRetryInterceptor` retries only 500/502/503/504 (`internal/http/TransientErrorRetryInterceptor.java:106-108`). A 501 or 505 reports itself retryable.
- **F3.** A 5xx whose backoff cannot fit the call timeout hides the real status. The interceptor closes the response (`:82`), then throws `InterruptedIOException("retry wait … exceeds …")` (`:93`). That surfaces as a retryable "I/O error".
- **F4.** Interrupts are classified inconsistently. One raised inside an interceptor (`TransientErrorRetryInterceptor.java:98-100`, `AdaptiveRateLimitInterceptor.java:110-112`) becomes a retryable I/O `YFDataException`. One raised in `FanOut.join` becomes a non-retryable `YFDataException` (`internal/batch/FanOut.java:85-87`).
- **F5.** `CrumbStore.TransientCrumbFailure` (`internal/auth/CrumbStore.java:300-310`) is a rate-limit or transport condition typed as `YFAuthException`. Only the caller-less `getCrumb()` (`:82-95`) can leak it.
- **F6.** Strict mappers (`FAIL_ON_UNKNOWN_PROPERTIES`) reject the model's own JSON. The reason is the getter-only properties `QuoteCurrency.isPence()` (`instrument/QuoteCurrency.java:28`) and `Outcome.Failed.isRetryable()` (`Outcome.java:110`).
- **F7.** The only chart fixture is hand-made (3 bars, round volumes such as 50000000, timestamp 1700000000, and a `"bogus-range"` in `validRanges`). Two commits wrote it: cf10340 and 8744f86. `AGENTS.md:60` nevertheless lists "one chart" among the real captures. The dispatcher serves it for every chart query (`YahooDispatcher.java:137-143`). No test can see issues 1–3 against real payloads.
- **F8.** quoteSummary turns any 404 into "no result" (`internal/http/RawQuoteClient.java:72-81`). A retired or mistyped path would become `UNKNOWN_SYMBOL` for every symbol.

## 2. Goals

- `Range.MAX` returns the finest bars Yahoo holds for the requested interval. When it does not, the call fails loudly.
- A history whose served granularity differs from the fetched interval never reaches the caller as data.
- A chart or options symbol Yahoo has no data for is a `Skipped` outcome in a batch and a `YFSkippedException` on `Ticker`, consistent with snapshots and details.
- Exception types are disjoint by cause: transport, rate limit, auth, HTTP status, unusable data. `isRetryable()` is a function of the type and its own fields, never of the cause chain.
- Every result type the facade returns writes to JSON through a Jackson 3 `JsonMapper` and reads back into an equal value, on a default mapper and on a strict one (`FAIL_ON_UNKNOWN_PROPERTIES`), with no library module. This includes `Batch`, sealed `Outcome`, sealed `Instrument` and failures. The exact scope and wording are in D17.
- A numeric volume or open-interest value that is not a whole non-negative `long` drops that one datum. It never truncates and never fails the response. A non-numeric string count (such as `"N/A"`) still fails the response as malformed, as it does for every `BigDecimal` field *(author's call; D18)*.
- Real captures back every chart and options behaviour the tests assert.

## 3. Non-goals

- Changing other `Range` values (`5y`, `10y`, `ytd` …) into periods. There is no evidence they coarsen. Capture C3 records `5y`/`10y` so a later change has data.
- History repair. This covers Python's `repair=True`, dropping a trailing bar after `end`, and resampling 1wk/1mo from 1d.
- Snapshot volume (`instrument/Session.volume`, `long`, read through `JsonValues`). A fractional value there fails the instrument loudly. That is the documented never-coerce rule (feign-jackson3 design §10 correction), not a defect.
- Screener inputs (`ScreenQuery`, `ScreenOptions`, `ScreenField`) as JSON. Their constant names collide between the two field enums, and `Condition.values` is `List<Object>`.
- Configuration records (`http/EndpointConfig`, `AdaptiveRateLimitConfig`, `RetryConfig`) as JSON. They hold an OkHttp customizer, a `CookieJar` and a `Clock`.
- Jackson 2 as a supported consumer *(author's call)*. The annotations used exist in Jackson 2, so it is expected to work with the jdk8 and jsr310 modules, but it is untested: `DependencyHygieneTest.java:38-43` forbids Jackson 2 on the test classpath. The README states this.
- `Retry-After` in HTTP-date form. It stays "absent", as today (`internal/http/YahooErrorDecoder.java:84-94`).

## 4. Anti-goals

- No blanket "404 means not found" rule. Not-found is classified per endpoint from Yahoo's answer (D9).
- No library `Module`, `ObjectMapper` or `JsonMapper` for consumers, and no Jackson databind type in a public signature (`AGENTS.md:22`, `DependencyHygieneTest`).
- No compatibility shims, deprecations or legacy JSON readers. This is a major release, and nothing promised a JSON form before.
- No silent coercion. A dropped datum is logged at DEBUG, and a wrong-granularity history throws.
- No bar-spacing heuristics *(author's call)*. Yahoo reports the interval it served in `meta.dataGranularity` (D2), so the check on that field is enough.

## 5. Constraints

- **Build.** `./gradlew build` runs Error Prone, NullAway (JSpecify, `onlyNullMarked`) and `-Werror` on main code. It also runs doclint `all,-missing` on the exported packages, so every new public member gets Javadoc. Then come Spotless, the JaCoCo floor (85 % line, 60 % branch, over the whole bundle) and `moduleSmokeTest` (`AGENTS.md:16, 22`).
- **`build` does not compile `src/integrationTest`** (`build.gradle.kts:251-264`). Only CodeQL (`.github/workflows/codeql.yml:45`) and the weekly live job (`.github/workflows/live.yml:35`, `./gradlew integrationTest`) do, so `./gradlew compileIntegrationTestJava` is an explicit gate.
- **Model rules** (`AGENTS.md:53-54, 64`). Records with immutable collections. No `@Nullable` in the public model packages; absence is `Optional`. Compact-constructor guards only for invariants the constructor reads. The `exception` package is not in the no-`@Nullable` list, and `YFRateLimitException` already takes a `@Nullable` constructor argument with an `Optional` accessor; new exception fields follow that precedent.
- **Mapping rule** (`AGENTS.md:58`). An unmappable datum is dropped and logged at DEBUG. Structural breakage throws `YFDataException`.
- **Logging** (`AGENTS.md:65`). Fluent SLF4J. The `history`/`options` op scopes stay. WARN only for degraded or gave-up. Never log an exception the library also throws.
- **Testing.** Fixture-first and offline. Captures go only through `YahooClientFactory.apiClient(EndpointConfig.production())` in a `@Tag("live")` test, never curl (`AGENTS.md:60-61`). Recording needs live Yahoo, so it is a plan step the owner runs; nothing in this document was captured.
- **JPMS** (`src/main/java/module-info.java`). Model packages are exported, not opened. Jackson annotations are a non-transitive `requires` today (`:14`).
- **Sealing and the classpath.** Unit tests run on the classpath, where a sealed class's permitted subclasses must live in the same package. Every exception subclass sealed in D4 lives in `exception`.
- **Release** (`RELEASING.md` Notes, `.github/workflows/release.yml`). The package version `2.0.0` was published and withdrawn on 2026-10-02. The tag `v2.0.0` was never used (the withdrawn releases used the bare tag `2.0.0`). 2.0.0 ships; if GitHub Packages refuses the re-upload, 2.0.1 does (section 11).

## 6. Approaches

The owner chose the breaking 2.0.0 route. For each area below, the options were weighed on contract clarity, not on compatibility.

### 6.1 `Range.MAX`

- **A. Translate MAX into a period inside `HistoryService`** *(pick)*. For 1d and coarser, send `period1=-2208988800`. For intraday, send `now − cap(interval)`. `HistoryQuery` keeps `Range.MAX` as the caller wrote it. One place changes, and the wire form shows in the existing `RequestLogInterceptor` DEBUG line.
- B. Remove `Range.MAX` and make callers pass a period. This pushes Yahoo's per-interval lookback rules onto every caller, and `Ticker.dividends()`/`splits()` would need the same logic anyway.
- C. Turn every range into a period. That fixes no observed defect, and it changes `ytd` and `1d` semantics (session-aligned on Yahoo's side).

### 6.2 Granularity

- **E. Compare the served `dataGranularity` with the fetched interval and throw a dedicated non-retryable exception on a mismatch** *(pick)*.
- F. Log a WARN and return the bars. Callers that don't read logs store weekly bars as daily, which is the defect.
- G. Add the served interval to `PriceHistory` and let callers check it. Every caller would have to remember to.
- E′. A bar-spacing backstop. Rejected *(author's call)*: Yahoo reports the served interval in `dataGranularity` (D2), so the backstop would detect nothing the check misses.

### 6.3 Exception model

- **B′. Disjoint sealed tree** *(pick; sealing is the author's call)*. Its shape: `YFTransportException`, `YFRateLimitException`, `YFAuthException` and `YFHttpException` directly under an abstract `YFinanceException`, and `YFDataException` ("Yahoo answered, unusable"), never retryable, over missing-data, skip, class-mismatch and granularity-mismatch.
- B. The same tree, but with `YFHttpException` kept under `YFDataException`. Then "`YFDataException` is never retryable" is false for a 5xx, and `catch (YFDataException)` keeps catching transient HTTP errors. Without the compatibility constraint, there is no reason to keep that.
- C. One exception class with a `Kind` enum. It loses typed accessors (`status`, `retryAfter`, `reason`, `actual`) and catch-by-type, and it fits the `Tickers.fetchOne` catch ladder (`Tickers.java:132-140`) badly.

**Why seal (author's call).**
- A closed set lets the JSON form name the exact type with no "nearest public type" fallback.
- Retryability is defined once per type, with no consumer override to preserve.
- `switch` over an error is exhaustive.

The cost is that consumers cannot subclass, and a future exception type is a breaking change. That is acceptable for an error taxonomy that is part of the contract. Consumer subclasses are dropped, and so is the "nearest public type" logic an open tree would need in the JSON form (D15).

### 6.4 JSON

- **A + C + D** *(pick)*.
  - Jackson annotations on the sealed model types.
  - Exceptions serialize through a public error record (`@JsonValue`/`@JsonCreator`).
  - A reflective round-trip test plus a README guarantee.
- B. A library-provided Jackson `Module`. It violates `AGENTS.md:22`, and it ties consumers to databind 3 types.
- Custom Throwable bean annotations on each exception class. Jackson's Throwable bean handling is fragile; the error-record route was proven by a probe (on 3.1.8; re-checked by the new test).

### 6.5 Volume

- **H. Decode as `BigDecimal` and map with `longValueExact()`, dropping a non-integral or out-of-range datum** *(pick)*.
- K. A strict global `Long` deserializer. It turns a per-datum problem into whole-response failures for every `Long` in every DTO.
- I/J. A public `BigDecimal` volume type. Volume is a count; a fraction is bad data, not precision to keep.

## 7. Decisions

### History

**D1. `Range.MAX` is sent as an explicit period.** `HistoryService.fetch` (`HistoryService.java:61-79`) resolves `range == MAX` before calling `ChartApi.chart`. `range` is then sent as `null`, with `period1`/`period2` set as follows. `period2` is `clock.instant()` in every case (the service clock, field `HistoryService.java:29`).

| fetched interval | `period1` |
|---|---|
| `1d`, `5d`, `1wk`, `1mo`, `3mo` | `-2208988800` (1900-01-01T00:00:00Z), a constant `HistoryService.EARLIEST` |
| `1m` | `now − 7d` |
| `2m`, `5m`, `15m` (and so `30m`, fetched as 15m), `90m` | `now − 59d` |
| `60m`, `1h` | `now − 729d` |

- **The intraday caps are provisional.** They are Yahoo's commonly cited limits (1m about 7 d per request; 2m–90m about 60 d; 60m/1h about 730 d), with 1 day taken off the 60 d and 730 d caps *(author's call)*. The margin matters because Yahoo measures "the last N days" from its own clock, which runs later than ours by the pacing and transit delay (the call timeout bounds that delay; `EndpointConfig`'s default is 30 s, `http/EndpointConfig.java:74`). The 1m cap is the cited 7 d with no margin taken off; C4 shows whether it needs one. Capture C4 confirms each cap at the boundary, and the constants are fixed from it. *Correction after the build (2026-11-30):* every `cap-<interval>-at` capture (AAPL) answered 200 with bars, so the caps stand as listed (1m 7 d; 2m, 5m, 15m, 90m 59 d; 60m, 1h 729 d) and no re-capture at cap − 1 d was needed.
- **Where the caps live.** They sit in one package-private table (`HistoryService.MAX_LOOKBACK`, an `EnumMap<Interval, Duration>`) with a test asserting that every intraday `Interval` has an entry. `THIRTY_MINUTES` has its own entry, equal to the 15m cap, because the 30m path fetches 15m *(author's call)*; the lookup uses the fetched interval, so both give the same period.
- **What is unchanged.** `HistoryQuery.range()` still reports `MAX`. The 30m path translates with the 15m cap, since that is what it fetches. Other ranges are sent as `range=` exactly as today.
- *Correction after the PR #61 review (2026-11-30):* **30m keeps whole buckets.** `now − 59d` lands anywhere in a 30-minute slot, so the 15m answer could start mid-bucket, and the resampler returned that bucket as a whole 30m bar stamped before the start, with the wrong open, high, low or volume (the C4 15m bars of 2026-11-25 15:15Z against C10's 30m bar at 15:00Z). The wire stays as the table says. On the 30m path `HistoryService` drops the 15m bars before the first 30-minute boundary at or after the window's start (the `period1` sent, in whole seconds), for `MAX` and for an explicit period alike. The boundaries are the resampler's, epoch-aligned, since the exchange's timezone is unknown before the answer; for any exchange whose UTC offset is a multiple of 30 minutes they are its own half hours. The rule does not depend on which edge rule Yahoo applies to an intraday `period1` (not captured: bars from `period1`, or also the bar containing it), and keeps an explicit period's `[start, end)` contract: no bar is stamped before the start. Its cost is at most one whole bucket that Yahoo served from the bar containing `period1`. `PriceBarResampler` is unchanged: it does not know the source interval, and a "first 15m slot missing" rule there would drop a real session-open bucket on an exchange that opens at :15 or :45. The trailing bucket is not trimmed: at `now` it is the bar in progress, as in Yahoo's own answers, and an explicit `end` off a boundary still cuts the last 30m bar short. Tests: `HistoryServiceTest.thirtyMinuteMaxStartingMidSlotReturnsOnlyWholeBuckets` (clocks at 15:10Z and 15:20Z, both edge rules, the first bar equal to Yahoo's own 30m bar in C10), `thirtyMinutePeriodStartingMidSlotReturnsOnlyWholeBucketsFromTheStart`, `thirtyMinuteWindowStartingOnABucketBoundaryKeepsItsFirstBucket`.
- **`period1` encoding.** Feign renders a negative `Long` as `-2208988800`. Capture C2 proves that Yahoo accepts it.

**D2. The served granularity is checked.**
- **Where.** After `ChartMapper.toPriceHistory`, `HistoryService` compares `metadata.dataGranularity()` with the **fetched** interval. That is 15m on the 30m path, and the query's interval otherwise.
- **Match rules.**
  - `60m` and `1h` are equal. They are two enum constants for one duration (`enums/Interval.java:10,12`).
  - An absent or unknown granularity passes. `MapperSupport.interval` already maps unknown strings to empty with a DEBUG line, and the "unknown must not fail the history" rule stays.
  - **Coarse intervals** *(author's call)*. `5d`, `1wk`, `1mo` and `3mo` are compared literally. Captures C13 (a normal range) and C14 (MAX, sent as `period1`) record the label Yahoo reports for each. If one differs from the request, the plan adds an explicit alias, as for 60m≡1h, before the check is enabled.
  - **An empty bar list skips the check.** *Correction to the pick:* there is no existing "skipped/missing path" for an empty history. `ChartMapper.mapBars` returns `List.of()` when `timestamp`/`quote` are absent (`internal/mapper/ChartMapper.java:169-173`), and the call succeeds with an empty `PriceHistory`. That stays: an empty window (a weekend, a holiday) is a valid answer, and nothing was served at a wrong granularity.
- **On a mismatch.** Throw `YFGranularityMismatchException(Symbol symbol, Interval requested, Interval fetched, Interval served)`, a `YFDataException`, never retryable, through a public constructor (`HistoryService` is in `internal/service`). `requested` is the caller's interval (30m on the 30m path), `fetched` the interval sent (15m there, otherwise equal to `requested`), and `requested()`, `fetched()` and `served()` expose all three *(author's call)*. The message names all three intervals when they differ: `"Yahoo served 1wk bars for XYZ, requested 1d"`, or `"… requested 30m (fetched as 15m)"`. In a batch this becomes `Failed`, not `Skipped`: Yahoo answered with wrong data, not with "nothing".
- **`dividends()`/`splits()` need no exemption.** *Correction to the pick:* `Ticker.fullHistory()` is `HistoryQuery.range(Range.MAX, Interval.ONE_DAY)` through the public path (`Ticker.java:123-131, 223-225`). It requests 1d, D1 makes Yahoo serve 1d, so the check applies unchanged. If Yahoo still served coarse bars, those calls would throw, which is correct: the events would come from a response the library cannot vouch for.
- **On the 30m path,** the returned `HistoryMetadata.dataGranularity` becomes `Optional.of(THIRTY_MINUTES)` after a passing check (it was 15m), so the metadata describes the bars actually returned *(author's call)*. An absent granularity stays absent. *Correction after the build (2026-11-30):* a present granularity also becomes `THIRTY_MINUTES` for an empty 30m window, whose check is skipped: the metadata describes the library's 30m bars (none), whatever label Yahoo put on the empty 15m answer.
- **Javadoc and README.** `HistoryMetadata` (`market/HistoryMetadata.java:21-24`) becomes: "the interval of the returned bars. The library verifies it equals the interval fetched and throws `YFGranularityMismatchException` otherwise. Absent when Yahoo omits it or names an interval this version does not know." `README.md:324-326` and Appendix A (`docs/superpowers/specs/2026-09-26-typed-instrument-model-appendix.md:359, 374`) are rewritten to match. *Correction after the final review (2026-11-30):* "equals" overstated the check. The wording now says it applies to a non-empty history, that `60m` and `1h` count as one (Yahoo's label is kept, so a 60m request may report `1h`), and that an empty history keeps Yahoo's label unchecked (30m on the 30m path).
- **No spacing backstop** *(author's call)*. ztrade's live run on 2026-11-27 saw Yahoo report `dataGranularity` `1wk` or `1mo` for `range=max&interval=1d` on WHLR, CAN and SITM (`ztrade/src/test/java/io/github/dimazigel/trading/ztrade/live/LiveChartIT.java:105-110`), so Yahoo reports the served interval. That is external planning evidence, not a capture: C1 re-records the case through the library's capture class (D19), and the mismatch test (section 9) uses that capture. Should C1 echo `1d` over coarse bars instead, it contradicts that evidence; the plan then stops at step 1 and reports it rather than building a backstop.

**D3. The 30m path no longer re-wraps (fixes F1)** *(author's call)*.
- **What goes.** The `catch (YFDataException)` at `HistoryService.java:46-51` is removed, and errors propagate with their own type, status and retryability.
- **Why not a type-preserving re-wrap.** It would mean copying each sealed type with a new message. Its only value is a hint that `README.md:275-276` already gives. `Interval.THIRTY_MINUTES` has no Javadoc today (`enums/Interval.java:9`); it gains one saying that Yahoo has returned 60m bars for 30m requests, so the library fetches 15m bars and resamples them to 30m (the workaround Python yfinance applies), and that errors and limits are therefore those of 15m *(author's call)*. *Correction after the build (2026-11-30):* this sentence first said "Yahoo serves no 30m bars". Capture C10 (`fixtures/chart/aapl-5d-30m.200.json`, 2026-11-30) answered `dataGranularity` 30m with 1800 s bar spacing, so that claim is observed false and must not be restored; the hedged wording above is what the Javadoc carries. Whether the 15m workaround itself should stay is left to the owner. `HistoryMetadata`'s copy of the hint (`market/HistoryMetadata.java:21-22`) goes with D2's Javadoc rewrite.
- **What the caller still learns.** The exceptions `HistoryService` itself raises (D2) name the requested, fetched and served intervals.

### Errors

**D4. The exception tree is sealed and disjoint by cause.**

```
YFinanceException            abstract sealed; constructors package-private
├─ YFTransportException      final   NEW: no complete answer (I/O, timeout, reset, truncated body, interrupt)
├─ YFRateLimitException      final   429 after the limiter's retries, or pacing that cannot fit the call timeout
├─ YFAuthException           final   handshake rejected (after consent fallback), or HTML instead of JSON on a 2xx
├─ YFHttpException           final   MOVED out of YFDataException: a non-2xx status not classified otherwise
└─ YFDataException           sealed  Yahoo answered, the answer is unusable (malformed, incomplete, error envelope)
   ├─ YFMissingDataException     sealed  Yahoo has nothing for what was asked
   │  └─ YFSkippedException       final   ...as a batch skip: carries Symbol + SkipReason
   ├─ YFClassMismatchException   final
   └─ YFGranularityMismatchException final   NEW (D2)
```

- **Constructors.** Only `YFinanceException`'s own constructors become package-private. Every subclass keeps public constructors (`YFClassMismatchException`'s with a narrower parameter type, below), because `internal/*` code constructs `YFDataException`, `YFMissingDataException`, `YFAuthException`, `YFRateLimitException` and `YFHttpException` (for example `internal/mapper/*`, `internal/service/DomainService.java:51`, `internal/http/YahooErrorDecoder.java:37,41`).
- **`YFHttpException` moves under `YFinanceException`.** "`YFDataException` is never retryable" (D5) has to hold for every instance. A retryable 5xx under it would break that rule. A failed HTTP status is also a different condition from an unusable 2xx body.
- **Fallout of the move.**
  - The `catch (YFDataException)` at `HistoryService.java:48` disappears with D3.
  - `catch (YFDataException)` in caller code no longer catches HTTP errors; `catch (YFinanceException)` does.
  - The live tests at `src/integrationTest/.../LiveYahooIntegrationTest.java:943-951` (unknown history) and `:953-958` (1m over 3 months) change their expected type. The first becomes `YFSkippedException` (D9). The second becomes whatever capture C6 shows (`YFHttpException` if Yahoo answers 422 with the envelope, `YFDataException` if 200).
  - `HistoryServiceTest.thirtyMinuteErrorExplainsFetchedInterval` (`src/test/.../internal/service/HistoryServiceTest.java:296-306`) asserts the `" (30m resampled from 15m)"` suffix that D3 removes; it becomes an assertion that the 15m error propagates unchanged.
  - The README error table changes as well.
- **`YFTransportException`.**
  - Public constructor: `YFTransportException(String message, @Nullable String path, IOException cause)`.
  - Public accessor: `Optional<String> path()`. The path is absent where no request is in hand (`FanOut`, `CrumbStore`).
  - A package-private constructor is used only by `YFError.toException()` (D15). *Correction after the build (2026-11-30):* it is `(String message, @Nullable String path)` and takes no cause: the JSON form has none, and a `@Nullable IOException` parameter would duplicate the public constructor's signature.
  - *Correction after the PR #61 review (2026-11-30):* **the interrupt contract.** An interrupt of the calling thread that ends in this exception leaves the interrupt flag set, and `Thread.currentThread().isInterrupted()` is the reliable signal; the exception is retryable; the cause is an `IOException`, usually an `InterruptedIOException`, whose type and message differ by protocol, thread kind and call phase, so the Javadoc names no cause callers may branch on. Over HTTP/2 (OkHttp's choice whenever the server negotiates `h2` through ALPN, as Yahoo does) the caller waits on the stream (`Http2Stream.waitForIo`) and an interrupt fails at once with OkHttp's `InterruptedIOException` on platform and virtual threads alike. Over HTTP/1.1 a read already blocked on the socket ends with `SocketException("Closed by interrupt")` at once on a virtual thread, and on a platform thread at the next read once bytes arrive (Okio's `InterruptedIOException`) or at the read timeout (`SocketTimeoutException`) when none do. Tests: `YahooFeignTest`'s `…OverHttp1…` and `…OverHttp2…` interrupt cases, each asserting the protocol it ran on.
- **`YFHttpException`.** Constructor `(int status, String path, String message, @Nullable String yahooEnvelope, @Nullable String yahooCode, @Nullable String yahooDescription, @Nullable Throwable cause)`, plus the 3-argument form. Accessors: `status()`, `path()`, `Optional<String> yahooEnvelope()` (the top-level key the error sat under, D8), `Optional<String> yahooCode()`, `Optional<String> yahooDescription()`. `yahooEnvelope()` is public so the D9 classifier in `internal/service` can read it and the JSON form keeps it *(author's call)*.
- **`YFMissingDataException` and `YFSkippedException`** gain the constructors `YFMissingDataException(String field, String subject, String message, @Nullable Throwable cause)` and `YFSkippedException(Symbol symbol, SkipReason reason, String detail, @Nullable Throwable cause)`, so the HTTP error behind a not-found stays attached.
- **`YFClassMismatchException.requested()`** becomes `Class<? extends Instrument>` *(author's call)*. `Ticker.as` already bounds it (`Ticker.java:74`), and the JSON form resolves the simple name against `Instrument` and its permitted records only, never `Class.forName` on input. *Correction after the PR #61 review (2026-11-30):* the public constructor's `requested` parameter narrows with it, from `Class<?>` to `Class<? extends Instrument>`, a source break for a caller that passes a `Class<?>` (a class literal still compiles); the class also gains `symbol()`, which the JSON form needs. The CHANGELOG lists both.
- **Every public exception declares `serialVersionUID`** *(author's call; Java serialization stays unsupported, as it is for the model)*.

**D5. `isRetryable()` is a function of the type and its own fields.**

| type | `isRetryable()` |
|---|---|
| `YFTransportException` | `true` |
| `YFRateLimitException` | `true` |
| `YFHttpException` | `true` only for 500, 502, 503, 504 *(author's call)*, the set `TransientErrorRetryInterceptor` retries (fixes F2). Both read one internal constant, `internal/http/TransientStatus.isTransient(int)`; public code may call internal code, the hygiene test checks signatures only. |
| `YFAuthException` | `false` |
| `YFDataException` and every subtype | `false`, always; no cause rule |

`YFinanceExceptionTest` becomes the executable form of this table and of README's error table. Rather than restate the rows by hand, the test reads the table from `README.md` (`Exception` and `isRetryable()` columns) and compares it to `YFinanceException.class.getPermittedSubclasses()`, walked recursively. A missing row or an extra row then fails *(author's call; the pattern is `AppendixConformanceTest`)*.
- **Parse rule.** The README `isRetryable()` cells become machine-readable (D20): `yes`, `no`, or a comma-separated status list (`500, 502, 503, 504`). For a list, the test builds a `YFHttpException` for every status 400–599 and checks that `isRetryable()` is true exactly for the listed ones.
- **The walk.** `getPermittedSubclasses()` returns `null` for a final class; the walk treats that as a leaf. The abstract base has no row.

**D6. Every IOException wrap becomes `YFTransportException`.** The sites:

| site | today | 2.0 |
|---|---|---|
| `YahooFeignClient.execute` (`internal/http/YahooFeignClient.java:40`) | `YFDataException("I/O error calling Yahoo Finance", e)` | `YFTransportException("I/O error calling Yahoo Finance for <path>", e)` |
| `YahooDecoder.readBody` (`internal/http/YahooDecoder.java:63-69`) | same | same as above. The read fails while the body streams, so this is the truncated-body case |
| `YahooDecoder.decode` `catch (IOException)` (`:48-49`) | same, likely unreachable (bytes already read; Jackson 3 throws unchecked `JacksonException`) | stays, mapped to `YFTransportException` like the others. The catch is mandatory: `feign.codec.Decoder.decode` and `Jackson3Decoder.decode` declare `throws IOException`, and `YahooDecoder.decode` (`:36`) declares none |
| `RateLimitBudgetExceeded` (`YahooFeignClient.java:34-38`) | `YFRateLimitException` with `retryAfter` | unchanged |
| call timeout: OkHttp `InterruptedIOException("timeout")` and `CallBudget`'s `"Canceled"` (`internal/http/CallBudget.java:36-41`) | retryable I/O `YFDataException` | `YFTransportException`, retryable. "Canceled" in practice means the call timeout fired; library calls are synchronous and callers cannot cancel them |
| interrupts inside interceptors (`TransientErrorRetryInterceptor.java:98-100`, `AdaptiveRateLimitInterceptor.java:110-112`) | retryable I/O `YFDataException` | `YFTransportException`, retryable; the interrupt flag stays set (as today) |
| *Correction after the PR #61 review (2026-11-30):* an `InterruptedException` OkHttp 5 throws undeclared from `FastFallbackExchangeFinder.awaitTcpConnect` (the caller's wait in `LinkedBlockingDeque.poll` for a new connection's TCP connect: an interrupt pending when a call needs a new connection, or arriving during that connect; it clears the flag) | escaped `YahooFeignClient`'s `catch (IOException)` and reached the caller as an `UndeclaredThrowableException` from the Feign proxy, flag cleared; a batch's chunked quote request let it escape the batch (`InstrumentService.fetchRows` catches only `YFinanceException`) | `YahooFeignClient.execute` catches it: flag re-set, `YFTransportException("I/O error calling Yahoo Finance for <path>")` caused by an `InterruptedIOException("Interrupted calling Yahoo Finance")` wrapping it; any other undeclared checked exception is wrapped in a plain `IOException`. `AuthRetryInterceptor` closes the 401 on any throwable from the crumb refresh, this one included. Tests: `YahooFeignTest.aThreadInterruptedBeforeTheCallOnAFreshConnectionGetsATransportExceptionAndKeepsTheFlag`, `anUndeclaredCheckedExceptionFromTheClientIsATransportException`, `YFinanceTest.aBatchCalledFromAnInterruptedThreadFailsEverySymbolAsARetryableTransportExceptionAndKeepsTheFlag`, `AuthRetryInterceptorTest.closesTheRejectedResponseWhenTheCrumbSupplierThrowsAnUndeclaredInterruptedException` |
| *Correction after the PR #61 review (2026-12-01):* an `IllegalStateException("Unable to load PublicSuffixDatabase.list resource.")` OkHttp 5 throws from `BasePublicSuffixList.ensureLoaded` to a thread interrupted while it waits on the latch for another thread's first load of the public suffix list (needed to parse a `Set-Cookie`, e.g. during the crumb handshake); it sets the flag again | passed `YahooFeignClient`'s `catch (RuntimeException)` untouched and reached the caller raw; a batch's chunked quote request let it escape the batch | `YahooFeignClient.execute` catches an `IllegalStateException` that leaves the flag set: `YFTransportException("I/O error calling Yahoo Finance for <path>")` caused by an `InterruptedIOException("Interrupted calling Yahoo Finance")` wrapping it, flag left set; without the flag it passes through untouched (a bug). Tests: `YahooFeignTest.anIllegalStateExceptionOnAnInterruptedThreadIsATransportExceptionAndKeepsTheFlag`, `anIllegalStateExceptionWithoutAnInterruptPassesThroughUntouched` |
| `FanOut.join` `InterruptedException` (`FanOut.java:85-87`) | non-retryable `YFDataException("Interrupted fetching X", ie)` | `YFTransportException("Interrupted fetching X", null, io)`, where `var io = new InterruptedIOException("Interrupted fetching X"); io.initCause(ie);` (`InterruptedIOException` has only `()` and `(String)` constructors); flag re-set as today. F4 is resolved one way: an interrupted call may succeed when repeated *(author's call)* |
| `YahooErrorDecoder.errorDetail` body read (`internal/http/YahooErrorDecoder.java:60-61`) | empty detail | unchanged: the status is known, so it stays a `YFHttpException`, just without detail |
| `CrumbStore` consent flow (`:236-238`) and cookie seed (`:291-296`) | swallowed by design | unchanged |
| `CrumbStore.requestCrumb` (`:260-261`) | `TransientCrumbFailure` (a `YFAuthException`) | D10 |

`FanOutTest`'s interrupt test (`src/test/.../internal/batch/FanOutTest.java:150-156`) flips to "retryable `YFTransportException`".

**D7. A 5xx whose backoff cannot fit the budget returns that 5xx (fixes F3)** *(author's call)*.
- **The change.** `TransientErrorRetryInterceptor.intercept` computes the next delay and checks `CallBudget.fits` **before** `response.close()` (today it closes at `:82`, then checks at `:93`). When the delay does not fit, the interceptor logs the same WARN "giving up" line as for exhausted attempts and returns the open response.
- **The result.** The error decoder turns it into a `YFHttpException` carrying that 5xx (500, 502, 503 or 504, so retryable per D5) and Yahoo's body. The `"retry wait … exceeds"` `InterruptedIOException` goes away.
- **One budget check, before the close.** The budget is checked once, for the whole delay, before `response.close()`. Once the sleep starts, the only check between slices is for cancellation, and "Canceled" still throws mid-sleep; D6 maps it to transport. The slice-wise budget re-check (`TransientErrorRetryInterceptor.java:92-94`) goes away, because there is no response left to return after the close.
- **Docs.** `AGENTS.md:40` is rewritten.

**D8. `YahooErrorDecoder` keeps Yahoo's envelope key, code and description.** In its single body read (`YahooErrorDecoder.java:45-78`), the decoder extracts both `error.code` and `error.description` from the first top-level envelope that has them, records that envelope's key (`chart`, `optionChain`, `quoteSummary`, `finance` …) as `yahooEnvelope`, and passes all three to `YFHttpException` *(author's call)*. The description is kept even when the code is absent or different, which quoteSummary's fallback in D9 needs. Today `yahooErrorDescription` walks every top-level key and keeps only the description (`YahooErrorDecoder.java:65-77`). Message wording is unchanged: `Yahoo Finance returned HTTP <s> for <path>: <description | HTML error page (N bytes) | raw text>`. `YahooFeignTest` pins it. An HTML body leaves all three empty.

**D9. Not-found is classified per endpoint from Yahoo's answer (fixes issue 3 and F8).**
- **New skip reason** *(author's call)*. `SkipReason` gains `NO_DATA`: "Yahoo answered that it has no data for this symbol on this endpoint: unknown, delisted, or never traded. Not worth retrying." Two reasons justify a new constant rather than reusing `UNKNOWN_SYMBOL`:
  - Yahoo's own chart text is "No data found, symbol may be delisted".
  - The survey found quoteSummary 404s for symbols v7 still quotes (`docs/superpowers/specs/2026-09-26-yahoo-field-survey.md:56`).
- **Type thrown** *(correction to the pick, which said `YFMissingDataException`)*. The not-found exception must be `YFSkippedException`, the skip subtype of `YFMissingDataException`, not a plain `YFMissingDataException`. `Tickers.fetchOne` turns only `YFSkippedException` and `YFClassMismatchException` into `Skipped` (`Tickers.java:132-136`); a plain `YFMissingDataException` would still be `Failed` (`:137-138`).
- **How it is built.** `NotFound.skipped(Symbol, String yahooDescription, @Nullable Throwable cause)` returns `new YFSkippedException(symbol, NO_DATA, description, cause)`. It is a public class in `internal/mapper`, shared by chart and options. Unlike the package-private `MapperSupport` it must be public, because `HistoryService` and `OptionsService` in `internal/service` call it; `internal/mapper` is not exported, so it is not API.
- **The not-found rule** *(author's call)*. A 404 counts as "no data" only when the error sits under the endpoint's own envelope key (`chart` for chart, `optionChain` for options, `quoteSummary` for quoteSummary) with code `Not Found`. A `Not Found` under the generic `finance` envelope (Yahoo's screener miss, `src/test/resources/fixtures/screener/predefined_unknown.json`), or any other 404, stays `YFHttpException`. The one exception is quoteSummary's description fallback, used only if C9 shows no `Not Found` envelope (table below). Capture C15 records what a deliberately wrong path answers, so a misroute is pinned rather than guessed. The rule covers these three endpoints only; industry keeps its own row below.
- **Where it is classified.** In the service for a non-2xx response (`HistoryService`, `OptionsService`: `catch (YFHttpException e)` where `e.yahooEnvelope()` is the endpoint's key and `e.yahooCode()` is `"Not Found"`), and in the mapper for a 2xx envelope (the 2xx DTO reads the endpoint's own envelope, so the key holds by construction). `ChartMapper`/`OptionsMapper` check `error.code()` before `MapperSupport.firstResult` (`MapperSupport.java:120-128`). `firstResult` itself stays generic: other codes still become `YFDataException("Yahoo error for X: …")`.
- **The code constant is provisional.** `"Not Found"` comes from the hand-written stub and the captured screener envelope. Captures C5, C7, C8, C9 and C15 confirm it per endpoint, and it lives in one constant, `YahooErrorCodes.NOT_FOUND`.

Mapping per endpoint, after the generic rows:

| condition (any endpoint) | exception |
|---|---|
| I/O failure, timeout, truncated body, interrupt | `YFTransportException` |
| 429 after the limiter's retries; pacing over budget | `YFRateLimitException` |
| 5xx after retries, or backoff over budget (D7) | `YFHttpException`, retryable for 500/502/503/504 |
| 401/403 after `AuthRetryInterceptor` | `YFHttpException(401/403)`, not retryable (as today; a 401 during a crumb cooldown is not a rejection, so not `YFAuthException`) |
| crumb handshake rejected (non-429 status, blank or HTML crumb), also after consent | `YFAuthException` |
| 2xx body starting with `<` | `YFAuthException` (as today, `YahooDecoder.java:38-41`) |
| 2xx empty body; malformed JSON | `YFDataException` |

| endpoint | answer | exception or result |
|---|---|---|
| chart `/v8/finance/chart` | 404 + `chart` envelope `code = Not Found` | `YFSkippedException(NO_DATA, description)`, cause the `YFHttpException`; batch → `Skipped` |
| | 2xx + `chart` envelope `code = Not Found` | the same, no cause |
| | any other envelope error (e.g. `Unprocessable Entity`, 1m over 3 months) at 2xx | `YFDataException("Yahoo error for X: <description>")` |
| | same at non-2xx (status per C6) | `YFHttpException` with `yahooCode`/`yahooDescription` |
| | 404 with HTML, no envelope, or another envelope key such as `finance` (a retired or misrouted path; C15) | `YFHttpException(404)` |
| | metadata incomplete | `YFDataException` (as today, `ChartMapper.java:63-120`) |
| | served ≠ fetched granularity | `YFGranularityMismatchException` (D2) |
| options `/v7/finance/options` | `optionChain` envelope `code = Not Found` at 404 or 2xx; or, if C8 shows an unknown symbol answers 200 with `result` empty or missing, that answer *(author's call)* | `YFSkippedException(NO_DATA)` → `Ticker.options()` throws; batch `options(...)` → `Skipped`. Not `Optional.empty()`, and not `Failed` (today an empty `result` is a `YFDataException` from `MapperSupport.firstResult`, `MapperSupport.java:120-128`) |
| | a present result without `expirationDates` | `Optional.empty()`, "no listed options", unchanged (`OptionsMapper.java:39-44`) |
| quoteSummary | 404 + `quoteSummary` envelope `code = Not Found`; or, if C9 shows no `Not Found` envelope, a 404 whose `yahooDescription` starts with `Quote not found for symbol` (the survey's text, `yahoo-field-survey.md:56`) *(author's call)*; or 2xx with `result` null or empty | `RawQuoteClient.modules` → `Optional.empty()`, as today. Detail: `Skipped(UNKNOWN_SYMBOL, "quoteSummary has no result")` (`DetailService.java:126-129`). Snapshot fallback: assembled from the v7 row alone, which may downgrade to `Unclassified` (`InstrumentService.java:188-204`) |
| | any other 404 | `YFHttpException(404)` (was `Optional.empty()`, fixes F8). Detail becomes `Failed`. Snapshot fallback becomes `Failed` for that symbol (the `FanOut` worker throws, `InstrumentService.java:166-172, 194-196`) *(author's call: the pick said "as today", which is the blanket rule the pick also forbids; C9 decides which of the two recognisers above applies)* |
| quote v7 | symbol absent from rows | `Skipped(UNKNOWN_SYMBOL)`, unchanged |
| industry | 404 (Yahoo serves HTML) | `new YFMissingDataException("industry", key, "Yahoo has no industry \"<key>\"", e)`, D4's cause-taking constructor (today the 3-argument form, `internal/service/DomainService.java:51`), with the `YFHttpException` as cause. The body offers no discriminator, so any 404 counts; the key comes from Yahoo's own pages |
| sector | 404 | `YFHttpException(404)`; unreachable (`SectorKey` is an enum) |
| screener predefined | `finance` envelope `Not Found` | `YFHttpException(404)` with `yahooCode`; reachable only for an id the `PredefinedScreen` enum lacks |
| screener custom | 400 envelope (`custom_invalid_field.json`, code `internal-error`) | `YFHttpException(400)` with code and description |
| timeseries, news | unknown symbol answers 200 with no series or stream | empty list, unchanged |

**D10. `TransientCrumbFailure` is removed (fixes F5)** *(author's call)*.
- **What `requestCrumb` throws.** `CrumbStore.requestCrumb` throws `YFRateLimitException(message, retryAfter)` for a 429 and `YFTransportException` for an `IOException`.
- **What catches them.** The catch ladders in `handshake()`, `fetch()` and `tryGetCrumb()` (`CrumbStore.java:121-127, 154-193`) catch `YFRateLimitException | YFTransportException` as transient. The cooldown takes `retryAfter` from `YFRateLimitException.retryAfter()`. "Consent only on a rejection" is unchanged.
- **`getCrumb()`.** It has no caller in main, and now throws honest types.
- **Why it matters.** With the subclass gone, no internal type extends a public exception, which the sealing in D4 needs.

**D11. Foreign `RuntimeException` wraps stay `YFDataException`.**
- **The sites.** `Tickers.java:139-140` (it also catches exceptions from the caller's own fetcher lambda), `InstrumentService.java:207-208`, `DetailService.java:139-140`, `FanOut.java:93-95`, and the backstops in `YahooInvocationHandlerFactory.java:33-39`.
- **Why.** They are non-retryable "the answer could not be turned into a value", and the foreign throwable stays as cause.
- **A `null` fetcher result** (`Tickers.java:129-131`) also stays a `YFDataException`.

### JSON

**D12. The Jackson annotations become a public dependency.**
- **Gradle.** A new catalog entry, `jackson-annotations = { module = "com.fasterxml.jackson.core:jackson-annotations" }`, version-managed by the Jackson BOM. It is declared `api(libs.jackson.annotations)`, and the BOM moves to `api(platform(...))` so the version resolves for consumers (`build.gradle.kts:165-166`).
- **Module.** `module-info.java:14` becomes `requires transitive com.fasterxml.jackson.annotation`. *Correction after the build (2026-11-30):* this bullet first said a `-Werror` consumer gets "Cannot find annotation method" warnings without `transitive`, with `ModulePathSmoke` as the proof. Probes on JDK 21 with annotations 2.22 showed otherwise: those warnings appear only when the annotations jar is missing from the consumer's compile path (which the `api` scope prevents), while `requires transitive` is what lets a consumer module name an annotation type (without it the package "is not visible"). `ModulePathSmoke` cannot fail on either regression, because its compile path is the full runtime classpath and its module requires databind, which itself requires the annotations transitively. The proof is `compileApiConsumerJava`: `src/apiConsumer`, a consumer module compiled with `-Xlint:all -Werror` against the library's `apiElements` only (no databind, no Feign), part of `check`. It fails if the jar leaves the `api` scope or the `requires` loses `transitive`.
- **What stays as is.** Databind and Feign stay `implementation`. The library ships no `Module` or mapper.
- **Docs.** `AGENTS.md:22` (dependency-scope and `requires transitive` sentences) is updated. `DependencyHygieneTest` gains an assertion: the only Jackson package any exported type references, in signatures **or** annotations, is `com.fasterxml.jackson.annotation`.

**D13. `Instrument` is polymorphic on its existing `assetClass`.**
- **Annotations on `Instrument`.**
  - `@JsonTypeInfo(use = Id.NAME, include = As.EXISTING_PROPERTY, property = "assetClass")`.
  - `@JsonSubTypes` listing the 8 records with names `EQUITY`, `ETF`, `MUTUAL_FUND`, `INDEX`, `CRYPTO`, `FX`, `FUTURE`, `UNCLASSIFIED`. These are `AssetClass`'s constants, which each record returns 1:1 (`instrument/AssetClass.java:7`; `Unclassified` returns `UNCLASSIFIED` and keeps the attempted class in `attempted`).
  - `Instrument.assetClass()` gets `@JsonProperty(value = "assetClass", access = READ_ONLY)`.
- **Why `EXISTING_PROPERTY`.** It writes the id even where generics erase the declared type (`Outcome.Ok<T>.value`). The mapping probe on 3.1.8 saw `As.PROPERTY` drop the id there; the round-trip test (section 9) is the proof on 3.2.4.
- **The tier interfaces** *(author's call)*.
  - Primary: `Fund`, `Quoted` and `IntradayTraded` get the same `@JsonTypeInfo` and their own subset of `@JsonSubTypes`, so a consumer's `List<Quoted>` reads back. A probe on Jackson 3.1.8 showed a record implementing two annotated interfaces round-trips (`List<Quoted>`, default and strict mappers).
  - Fallback, if that round trip fails on the pinned 3.2.4: annotate only `Instrument`, and drop the tier interfaces from the round-trip guarantee, the README Serialization section and the covered set (section 9, JSON items 5 and 6).
- **No `requireTypeIdForSubtypes = FALSE`** *(author's call)*. No legacy JSON exists to stay readable, and JSON without the discriminator should fail, not guess.
- **`FundDetail` is left unannotated** *(author's call)*. It has no discriminating property, and no result declares it: `EtfDetail` and `MutualFundDetail` are always returned concretely.
- **Pinning the names.** The annotation names are string literals, so a test asserts they are a bijection with `AssetClass.values()` and with `Instrument.class.getPermittedSubclasses()`.

**D14. `Outcome` is polymorphic on a new `status`.**
- **New API** *(author's call)*. `Outcome` gains `enum Status { OK, SKIPPED, FAILED }` and `Status status()`, implemented by each record as a constant.
- **Annotations.**
  - `Outcome` gets `@JsonTypeInfo(use = NAME, include = EXISTING_PROPERTY, property = "status")` and `@JsonSubTypes` (`OK`, `SKIPPED`, `FAILED`).
  - `status()` gets `@JsonProperty(access = READ_ONLY)`.
  - `Failed.isRetryable()` gets `@JsonProperty(value = "retryable", access = READ_ONLY)`; it is written for readers and ignored on read (fixes F6).
- **What a `Batch` looks like.** Still `{"outcomes":[…]}`. Reading a top-level `Batch<X>` needs a `TypeReference`; the README says so.

**D15. Exceptions serialize through a public error record.**
- **Writing.** `YFinanceException` gets `@JsonValue public YFError toError()`.
- **Reading.** It also gets `@JsonCreator(mode = DELEGATING) public static YFinanceException fromError(YFError error)`, which returns `error.toException()`.
- **The record.** In `exception/YFError.java`:

```java
public record YFError(
        Kind kind,                         // TRANSPORT, RATE_LIMIT, AUTH, HTTP, DATA, MISSING_DATA, SKIPPED,
                                           // CLASS_MISMATCH, GRANULARITY_MISMATCH — one per concrete class
        String message,                    // getMessage(), verbatim
        boolean retryable,                 // isRetryable(), written for non-Java readers; derived again on read
        Optional<Http> http,               // HTTP: status, path, yahooEnvelope, yahooCode, yahooDescription
        Optional<String> path,             // TRANSPORT: request path when known
        Optional<Duration> retryAfter,     // RATE_LIMIT
        Optional<Missing> missing,         // MISSING_DATA: field, subject
        Optional<Skip> skip,               // SKIPPED: symbol, reason, detail
        Optional<ClassMismatch> mismatch,  // CLASS_MISMATCH: symbol, actual, requested (simple name)
        Optional<Granularity> granularity) // GRANULARITY_MISMATCH: symbol, requested, fetched, served
```

- **Validation.** The compact constructor checks that no cluster belonging to another `kind` is present, and that `http`, `missing`, `skip`, `mismatch` and `granularity` are present for their own kind. `path` (TRANSPORT) and `retryAfter` (RATE_LIMIT) are optional even for their own kind. That is an invariant the constructor reads, so the guard is allowed.
- **Rebuilding.** `toException()` builds the matching class through package-private constructors that take the stored message verbatim, so derived messages are not wrapped twice.
- **What is dropped.** The cause, the stack trace and suppressed exceptions are not part of the JSON form. A foreign cause (D11) survives only through the wrapping message.
- **Consumer subclasses.** None can exist (D4), so `kind` is exact and there is no nearest-type fallback *(author's call)*.
- **Limitation, documented.** A `@JsonCreator` on the base class is used only where the declared type is `YFinanceException`, which is the case for `Outcome.Failed.error`. `readValue(json, YFHttpException.class)` is not supported. Read it as `YFinanceException`, or read a `YFError` and call `toException()`. *Correction after the final review (2026-11-30):* "not supported" was not uniform. Jackson's Throwable fallback built `YFAuthException`, `YFDataException` and `YFRateLimitException` from `message` alone through their single-`String` constructors, for any kind, so the read quietly returned the wrong class and retryability. Those constructors carry `@JsonCreator(mode = DISABLED)`, and every subtype read fails (`YFErrorTest.readingAnySubtypeDirectlyFails`).

**D16. Small model fixes for JSON.**
- `QuoteCurrency.isPence()` gets `@JsonProperty(access = READ_ONLY)`. It is still written as `pence`, and ignored on read (F6).
- `Symbol` and `Isin` serialize as plain strings: `@JsonValue value()` and `@JsonCreator(mode = DELEGATING) of(String)`, so the creator re-validates *(author's call)*.
- `BigDecimal` scale and `java.time` types round-trip on Jackson 3 defaults. The library sets no number or date features, and the test runs on consumer defaults.

**D17. Scope and wording of the JSON guarantee.**
- **Covered.** Every type reachable from the return types of the public methods of `YFinance`, `Ticker` and `Tickers`, through record components, `Optional`, `List`, `Map` (enum, `String` and `LocalDate` keys, e.g. `FinancialStatement.lineItems`, `fundamentals/FinancialStatement.java:31`), `Batch`/`Outcome` type arguments, and sealed `permits`. In practice that is the packages `batch`, `instrument`, `detail`, `detail.rows`, `market`, `fundamentals`, `search`, `news`, `sector`, `screener` (results only), `exception` (through `YFError`) and `valueobject`. *Correction after the build (2026-11-30):* two walk rules follow from the code. A type variable resolves to its bound, and an unbounded one (`Tickers.fetch`'s `T`) is skipped. A type whose JSON form is a `@JsonValue` method is replaced by that method's return type: `YFinanceException` becomes `YFError`, and `Symbol` and `Isin` become `String`.
- **Excluded, each with its reason in the test.** `http/*` config records; `screener.ScreenQuery`, `ScreenOptions` and `ScreenField` (inputs); `market.HistoryQuery` (an input); `logging`; the `detail.FundDetail` interface as a declared polymorphic type (D13; its nested records, reached through `EtfDetail` and `MutualFundDetail`, are covered); `market.PriceBarResampler` (not a record). *Correction after the build (2026-11-30):* the list also holds `screener.EquityScreenField` and `FundScreenField` (the screen fields, inputs), and the facade types `YFinance`, `Ticker` and `Tickers`, which facade methods return (`yf.ticker(...)`, `yf.tickers(...)`) but which are services, not data.
- **The guarantee.** JSON written by a Jackson 3 `JsonMapper` reads back into an equal value. Two configurations are tested: `JsonMapper.builder().build()` and the same with `FAIL_ON_UNKNOWN_PROPERTIES` enabled. A `Failed` compares piecewise on class, message, `isRetryable()` and every typed accessor, because exceptions have identity `equals`. Only library-written JSON is guaranteed; partial JSON is not validated and can produce nulls Jackson writes past NullAway.
- **Module path.** `ModulePathSmoke` round-trips a `Batch<Instrument>` and a `Batch` containing a `Failed` through a consumer `JsonMapper`. `src/moduleTest/java/module-info.java` gains `requires tools.jackson.databind`. No Gradle change: `moduleTest` already has `configurations.runtimeClasspath`, databind included, on both classpaths (`build.gradle.kts:142-145`).
  - If Jackson needs reflective access to the records there, add qualified `opens` of the covered model packages to `tools.jackson.databind` *(author's call)*.
  - Otherwise add nothing.
  - The README states which applies.
- **README.** A new "Serialization" section near Nullability covers the guarantee, the `TypeReference` note, the exception JSON form, and Jackson 2 as unsupported but expected to work with the jdk8 and jsr310 modules.

### Volume

**D18. Counts decode as `BigDecimal` and map exactly.**
- **DTOs.** `ChartResponse.Quote.volume` becomes `@Nullable List<@Nullable BigDecimal>`. `OptionChainResponse.Contract.volume` and `openInterest` become `@Nullable BigDecimal`. `RawAwareNumberModule`'s `BigDecimal` deserializer already handles numbers, `{raw}` and numeric strings.
- **Mapping.** A new `MapperSupport.count(@Nullable BigDecimal)` returns the value as a `Long` via `longValueExact()`. It returns `null` when the value is absent, has a non-zero fractional part, falls outside the `long` range, or is negative *(author's call: a negative count is not a count)*. `1.0` maps to `1`.
- **Logging.** `ChartMapper.mapBars` (`ChartMapper.java:197`) counts the volume drops. For options, `mapContracts` counts them per side and `toOptionChain` sums them (`OptionsMapper.java:58-60, 77`), next to today's dropped-contract count; `toContract` runs once per contract (`:98`), so it only reports each drop. Each mapper logs one DEBUG line per response, such as `"Dropped volume of {} of {} bars: not a whole number in range"` with key-values, the same way as the OHLC drop line (`ChartMapper.java:199-202`). The response never fails for a numeric count. A non-numeric string still fails it in `RawAwareNumberModule.toBigDecimal` (`internal/http/RawAwareNumberModule.java:27-29`), as for any `BigDecimal` field; a count-specific string path is not added *(author's call)*.
- **The public type stays `Optional<Long>`** (`market/PriceBar.java:30`, `market/OptionContract.java:39-40`). That keeps it consistent with every other optional in the model, and `map`/`flatMap` remain available; `OptionalLong` would save nothing measurable *(author's call)*.
- **Docs.** The appendix rows (`…-appendix.md:336-337` for `OptionContract.openInterest`/`volume`, `:355` for chart volume) and the `PriceBar`/`OptionContract` Javadoc gain: "absent when Yahoo reported none or a value that is not a whole non-negative number". *Correction after the final review (2026-11-30):* a dropped 15m volume fed the 30m resampler, which summed only the present volumes, so the 30m bar carried a partial sum that read as its total. `PriceBarResampler` now leaves a bucket's volume absent unless every source bar has one (CHANGELOG item 14).

### Test data

**D19. Real captures through a new `CaptureChartFixtures`.**
- **The class.** `src/integrationTest/.../CaptureChartFixtures.java` is `@Tag("live")`, follows `CaptureOptionFixtures`, and sends raw requests through `YahooClientFactory.apiClient(EndpointConfig.production())`. It records the HTTP **status** with each body (the screener capture lost it), under `src/test/resources/fixtures/chart/<case>.<status>.json`. `CAPTURE_ONLY` limits which cases run.
- **Options and quoteSummary.** C8 lives in `CaptureOptionFixtures` and C9 in `CaptureInstrumentFixtures`, which get the same status recording. *Correction after the build (2026-11-30):* only the new C8 and C9 captures record their status (`options/options-unknown.200.json`, `instruments/qs-unknown.404.json`), and only when `CAPTURE_ONLY` names them. The existing `options_*`, `v7_*` and `qs_*` captures keep their status-less names, because renaming them would rewrite fixtures other tests load.
- **Every capture sends `events`** as the library's default `HistoryQuery` does (`div,splits,capitalGains`; `market/HistoryQuery.java:90`, `enums/EventType.java:5-7`), unless the case says otherwise.
- **The owner runs it.** That is about 40 requests.
- **ztrade's measurements** *(author's call)*. ztrade's live run recorded C1's answer (`LiveChartIT.java:105-110`), C5's "No data found" 404 (`:217-229`) and explicit-period bodies from 1900 (`rescale/*.wire.json`, part of C2). They are planning evidence only, not captures: every case is still re-captured through the library's capture class (`AGENTS.md:60-61`).

| id | request | answers |
|---|---|---|
| C1 | raw `range=max&interval=1d` for a symbol with roughly 7–15 years of daily history whose answer is not daily (candidates WHLR, CAN, SITM from ztrade's run; the builder records which) | re-records that `meta.dataGranularity` reports the served `1wk`/`1mo` (D2); its body drives the mismatch test |
| C2 | the same symbol with `period1=-2208988800&period2=<now>&interval=1d&events=div,splits,capitalGains`; the symbol must have paid dividends and had at least one split (if C1's symbol has not, a second symbol that has) | negative `period1` accepted; daily bars; real dividend and split events. This becomes the replacement for `chart_aapl_1d.json` in facade tests and `TickerTest.java:284-286`, unless the builder prefers a 1mo AAPL capture for size, which then needs the same events |
| C12 | a mutual fund from the survey list (`VFIAX`), `range=5y&interval=1d&events=div,splits,capitalGains` | *Correction after the build (2026-11-30):* this row first promised "a real `capitalGains` event, so `CapitalGain` is reached by the round-trip test". None was observed on 2026-11-30: not for VFIAX at `5y`, `10y` or `max`, nor for FCNTX, DODGX, AGTHX or VWELX. C12 stays `vfiax-5y-1d` (200, 1d, dividends only), `ChartCapturesTest.c12CarriesNoCapitalGainEvent` pins the absence so a capture that brings the event back is noticed, and `PublicModelJsonRoundTripTest` hand-builds its `CapitalGain` sample (section 9, JSON item 7) |
| C3 | AAPL `range=5y` and `range=10y`, `1d` | evidence for non-goal 1 |
| C4 | each of `1m`, `2m`, `5m`, `15m`, `90m`, `60m`, `1h` at the D1 cap, and at cap + 2 d | confirms the caps; records the over-cap error's status and code. *Correction after the build (2026-11-30):* the over-cap answer (422, `chart` envelope `Unprocessable Entity`) is evidence only: no constant or rule is taken from it |
| C5 | chart for `NO_SUCH_SYMBOL_XYZ` | status and envelope code for not-found |
| C6 | AAPL `range=3mo&interval=1m` | status and code of the "1m data not available" error |
| C7 | chart for a delisted surveyed symbol (`RIDE`) | whether delisted equals unknown |
| C8 | options for `NO_SUCH_SYMBOL_XYZ` | status, code, or an empty result |
| C9 | quoteSummary for `NO_SUCH_SYMBOL_XYZ` | status and code, which gate the F8 rule |
| C10 | AAPL `30m`, `60m`, `1h` over `5d` | the `dataGranularity` each reports (confirms the 30m→15m workaround and 60m≡1h). *Correction after the build (2026-11-30):* C10 answered 30m with 1800 s bars, so it does not confirm the workaround's premise (see D3); it confirms 60m≡1h (both labelled 1h) |
| C11 | AAPL `1d` over a weekend period | empty-window shape |
| C13 | AAPL `5d`, `1wk`, `1mo`, `3mo`, each over `range=2y` | the `dataGranularity` label for each coarse interval on a normal range (D2) |
| C14 | AAPL `5d`, `1wk`, `1mo`, `3mo`, each as MAX (`period1=-2208988800&period2=<now>`) | the same labels on the form D1 sends for MAX |
| C15 | a deliberately wrong chart path (for example `/v8/finance/chartx/AAPL`) | what a misroute answers: status, envelope key and code (D9) |

- **The dispatcher.** `YahooDispatcher.chart` routes by symbol, interval, and range or period to these captures. `UNKNOWN` gets C5 with its recorded status. Its Javadoc (`:21-22`) is updated.
- **The old fixture.** `chart_aapl_1d.json` is deleted, and `AGENTS.md:60` lists the chart captures.

**D20. Documentation.**
- **README.**
  - The error table (`:537-545`) follows D4/D5, with machine-readable `isRetryable()` cells (D5).
  - The `Outcome` table's `Failed` row (`:122`) changes.
  - Also update `:187-188`, `:275-276`, `:324-326` and the new Serialization section.
  - `:358` and `:379` (screener 400, industry) get the new types.
- **AGENTS.md.**
  - `:22` dependency scopes and `requires transitive`.
  - `:30` the error-mapping sentences.
  - `:34` batch.
  - `:40` 5xx budget (D7).
  - `:45` crumb transient (D10).
  - `:58` drop list gains volume.
  - `:60` fixtures (D19).
  - `:62` the hierarchy and rule.
  - `:66` compatibility becomes: "breaking changes are allowed, ship in the next major version, and are listed in `CHANGELOG.md`" *(author's call; v1.x is released)*.
- **Appendix A** (`…-appendix.md:336-337, 355, 359, 374`) is edited by hand, because `AppendixConformanceTest` does not cover the chart section.
- **The earlier design.** This document supersedes `2026-09-26-feign-jackson3-design.md` D3 and its §5 table; that file gets a one-line pointer here.

## 8. Breaking changes (for `CHANGELOG.md` 2.0.0 and the PR body)

Exceptions:
1. `YFinanceException` is `abstract sealed`. Every exception class is `final` or `sealed`; consumers can no longer subclass them or instantiate the base.
2. `YFHttpException` no longer extends `YFDataException`; `catch (YFDataException)` no longer catches HTTP errors.
3. New `YFTransportException` (retryable) replaces `YFDataException` for I/O failures, timeouts, "Canceled" and interrupts. `YFDataException.isRetryable()` is always `false`. *Correction after the PR #61 review (2026-11-30):* an interrupt while OkHttp opens a new connection (or already pending when a call needs one) is one of them, with the interrupt flag set; it escaped as an `UndeclaredThrowableException` with the flag cleared, from a batch too (D6). *Correction (2026-12-01):* so is an interrupt while OkHttp waits for another thread's first load of its public suffix list (parsing a cookie); it escaped as a raw `IllegalStateException`, from a batch too.
4. `YFHttpException.isRetryable()` is `true` only for 500/502/503/504 (was `>= 500`).
5. A 5xx whose backoff cannot fit the call timeout is a `YFHttpException` with that status (was an I/O `YFDataException`).
6. An interrupted batch fetch is a retryable `YFTransportException` (was a non-retryable `YFDataException`).
7. New `YFGranularityMismatchException` (`requested()`, `fetched()`, `served()`); new constructors with a cause on `YFHttpException`, `YFMissingDataException`, `YFSkippedException`; `YFHttpException.yahooEnvelope()`/`yahooCode()`/`yahooDescription()`.
8. `YFClassMismatchException`'s constructor takes, and `requested()` returns, `Class<? extends Instrument>` (was `Class<?>`); new `symbol()`.
9. The transport message adds the path: `I/O error calling Yahoo Finance for <path>`.

History:

10. `Range.MAX` is sent as `period1`/`period2`. With 1d and coarser intervals it now returns daily (or the requested) bars where Yahoo used to coarsen. With intraday intervals it is a fixed lookback (D1) instead of Yahoo's own answer. *Correction after the PR #61 review (2026-11-30):* a 30m history begins at the first 30-minute boundary inside the lookback.
11. A history whose served granularity differs from the fetched interval throws `YFGranularityMismatchException` instead of returning the bars.
12. Chart not-found is `YFSkippedException(NO_DATA)` on `Ticker` and `Skipped` in `histories(...)` (was `YFHttpException`/`YFDataException` and `Failed`). The same applies to options for an unknown symbol, whether Yahoo answers with the `optionChain` not-found envelope or, per C8, a 200 with `result` empty or missing (was `YFHttpException` or `YFDataException`, and `Failed`).
13. New `SkipReason.NO_DATA`; exhaustive `switch`es over `SkipReason` must handle it.
14. 30m: errors are no longer re-wrapped with `" (30m resampled from 15m)"`; `metadata().dataGranularity()` is `30m` (was `15m`). *Correction after the final review (2026-11-30):* a 30m bar's volume is absent unless every 15m bar in it has one (was the sum of those that did); `PriceBarResampler.resample` applies the same rule to any bars (D18). *Correction after the PR #61 review (2026-11-30):* a 30m window that starts off a 30-minute boundary (an explicit start, or `Range.MAX`'s lookback) begins at the next boundary (D1).

Other behaviour:

15. A quoteSummary 404 that is neither the `quoteSummary` not-found envelope nor (if C9 shows no `Not Found` envelope) a `Quote not found for symbol` description is a `YFHttpException(404)` (was treated as "no result").
16. Numeric chart volume, option volume and open interest that are not whole non-negative `long`s are `Optional.empty()` (were truncated, or failed the response). A non-numeric string still fails the response.

JSON and modules:

17. JSON: `Instrument` gains `assetClass`, `Outcome` gains `status` (and `Failed` keeps `retryable`). Exceptions serialize as `YFError` (no stack trace). `Symbol`/`Isin` are plain strings. JSON without the discriminators no longer reads. A `List<Quoted>`, `List<Fund>` or `List<IntradayTraded>` reads back, unless D13's fallback applies.
18. `Outcome.Status` and `Outcome.status()` are new.
19. `jackson-annotations` is an `api` dependency and a `requires transitive` module.

## 9. Test strategy

Order per change: capture (where wire behaviour is involved), failing test, code (`AGENTS.md:60`).

- **History** (`HistoryServiceTest`, against `Clock.fixed`).
  - For each coarse interval, MAX sends `period1=-2208988800`, `period2=<clock>` and no `range`. For each intraday interval it sends the D1 cap, and 30m uses the 15m cap. Non-MAX ranges are unchanged. *Correction after the PR #61 review (2026-11-30):* a 30m window starting mid-slot returns its first whole bucket, equal to Yahoo's own 30m bar (D1).
  - Granularity: a mismatch throws (C1 body); 60m≡1h passes; `5d`/`1wk`/`1mo`/`3mo` pass on the C13 and C14 bodies, with any alias those captures forced; absent or unknown passes; empty bars (C11) pass. The 30m path compares against 15m, and its metadata reports 30m.
  - The mismatch message names the requested, fetched and served intervals, and the exception exposes all three.
  - `thirtyMinuteErrorExplainsFetchedInterval` (`HistoryServiceTest.java:296-306`) is rewritten: the 15m error propagates unchanged (D3).
  - `TickerTest`: `dividends()` reaches the wire with `period1` (replacing the `range=max` assertion at `TickerTest.java:286`).
- **Errors.**
  - `YFinanceExceptionTest` reads the README table (D5).
  - `YahooFeignTest`: transport types and messages, plus `yahooEnvelope`/`yahooCode`/`yahooDescription` from an envelope and their absence on HTML.
  - `TransientErrorRetryInterceptorTest`: the budget overrun returns the 5xx, and "Canceled" still throws.
  - `FanOutTest`: interrupt → retryable transport.
  - `CrumbStoreTest`: 429 and I/O are transient through the new types; cooldown `retryAfter`; consent only on rejection.
  - Not-found: `HistoryServiceTest`/`OptionsServiceTest` on the C5–C9 bodies, at the recorded status and at 2xx. An HTML 404, a `finance`-envelope `Not Found` 404 and the C15 misroute stay `YFHttpException`. Options: the C8 answer gives `YFSkippedException(NO_DATA)`; a present result without `expirationDates` gives `Optional.empty()`.
  - `DomainServiceTest`: an industry 404 is a `YFMissingDataException` with the `YFHttpException` as cause.
  - `RawQuoteClientTest`: the envelope-gated quoteSummary 404 on the C9 body, the description fallback if C9 shows no `Not Found` envelope, and any other 404 as `YFHttpException`.
  - `TickersTest`/`YFinanceTest`: an unknown history is `Skipped(NO_DATA)`. This replaces the pinned `Failed` at `YFinanceTest.java:223-233` and `TickersTest.java:139-159`, and the summary-log assertion at `TickersTest.java:205-213`. *Correction after the build (2026-11-30):* in `YFinanceTest` the change covers both `histories…` tests (`:222-248` at 84194ca), and the batch `options(...)` test (`optionsOfAnUnknownSymbolIsSkipped`) pins `Skipped(NO_DATA)` for an unknown symbol's options.
- **JSON** (new class `PublicModelJsonRoundTripTest`, in the root package so it can use `YFinance.fromApis`).
  1. **Discover.** Walk the generic return types of every public method on `YFinance`, `Ticker` and `Tickers`, through components, `Optional`, `List`, `Map`, type arguments and `permits`. The result is the covered type set, minus the D17 exclusion list, each entry with a reason.
  2. **Run.** Call every facade family over `YahooDispatcher`: instruments, `listings`, the four detail kinds, histories, both `statements` batch forms (enum-keyed maps holding `String`- and `LocalDate`-keyed `lineItems`), options, shares, valuation, news, search, lookup, sector, industry, the three screens. Add synthetic `Skipped` and `Failed` outcomes for every exception kind.
  3. **Check coverage.** Collect every record class reached in the results; the reached set must equal the covered set. A new public type therefore fails the test until it has a sample.
  4. **Round-trip** each result on a default `JsonMapper` and a strict one (`FAIL_ON_UNKNOWN_PROPERTIES` on). Compare with `equals`; anything containing a `Failed` is compared piecewise.
  5. **Check annotations.** Every sealed type in the covered set carries `@JsonTypeInfo`, and its `@JsonSubTypes` cover its `permits`. The `Instrument` names are a bijection with `AssetClass`. Under D13's fallback the tier interfaces are exempt. *Correction after the build (2026-11-30):* the discovery of item 1 applies D17's exclusions (the facade types included) and its two walk rules (type variables to their bound, a `@JsonValue` type to its method's return type), and fails closed on an internal type, an array or an unknown type shape. D13's primary branch held on 3.2.4, so the tier interfaces are checked, not exempt.
  6. **Tier interfaces.** No facade returns `Fund`, `Quoted` or `IntradayTraded`, so the test also round-trips `List<Quoted>`, `List<Fund>` and `List<IntradayTraded>` built from the fixture instruments (via `TypeReference`). This is the riskiest Jackson interaction in the design: one record implementing several annotated interfaces. A 3.1.8 probe passed; if it fails on 3.2.4, D13's fallback applies and this item is dropped.
  7. **Samples.** Values come from captures. Only `Outcome.Skipped`, `Outcome.Failed` and the exception kinds Yahoo cannot be made to produce offline (transport, rate limit, auth, granularity mismatch) are built by hand. *Correction after the build (2026-11-30):* the granularity mismatch is no longer hand-built: the C1 capture produces it offline (`histories` of the coarse symbol, MAX, 1d). `CapitalGain` is hand-built instead (VFIAX's captured history with one added `CapitalGain`), because no capture carries a `capitalGains` event (C12).
- **Smoke.** `ModulePathSmoke` gets the D17 round trip.
- **Volume** (new classes `ChartMapperTest`, `OptionsMapperTest`).
  - Values `[1.0, 1.5, 9.3e18, -1, null, {"raw": 7}]` map to `[1, ∅, ∅, ∅, ∅, 7]`, with one DEBUG line counting 3 drops (`LogCapture`).
  - Before the DTO change, a red test records what Jackson 3.2.4 does with the `Long` DTO, so the defect is pinned rather than assumed.
  - A non-numeric string count (`"N/A"`) fails the response as malformed, pinning D18's narrowed goal.
- **Live.**
  - `LiveYahooIntegrationTest` adds a spacing assertion to the MAX/1d test (`:288`): median gap ≤ 4 days. This is a test assertion, not library logic.
  - The `Errors` tests (`:943-958`) take the new types.
  - Add one MAX test per intraday cap group.
- **Gates.**
  - `./gradlew build`.
  - `./gradlew compileIntegrationTestJava` (`build` does not compile that source set; only CodeQL and the weekly live job do).
  - `./gradlew integrationTest`, run once by the owner after the captures are committed.
  - The JaCoCo branch floor needs a test for each new classifier branch: status × envelope × endpoint.

## 10. Plan shape

- **The plan.** It goes in `docs/superpowers/plans/2026-11-30-yfinance-2-0-fixes.md`; the directory does not exist yet. It is archived to `docs/superpowers/archive/plans/` after merge.
- **Branch and PR.** The branch is `yfinance-2-0-fixes`, cut from a freshly fetched `origin/main`; run `./gradlew build` there first (Error Prone 2.52.0 is new on that base). The PR goes into `main` and is merged with a merge commit, only on the owner's word. Its body lists section 8.
- **Order.**
  1. **Captures (C1–C15) first.** The owner runs them; nothing marked provisional here is final until then. If C13 or C14 shows a coarse label differing from the request, the alias goes into D2's match rules before the check is enabled. If C1 echoes `1d`, the plan stops here and reports it (D2).
  2. Exceptions (D4–D11), because history and not-found depend on the types.
  3. History (D1–D3).
  4. Volume (D18).
  5. JSON (D12–D17), last, because it serializes the final types.
  6. Docs (D20) and `CHANGELOG.md` (new file: a 2.0.0 section with the breaking list and a short migration guide).

## 11. Release

- **No API-compatibility gate.** japicmp is not added. It guards a no-break release; breaking is allowed here, and section 8 lists the breaks instead.
- **Run.** Actions → Release on `main` with `bump: major`. The latest tag is `v1.0.1`, so this gives 2.0.0 and tag `v2.0.0`.
- **Version** *(author's call)*. Ship 2.0.0. The registry holds only 1.0.0 and 1.0.1 (GitHub Packages API, checked 2026-11-30), and the tag `v2.0.0` is new: the withdrawn releases used the bare tag `2.0.0`. If GitHub Packages refuses to re-upload the withdrawn version 2.0.0, ship 2.0.1 as the first 2.x. No owner question is needed.
- **Risk.** The **package version** `2.0.0` was published and withdrawn on 2026-10-02 (`RELEASING.md` Notes). `release.yml` runs `.github/scripts/check-published.sh` (`check-published.sh:17-30`) before publishing.
  - If the registry answered 200 for `2.0.0`, the workflow would **skip the publish but still create the immutable tag and release** (`release.yml:96-124`). The tag would then point at new code while the package holds the withdrawn build.
  - If it answers 404 but refuses the upload of a once-deleted version, the publish step fails before tagging, which is safe.
- **Before triggering,** the owner runs the same HEAD request against `…/yfinance-java/2.0.0/yfinance-java-2.0.0.pom` with a `read:packages` token.
  - On a 404, run Release with `bump: major`.
  - After a refused upload, or on a 200 (not expected, given the listing above), first merge the `CHANGELOG.md` rename to 2.0.1 into `main` (the tag is cut from `main`'s HEAD and is immutable), then run Release with `version: 2.0.1`, the workflow's explicit-version input (`release.yml:22, 58-59`) *(author's call: a 200 gets the same answer as a refused upload)*.
- **Release notes.** They are generated by the workflow. `CHANGELOG.md`, committed in the PR, is the migration reference, and the README links it. If 2.0.1 ships, the `CHANGELOG.md` section is renamed to 2.0.1 before the run (above), and both it and the GitHub release text (edited after the workflow creates it) say: "2.0.0 was published and withdrawn on 2026-10-02 and cannot be reused; 2.0.1 is the first 2.x release."

## 12. Left to the builder

- Internal names: `NotFound`, `YahooErrorCodes`, `TransientStatus`, `MAX_LOOKBACK`, the `YFError` nested record names, and the capture file naming within `fixtures/chart/`.
- Whether `CrumbStore.getCrumb()` stays at all; it has no main caller.
- Exact DEBUG wording, keeping key-values as the OHLC drop line does.
- Which C1 symbol: WHLR, CAN or SITM (ztrade's 2026-11-27 candidates), or any other with roughly 7–15 years of history whose `range=max&interval=1d` is not daily. Record the choice in the capture class.
- Whether the facade fixture is C2 or a separate 1mo AAPL capture (file size).
- Whether qualified `opens` are needed on the module path (D17); the smoke test decides.

## 13. Open questions

None. The three earlier questions (version, echoed granularity, sealing) and the builder check's five (not-found rule, coarse intervals, multi-interface fallback, else-branches, ztrade evidence) are settled as author's calls, listed under "Calls made by the author" at the top.
