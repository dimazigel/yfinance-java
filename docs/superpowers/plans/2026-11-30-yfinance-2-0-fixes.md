# yfinance-java 2.0.0 Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship yfinance-java 2.0.0: `Range.MAX` returns the finest bars Yahoo holds, a wrong-granularity history never reaches the caller, chart/options not-found is a skip, exception types are disjoint by cause, every facade result round-trips through Jackson 3, and volume decoding never truncates or fails the response.

**Architecture:** Real captures (C1–C15) come first and settle every provisional value; the exception tree is reshaped next (sealed, disjoint, retryability per type) because history and not-found depend on it; then history (MAX as an explicit period, a granularity check), volume (`BigDecimal` + exact mapping), JSON (annotations on the sealed model, exceptions through a public `YFError` record), docs and `CHANGELOG.md`.

**Tech Stack:** Java 21, Gradle 9 (Kotlin DSL, `gradle/libs.versions.toml`), OpenFeign 13.17, OkHttp 5.5.1, Jackson 3.2.4 (`tools.jackson.*`, annotations on `com.fasterxml.jackson.annotation`), JUnit 5, AssertJ, MockWebServer, Logback (tests), Error Prone 2.52.0 + NullAway 0.14.3 (JSpecify).

**Spec:** `docs/superpowers/specs/2026-11-30-yfinance-2-0-fixes-design.md` (D1–D20, §8 breaking changes, §9 tests, §10 order, §11 release). Read it with this plan; `D<n>`, `C<n>` and `§<n>` below refer to it.

Paths below are relative to the repository root. `M/` is `src/main/java/io/github/dimazigel/yfinance/`, `T/` is `src/test/java/io/github/dimazigel/yfinance/`, `IT/` is `src/integrationTest/java/io/github/dimazigel/yfinance/`. Line numbers are from `origin/main` 84194ca.

## Global Constraints

Copied from the spec; every task's requirements include them.

- **Build.** `./gradlew build` runs Error Prone, NullAway (JSpecify, `onlyNullMarked`) and `-Werror` on main code. It also runs doclint `all,-missing` on the exported packages, so every new public member gets Javadoc. Then come Spotless, the JaCoCo floor (85 % line, 60 % branch, over the whole bundle) and `moduleSmokeTest` (`AGENTS.md:16, 22`).
- **`build` does not compile `src/integrationTest`** (`build.gradle.kts:251-264`). Only CodeQL (`.github/workflows/codeql.yml:45`) and the weekly live job (`.github/workflows/live.yml:35`, `./gradlew integrationTest`) do, so `./gradlew compileIntegrationTestJava` is an explicit gate.
- **Model rules** (`AGENTS.md:53-54, 64`). Records with immutable collections. No `@Nullable` in the public model packages; absence is `Optional`. Compact-constructor guards only for invariants the constructor reads. The `exception` package is not in the no-`@Nullable` list, and `YFRateLimitException` already takes a `@Nullable` constructor argument with an `Optional` accessor; new exception fields follow that precedent.
- **Mapping rule** (`AGENTS.md:58`). An unmappable datum is dropped and logged at DEBUG. Structural breakage throws `YFDataException`.
- **Logging** (`AGENTS.md:65`). Fluent SLF4J. The `history`/`options` op scopes stay. WARN only for degraded or gave-up. Never log an exception the library also throws.
- **Testing.** Fixture-first and offline. Captures go only through `YahooClientFactory.apiClient(EndpointConfig.production())` in a `@Tag("live")` test, never curl (`AGENTS.md:60-61`). Recording needs live Yahoo, so it is a plan step the owner runs.
- **JPMS** (`src/main/java/module-info.java`). Model packages are exported, not opened. Jackson annotations are a non-transitive `requires` today (`:14`).
- **Sealing and the classpath.** Unit tests run on the classpath, where a sealed class's permitted subclasses must live in the same package. Every exception subclass sealed in D4 lives in `exception`.
- No library `Module`, `ObjectMapper` or `JsonMapper` for consumers, and no Jackson databind type in a public signature (`AGENTS.md:22`, `DependencyHygieneTest`).
- No compatibility shims, deprecations or legacy JSON readers. This is a major release, and nothing promised a JSON form before.
- No silent coercion. A dropped datum is logged at DEBUG, and a wrong-granularity history throws.
- No bar-spacing heuristics *(author's call)*. Yahoo reports the interval it served in `meta.dataGranularity` (D2), so the check on that field is enough.
- No blanket "404 means not found" rule. Not-found is classified per endpoint from Yahoo's answer (D9).
- Jackson 2 as a supported consumer *(author's call)*: expected to work, untested, stated in the README.
- **Release.** 2.0.0 ships; if GitHub Packages refuses the re-upload, 2.0.1 does (section 11). The PR goes into `main` and is merged with a merge commit, only on the owner's word.

Plan-level rules (repository conventions, `AGENTS.md`):
- Work only in `/Users/dimi/IdeaProjects/yfinance`; use `./gradlew`, never a system `gradle`. Run `./gradlew spotlessApply` before every commit.
- Every commit step runs `./gradlew build` first; add `./gradlew compileIntegrationTestJava` whenever a public type or `src/integrationTest` changes.
- Commit subjects follow the log: `<Area>: <imperative summary>` (`News: port Ticker.news to …`). Bodies explain why, list the changes as `- ` bullets, and end with `Verified: ./gradlew build green; <other gates run>`, then the co-author trailer the executing session supplies. `git add` names explicit paths, never `-A` or `.`.
- Never call Yahoo except in the owner-run steps marked **(owner)**. Never push, open the PR, merge or release without the owner's word.

## Review Focus

Inputs the spec implies but its §9 tests do not exercise, most likely to bite first; each is pinned by the named test in the owning task.

1. **A daily query with an explicit period (not MAX) that Yahoo answers with coarse bars** must throw `YFGranularityMismatchException` too; the check guards every fetch, not only MAX. Test `HistoryServiceTest.anExplicitPeriodDailyQueryServedCoarseBarsAlsoThrows` (Task 12).
2. **One symbol of a `histories(...)` batch served the wrong granularity** must be `Failed` (not `Skipped`), not retryable, with the other symbols `Ok`. Test `TickersTest.aGranularityMismatchInABatchIsFailedNotSkipped` (Task 12).
3. **An option contract whose only defect is a non-whole `volume` or `openInterest`** must be kept with that field empty; the dropped-contract count must not move. Test `OptionsMapperTest.aBadCountEmptiesTheFieldButKeepsTheContract` (Task 13).
4. **JSON carrying an invalid `Symbol` (blank) or `Isin` (bad check digit)** must fail on read instead of producing an invalid value. Tests `SymbolTest.jsonReadRevalidates` and `IsinTest.jsonReadRevalidates` (Task 15).
5. **A caller thread interrupted during a 5xx backoff** must get a retryable `YFTransportException` and keep its interrupt flag. Test `YahooFeignTest.interruptDuringA5xxBackoffIsARetryableTransportExceptionAndKeepsTheFlag` (Task 3).

---

## Task 0: Branch and green baseline

**Files:**
- Add (already written, untracked on local `main`): `docs/superpowers/specs/2026-11-30-yfinance-2-0-fixes-design.md`, `docs/superpowers/plans/2026-11-30-yfinance-2-0-fixes.md`

**Interfaces:**
- Consumes: nothing.
- Produces: branch `yfinance-2-0-fixes` at `origin/main` (84194ca or later) plus one docs commit; every later task commits on it.

- [ ] **Step 1: Cut the branch from a freshly fetched `origin/main`**

Run: `git fetch origin && git switch -c yfinance-2-0-fixes origin/main`
Expected: `git log -1 --format=%h` prints 84194ca or a later `origin/main` commit; the two untracked docs are still in the working tree (`git status --short`). Local `main` is two commits behind `origin/main` (7de42a8), so never branch from it.

- [ ] **Step 2: Build the base before touching it (Error Prone 2.52.0 is new on it)**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`, including `moduleSmokeTest` printing `module path smoke: OK`. A red base is reported to the owner, not fixed inside this plan.

- [ ] **Step 3: Commit the design and this plan, so both reach the PR**

```bash
git add docs/superpowers/specs/2026-11-30-yfinance-2-0-fixes-design.md docs/superpowers/plans/2026-11-30-yfinance-2-0-fixes.md
git commit -m "Docs: yfinance-java 2.0 fixes design and implementation plan"
```

---

## Task 1: Chart captures C1–C15 (owner-run) and the `Captures` test helper

Every provisional value in the spec is settled here. Nothing later is final until this task's decision table is filled in.

**Files:**
- Create: `IT/CaptureChartFixtures.java`
- Modify: `IT/CaptureOptionFixtures.java:26-54` (add the C8 case), `IT/CaptureInstrumentFixtures.java:20-60` (add the C9 case)
- Create: `T/testsupport/Captures.java`
- Create (test): `T/testsupport/ChartCapturesTest.java`
- Create (by the owner's run): `src/test/resources/fixtures/chart/<case>.<status>.json` (`.html` when the body is not JSON), `src/test/resources/fixtures/options/options-unknown.<status>.<ext>`, `src/test/resources/fixtures/instruments/qs-unknown.<status>.<ext>`

**Interfaces:**
- Consumes: `YahooClientFactory.apiClient(EndpointConfig.production())`, `Fixtures.load(String)`.
- Produces (every later test loads captures only through these, never by file name):
  - `public final class Captures` with `public static Capture chart(String caseId)`, `public static Capture options(String caseId)`, `public static Capture quoteSummary(String caseId)`, reading `fixtures/chart/`, `fixtures/options/` and `fixtures/instruments/` respectively. Each resolves the single file `<dir>/<caseId>.<status>.<ext>` and fails the test when there is not exactly one.
  - `public record Capture(String file, int status, String body)` with `public MockResponse response()` (the recorded status and body; `Content-Type` `application/json`, or `text/html` when the body starts with `<`) and `public JsonNode json()`.
  - Case ids: C1 `max-range-1d`; C2 `max-period-1d`; C12 `vfiax-5y-1d`; C3 `aapl-5y-1d`, `aapl-10y-1d`; C4 `cap-<wire>-at` and `cap-<wire>-over` for `1m`, `2m`, `5m`, `15m`, `90m`, `60m`, `1h`; C5 `unknown`; C6 `aapl-3mo-1m`; C7 `delisted-ride`; C8 `options-unknown`; C9 `qs-unknown`; C10 `aapl-5d-30m`, `aapl-5d-60m`, `aapl-5d-1h`; C11 `aapl-weekend-1d`; C13 `aapl-2y-<wire>` and C14 `aapl-max-<wire>` for `5d`, `1wk`, `1mo`, `3mo`; C15 `misroute`.

- [ ] **Step 1: Write the failing fixture-invariant test**

`T/testsupport/ChartCapturesTest.java` reads the captures with a plain `JsonMapper` and pins what the plan builds on:

```java
@Test void everyCaseHasExactlyOneFile() {
    CASE_IDS.forEach(id -> assertThat(Captures.chart(id).body()).isNotBlank());   // the 35 chart ids above
    assertThat(Captures.options("options-unknown").body()).isNotBlank();
    assertThat(Captures.quoteSummary("qs-unknown").body()).isNotBlank();
}
@Test void c1IsCoarseAndYahooSaysSo() {          // the D2 stop rule
    var c1 = Captures.chart("max-range-1d");
    assertThat(c1.status()).isEqualTo(200);
    assertThat(granularity(c1)).isIn("1wk", "1mo");
    assertThat(medianGapDays(c1)).isGreaterThan(4);
}
@Test void c2IsDailyFromANegativePeriod1WithDividendsAndSplits() {
    var c2 = Captures.chart("max-period-1d");
    assertThat(c2.status()).isEqualTo(200);
    assertThat(granularity(c2)).isEqualTo("1d");
    assertThat(medianGapDays(c2)).isLessThanOrEqualTo(4);
    assertThat(events(c2, "dividends")).isNotEmpty();
    assertThat(events(c2, "splits")).isNotEmpty();
}
@Test void c12CarriesACapitalGain() { assertThat(events(Captures.chart("vfiax-5y-1d"), "capitalGains")).isNotEmpty(); }
@Test void c11IsAnEmptyWindow() { assertThat(Captures.chart("aapl-weekend-1d").json().at("/chart/result/0/timestamp").isMissingNode()).isTrue(); }
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.testsupport.ChartCapturesTest'`
Expected: FAIL, `Captures` does not exist (then, once it does, "no capture for max-range-1d").

- [ ] **Step 3: Implement `Captures` and `CaptureChartFixtures`**

`CaptureChartFixtures` follows `CaptureOptionFixtures`: `@Tag("live")`, `@EnabledIfEnvironmentVariable(named = "CAPTURE_FIXTURES", matches = "1")`, raw `GET`s through `YahooClientFactory.apiClient(EndpointConfig.production())` on `https://query1.finance.yahoo.com/v8/finance/chart/<symbol>`, `CAPTURE_ONLY=<id>,<id>` limiting the cases. It writes each body **verbatim** (no re-printing: HTML stays HTML, sizes stay wire sizes) to `<case>.<status>.<ext>` and deletes any other `<case>.*` file first, so a re-capture never leaves two. Every request sends `events=div,splits,capitalGains` unless the case says otherwise. Requests per case (spec D19 table; `now` is the capture's own clock):
- C1: `range=max&interval=1d` for `COARSE_SYMBOL`, a `static final String` the builder sets to `"WHLR"` (candidates WHLR, CAN, SITM; spec §12 asks for the choice in the capture class). After writing the body the case asserts a median bar gap over 4 days, else fails with "`<symbol>` answered daily bars; set `COARSE_SYMBOL` to the next candidate and re-run `CAPTURE_ONLY=max-range-1d,max-period-1d`". The owner edits the constant and re-runs; no candidate left is the stop rule (Step 5).
- C2: `period1=-2208988800&period2=<now>&interval=1d` for `EVENTS_SYMBOL`, a `static final String` initialised to `COARSE_SYMBOL`. The case asserts at least one dividend and one split, else fails with "set `EVENTS_SYMBOL` to `"AAPL"` and re-run `CAPTURE_ONLY=max-period-1d`". A `max-period-1d` re-run on its own uses the constant as committed.
- C3, C6, C10, C12, C13: `range=<r>&interval=<i>` as listed. C11: `period1`/`period2` spanning the most recent Saturday 00:00Z to Sunday 23:59:59Z, `1d`.
- C4: `period1=<now − cap>` and `period1=<now − cap − 2 d>`, `period2=<now>`, with D1's caps (1m 7 d; 2m/5m/15m/90m 59 d; 60m/1h 729 d).
- C14: `period1=-2208988800&period2=<now>` per coarse interval.
- C5 `NO_SUCH_SYMBOL_XYZ`, C7 `RIDE`, both `range=1mo&interval=1d`. C15: `GET /v8/finance/chartx/AAPL?range=1mo&interval=1d`.
- C8 (in `CaptureOptionFixtures`): `/v7/finance/options/NO_SUCH_SYMBOL_XYZ`, written as `options-unknown.<status>.<ext>`. C9 (in `CaptureInstrumentFixtures`): the class's quoteSummary request for `NO_SUCH_SYMBOL_XYZ`, written as `qs-unknown.<status>.<ext>`. Both write `response.code()` into the name and `body().string()` verbatim, `.json` or `.html` by the chart rule; C8 bypasses `CaptureOptionFixtures.fetch`, whose `readTree` and pretty printer would drop the status and throw on HTML. Each runs **only** when `CAPTURE_ONLY` names it, and then the class skips its existing symbol loop, so no committed fixture is rewritten; without it the classes behave as today. Their existing outputs keep their names and stay without a status: a narrowing of D19's "same status recording", stated in the commit body (renaming them would rewrite fixtures other tests load).

About 40 requests in all.

- [ ] **Step 4: Verify the capture classes compile and are skipped without the variable**

Run: `./gradlew compileIntegrationTestJava && ./gradlew integrationTest --rerun --tests '*CaptureChartFixtures*'`
Expected: compile succeeds; the test is reported as skipped (no `CAPTURE_FIXTURES`), and no request leaves the machine.

- [ ] **Step 5 (owner): Run the captures**

Run three commands (one Gradle invocation shares one environment, so the filters cannot be combined). `--rerun` is required: Gradle does not track environment variables as `Test` inputs and `org.gradle.caching=true` is set, so without it a run whose only change is `CAPTURE_FIXTURES`/`CAPTURE_ONLY` is UP-TO-DATE or restored from cache and captures nothing. Every later re-capture (Step 6, Task 11's caps) uses the same form.
```bash
CAPTURE_FIXTURES=1 ./gradlew integrationTest --rerun --tests '*CaptureChartFixtures*'
CAPTURE_FIXTURES=1 CAPTURE_ONLY=options-unknown ./gradlew integrationTest --rerun --tests '*CaptureOptionFixtures*'
CAPTURE_FIXTURES=1 CAPTURE_ONLY=qs-unknown ./gradlew integrationTest --rerun --tests '*CaptureInstrumentFixtures*'
```
Expected: 35 files under `fixtures/chart/`, plus `options-unknown.*` and `qs-unknown.*`; `git status --short src/test/resources/fixtures` shows no modified existing file. Then `./gradlew test --tests 'io.github.dimazigel.yfinance.testsupport.ChartCapturesTest'` passes.
**Stop rule:** if `c1IsCoarseAndYahooSaysSo` fails because C1 reports `1d` over coarse bars, or WHLR, CAN and SITM all answered daily bars, stop the plan here and report it to the owner (D2); do not build a backstop.

- [ ] **Step 6: Fill in the decision table and record it in the commit body**

| capture | observation | what the named task does |
|---|---|---|
| C1 | `dataGranularity`; `COARSE_SYMBOL` as committed | Task 12's mismatch tests expect that served interval; label `1d` → stop (Step 5) |
| C2 | `EVENTS_SYMBOL` as committed; dividends, splits, bar count, `meta` values | Task 2: facade fixture for every `1d` chart; its counts and `meta` values become test literals |
| C4 | each `at` answer 200 with bars, `over` status/code | Task 11: a cap whose `at` answer fails is re-captured at cap − 1 d by the owner and the constant set to the largest cap that answered 200 (1m included: this decides whether 1m needs a margin); the `over` status/code is evidence only (spec §9 Live asks for no over-cap test) |
| C5 | status, envelope key, code | Task 9: `YahooErrorCodes.NOT_FOUND` = C5's `chart.error.code` (expected `Not Found`); a status other than 404 contradicts D9's rule → stop and report |
| C6 | status, code | Task 9's live test: non-2xx → `YFHttpException` with `yahooCode()` present; 200 → `YFDataException` |
| C7 | same shape as C5? | same → Task 9 adds RIDE to the `NO_DATA` test; 200 with bars → no change, note in the commit |
| C8 | (a) `optionChain` envelope `Not Found`; (b) 200 with `result` empty or missing; (c) 200 with a result without `expirationDates`; (d) anything else (an HTML or `finance`-envelope 404, another code) | Task 9: (a) envelope rule only; (b) also the empty-result rule; (c) neither (stays `Optional.empty()`; Task 9's unknown-options tests expect `Optional.empty()`/`Ok(empty)`), and Task 18 drops the options clause from §8 item 12; (d) stop and report to the owner |
| C9 | (a) 404 + `quoteSummary` envelope `Not Found`; (b) 404 without it, description starting `Quote not found for symbol`; (c) anything else | Task 10: (a) envelope recogniser; (b) description recogniser `Quote not found for symbol`; (c) stop and report to the owner |
| C10 | labels of `30m`, `60m`, `1h` | Task 12: `30m` served as `60m` confirms the 15m workaround; `1h` labelled `60m` (or the reverse) is the existing 60m≡1h rule; the interval `aapl-5d-60m` reports is Task 12's `C10_60M_SERVED` |
| C11 | no `timestamp` | Task 12's empty-window test |
| C13, C14 | label per coarse interval | Task 12 adds an alias to `sameGranularity` for each label that differs from the request, before the check is enabled |
| C15 | status, envelope key, code | Task 9: must stay `YFHttpException`; a `chart`-envelope `Not Found` at 404 here would make misroutes indistinguishable → stop and report |

Non-capture branches, decided where they fall: D13 fallback (Task 15), D17 qualified `opens` (Task 17), 2.0.0 versus 2.0.1 (Task 19).

- [ ] **Step 7: Commit**

```bash
./gradlew spotlessApply && ./gradlew build && ./gradlew compileIntegrationTestJava
git add src/integrationTest/java/io/github/dimazigel/yfinance/CaptureChartFixtures.java \
  src/integrationTest/java/io/github/dimazigel/yfinance/CaptureOptionFixtures.java \
  src/integrationTest/java/io/github/dimazigel/yfinance/CaptureInstrumentFixtures.java \
  src/test/java/io/github/dimazigel/yfinance/testsupport/Captures.java \
  src/test/java/io/github/dimazigel/yfinance/testsupport/ChartCapturesTest.java \
  src/test/resources/fixtures/chart \
  src/test/resources/fixtures/options/options-unknown.* src/test/resources/fixtures/instruments/qs-unknown.*
git commit -m "Fixtures: capture chart cases C1-C15 with their HTTP status" -m "<the filled decision table; the D19 narrowing of Step 3 (existing option and quoteSummary captures keep their status-less names)>" -m "Verified: ./gradlew build green; ./gradlew compileIntegrationTestJava green; ChartCapturesTest green on the owner-run captures"
```

---

## Task 2: Route the chart stub to the captures; delete the hand-made chart

**Files:**
- Modify: `T/testsupport/YahooDispatcher.java:21-22` (Javadoc), `:51-54` (add `COARSE`), `:137-143` (`chart`), the `/v8/finance/chart/` branch of `dispatch` that calls it
- Modify: `src/moduleTest/java/io/github/dimazigel/yfinance/moduletest/ModulePathSmoke.java:80-81`
- Modify: `T/internal/service/HistoryServiceTest.java:52,83,143,157,174,185,323,364` and the value assertions of `parsesBarsDividendsSplitsAndMetadata` (`:51-80`, `meta.symbol()` at `:77` and `regularMarketPrice` at `:78` included), `metadataIsNonNull` (`:82-90`, the `regularMarketTime` and trading-period literals) and `metadataCarriesGranularityRangesAndTradingPeriods` (`:322-339`)
- Modify: `T/internal/api/YahooApisTest.java:41,51`
- Modify: `T/TickerTest.java:271-288`, `T/YFinanceTest.java:222-248` (both `histories…` tests), `T/TickersTest.java:139-159`
- Delete: `src/test/resources/fixtures/chart_aapl_1d.json`

**Interfaces:**
- Consumes: `Captures.chart(String)` (Task 1).
- Produces: `YahooDispatcher.COARSE = "COARSE_XYZ"` (a symbol whose daily chart is C1) and this routing, which Tasks 9–12 rely on:

| request | capture |
|---|---|
| symbol `UNKNOWN` | `unknown` (C5, recorded status) |
| symbol `RIDE` | `delisted-ride` |
| symbol `VFIAX` | `vfiax-5y-1d` |
| symbol `COARSE` | `max-range-1d` |
| interval `60m` or `1h` | `aapl-5d-<wire>` |
| other intraday (`1m`, `2m`, `5m`, `15m`, `90m`) | `cap-<wire>-at` |
| interval `5d`, `1wk`, `1mo`, `3mo` | `aapl-2y-<wire>` when `range` is sent, else `aapl-max-<wire>` |
| anything else (`1d`) | `max-period-1d` (C2) |

- [ ] **Step 1: Point the tests at the captures (they fail until the dispatcher routes)**

Replace every `Fixtures.jsonResponse("chart_aapl_1d.json")` with `Captures.chart("max-period-1d").response()`. Replace hand-fixture literals with C2's, read once from the file and written as literals: `hasSize(3)` becomes `hasSize(<C2 bars with complete OHLC>)`, `0.24` the amount of C2's first dividend, `"4:1"` the ratio of its first split, and the `meta` values (`symbol`, which is C2's symbol, not the requested AAPL, whenever `EVENTS_SYMBOL` is not AAPL; `regularMarketPrice`, `regularMarketTime`, trading periods) C2's `meta`. `TickerTest`'s `singleElement()` on dividends/splits becomes `first()`.

- [ ] **Step 2: Run them to verify the facade ones fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.TickerTest' --tests 'io.github.dimazigel.yfinance.YFinanceTest' --tests 'io.github.dimazigel.yfinance.TickersTest'`
Expected: FAIL; the dispatcher still serves 3 hand-made bars.

- [ ] **Step 3: Implement `private static MockResponse chart(HttpUrl url)` in `YahooDispatcher` with the table above; delete `chart_aapl_1d.json`; point `ModulePathSmoke` at C2's file name**

`ModulePathSmoke` gets the fixtures directory as `args[0]` and no test helpers, so it names C2's actual file (`chart/max-period-1d.200.json`).

- [ ] **Step 4: Run the build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`; `rg -l chart_aapl_1d src` prints nothing.

- [ ] **Step 5: Commit**

```bash
git add src/test/java/io/github/dimazigel/yfinance/testsupport/YahooDispatcher.java \
  src/moduleTest/java/io/github/dimazigel/yfinance/moduletest/ModulePathSmoke.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/HistoryServiceTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/api/YahooApisTest.java \
  src/test/java/io/github/dimazigel/yfinance/TickerTest.java src/test/java/io/github/dimazigel/yfinance/YFinanceTest.java \
  src/test/java/io/github/dimazigel/yfinance/TickersTest.java src/test/resources/fixtures/chart_aapl_1d.json
git commit -m "Fixtures: serve real chart captures from the stub; drop the hand-made chart" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 3: `YFTransportException` for every I/O wrap (D6)

**Files:**
- Create: `M/exception/YFTransportException.java`
- Modify: `M/internal/http/YahooFeignClient.java:12-20, 40`, `M/internal/http/YahooDecoder.java:16-26, 48-49, 63-69`, `M/internal/batch/FanOut.java:36-39, 85-87`
- Test: `T/internal/http/YahooFeignTest.java:233-242, 244-255, 257-267`, `T/internal/batch/FanOutTest.java:111-160`, `T/exception/YFinanceExceptionTest.java`

**Interfaces:**
- Consumes: nothing new.
- Produces: `public final class YFTransportException extends YFinanceException` with `public YFTransportException(String message, @Nullable String path, IOException cause)`, `public Optional<String> path()`, `isRetryable()` → `true`. Messages: `"I/O error calling Yahoo Finance for <path>"` (feign client and both decoder sites), `"Interrupted fetching <symbol>"` (`FanOut`, path absent).

- [ ] **Step 1: Write the failing tests**

```java
// YahooFeignTest (renames: ioFailureIsATransportExceptionAfterOneAttempt, clientTimeoutsAreTransportExceptions,
// disconnectDuringBodyIsATransportException), each:
.isExactlyInstanceOf(YFTransportException.class)
.hasMessage("I/O error calling Yahoo Finance for /probe/AAPL")
.satisfies(e -> { assertThat(((YFTransportException) e).path()).contains("/probe/AAPL");
                  assertThat(((YFTransportException) e).isRetryable()).isTrue(); });

@Test void interruptDuringA5xxBackoffIsARetryableTransportExceptionAndKeepsTheFlag() {   // Review Focus 5
    // server answers 503; client = new OkHttpClient.Builder().addInterceptor(new TransientErrorRetryInterceptor(
    //         RetryConfig.defaults(), delay -> { throw new InterruptedException(); })).build()
    assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true)).isExactlyInstanceOf(YFTransportException.class)
            .satisfies(e -> assertThat(((YFinanceException) e).isRetryable()).isTrue());
    assertThat(Thread.interrupted()).as("flag still set, cleared here").isTrue();
}

// FanOutTest.interruptingTheCaller…: the Failed outcomes now
assertThat(f.error()).isExactlyInstanceOf(YFTransportException.class)
        .hasMessage("Interrupted fetching " + f.symbol())
        .hasCauseInstanceOf(InterruptedIOException.class)
        .satisfies(e -> assertThat(e.getCause()).hasCauseInstanceOf(InterruptedException.class));
assertThat(f.isRetryable()).isTrue();
assertThat(((YFTransportException) f.error()).path()).isEmpty();

// YFinanceExceptionTest
@Test void transportIsRetryable() {
    assertThat(new YFTransportException("I/O error", "/p", new IOException("reset")).isRetryable()).isTrue();
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.http.YahooFeignTest' --tests 'io.github.dimazigel.yfinance.internal.batch.FanOutTest' --tests 'io.github.dimazigel.yfinance.exception.YFinanceExceptionTest'`
Expected: FAIL to compile (`YFTransportException` missing).

- [ ] **Step 3: Implement**

Add the class (Javadoc on the class and each public member; `serialVersionUID`). Map the three `IOException` catches to it with the path (`URI.create(request.url()).getPath()` in the client, `path(response)` in the decoder). In `FanOut.join`: `var io = new InterruptedIOException("Interrupted fetching " + symbol); io.initCause(ie);` then `new YFTransportException("Interrupted fetching " + symbol, null, io)`, re-setting the flag as today. Interceptor interrupts and `"Canceled"` already surface as `IOException`s through `YahooFeignClient`, so they need no change. Update the Javadoc of the three classes.

- [ ] **Step 4: Run the build**

Run: `./gradlew build && ./gradlew compileIntegrationTestJava`
Expected: `BUILD SUCCESSFUL` twice.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/exception/YFTransportException.java \
  src/main/java/io/github/dimazigel/yfinance/internal/http/YahooFeignClient.java \
  src/main/java/io/github/dimazigel/yfinance/internal/http/YahooDecoder.java \
  src/main/java/io/github/dimazigel/yfinance/internal/batch/FanOut.java \
  src/test/java/io/github/dimazigel/yfinance/internal/http/YahooFeignTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/batch/FanOutTest.java \
  src/test/java/io/github/dimazigel/yfinance/exception/YFinanceExceptionTest.java
git commit -m "Errors: a transport failure is its own retryable YFTransportException" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 4: Crumb failures throw honest types; `TransientCrumbFailure` goes (D10)

**Files:**
- Modify: `M/internal/auth/CrumbStore.java:97-103, 121-127, 150-193, 242-263`; delete `:299-310`
- Test: `T/internal/auth/CrumbStoreTest.java:138-200, 268-284, 371-380`

**Interfaces:**
- Consumes: `YFTransportException(String, @Nullable String, IOException)` (Task 3); `YFRateLimitException(String, @Nullable Duration)` and `Optional<Duration> retryAfter()`.
- Produces: `CrumbStore.requestCrumb()` throws `YFRateLimitException` (429, `retryAfter` from the header) or `YFTransportException` (`IOException`, path absent); no internal type extends a public exception any more. `getCrumb()` stays (spec §12; the tests use it) and throws these types.

- [ ] **Step 1: Write the failing tests**

```java
@Test void getCrumbThrowsARateLimitExceptionCarryingRetryAfterOn429() {
    // seed 404, crumb 429 with Retry-After: 7
    assertThatThrownBy(crumbStore::getCrumb).isExactlyInstanceOf(YFRateLimitException.class)
            .satisfies(e -> assertThat(((YFRateLimitException) e).retryAfter()).contains(Duration.ofSeconds(7)));
}
@Test void getCrumbThrowsATransportExceptionOnIoFailure() {
    // crumb request disconnects (SocketPolicy.DISCONNECT_AT_START)
    assertThatThrownBy(crumbStore::getCrumb).isExactlyInstanceOf(YFTransportException.class)
            .hasMessage("I/O error while obtaining crumb");
}
```
The existing cooldown tests (`rateLimitedHandshakeEntersACooldown…`, `retryAfterExtendsTheCooldown`, `tryGetCrumbIsEmptyWhenCrumbEndpointRateLimited`, `tryGetCrumbIsEmptyOnIoFailure`, `aRateLimitedCrumbRequestDoesNotTryTheConsentFlow`) stay as they are: they pin that both types are transient, that `retryAfter` drives the cooldown, and that consent runs only on a rejection.

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.auth.CrumbStoreTest'`
Expected: the two new tests FAIL (`YFAuthException` subclass thrown instead).

- [ ] **Step 3: Implement**

`requestCrumb` throws `new YFRateLimitException(message, retryAfter)` for a 429 and `new YFTransportException("I/O error while obtaining crumb", null, e)` for an `IOException`. `handshake()` gets two catch clauses where it caught `TransientCrumbFailure` (a multi-catch cannot call `retryAfter()`): `YFRateLimitException` starts the cooldown with `e.retryAfter().orElse(null)`, `YFTransportException` with `null`; both log today's WARN and rethrow. `tryGetCrumb()` catches `YFRateLimitException | YFTransportException` and returns empty. In `fetch()` the two `catch (TransientCrumbFailure e) { throw e; }` clauses are deleted, not converted: the new types are not `YFAuthException`s, so they pass the consent ladder untouched. Delete `TransientCrumbFailure`.

- [ ] **Step 4: Run the build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/internal/auth/CrumbStore.java \
  src/test/java/io/github/dimazigel/yfinance/internal/auth/CrumbStoreTest.java
git commit -m "Auth: a 429 or I/O failure on the crumb is a rate-limit or transport exception" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 5: Seal the exception tree; retryability per type; README table as the test (D4, D5, D11)

**Files:**
- Modify: `M/exception/YFinanceException.java` (whole), `YFDataException.java` (whole), `YFHttpException.java` (whole), `YFMissingDataException.java:3-39`, `YFSkippedException.java:6-38`, `YFClassMismatchException.java:6-36`, `YFAuthException.java:5-15`, `YFRateLimitException.java:7-8`, `YFTransportException.java` (Task 3)
- Create: `M/exception/YFGranularityMismatchException.java`, `M/internal/http/TransientStatus.java`
- Modify: `M/internal/http/TransientErrorRetryInterceptor.java:59, 106-108`
- Modify: `M/Tickers.java:76-91` (the `fetch` Javadoc: a foreign exception or a `null` result is a non-retryable `YFDataException`; a `Failed` is retryable exactly when its exception's `isRetryable()` is)
- Modify: `README.md:537-545` (the error table)
- Test: `T/exception/YFinanceExceptionTest.java` (rewrite), `T/batch/BatchTest.java:184-186`, `T/internal/batch/FanOutTest.java:36-49`, `T/TickersTest.java:110-124, 144-145, 158`, `T/YFinanceTest.java:231`

**Interfaces:**
- Consumes: `YFTransportException` (Task 3).
- Produces (D4 tree; constructors public except the base's):
  - `public abstract sealed class YFinanceException extends RuntimeException permits YFTransportException, YFRateLimitException, YFAuthException, YFHttpException, YFDataException`; `public abstract boolean isRetryable()`.
  - `public sealed class YFDataException permits YFMissingDataException, YFClassMismatchException, YFGranularityMismatchException`; `public final boolean isRetryable()` → `false`.
  - `public sealed class YFMissingDataException permits YFSkippedException`; new `YFMissingDataException(String field, String subject, String message, @Nullable Throwable cause)`.
  - `YFSkippedException(Symbol symbol, SkipReason reason, String detail, @Nullable Throwable cause)` (new, `final` class).
  - `public final class YFHttpException extends YFinanceException`: `YFHttpException(int status, String path, String message)` and `YFHttpException(int status, String path, String message, @Nullable String yahooEnvelope, @Nullable String yahooCode, @Nullable String yahooDescription, @Nullable Throwable cause)`; `int status()`, `String path()`, `Optional<String> yahooEnvelope()`, `Optional<String> yahooCode()`, `Optional<String> yahooDescription()`; `isRetryable()` = `TransientStatus.isTransient(status)`.
  - `YFClassMismatchException(Symbol symbol, AssetClass actual, Class<? extends Instrument> requested)`, `Symbol symbol()` (new: `YFError` needs it, Task 16), `Class<? extends Instrument> requested()`.
  - `public final class YFGranularityMismatchException extends YFDataException`: `YFGranularityMismatchException(Symbol symbol, Interval requested, Interval fetched, Interval served)`; `symbol()`, `requested()`, `fetched()`, `served()`. Message `"Yahoo served <served> bars for <symbol>, requested <requested>"`, plus `" (fetched as <fetched>)"` when `fetched != requested`, intervals by `wireValue()`.
  - `public final class TransientStatus` (internal/http): `public static boolean isTransient(int status)` → 500, 502, 503, 504.
  - Every public exception declares `private static final long serialVersionUID = 1L`.

- [ ] **Step 1: Rewrite the README error table (the test's input)**

`README.md:537-545`, one row per concrete type, `isRetryable()` cells machine-readable:

| Exception | `isRetryable()` |
|---|---|
| `YFTransportException` | yes |
| `YFRateLimitException` | yes |
| `YFAuthException` | no |
| `YFHttpException` | 500, 502, 503, 504 |
| `YFDataException` | no |
| ↳ `YFMissingDataException` | no |
| ↳↳ `YFSkippedException` | no |
| ↳ `YFClassMismatchException` | no |
| ↳ `YFGranularityMismatchException` | no |

Keep the Meaning column, rewritten to D4's one-liners (transport: no complete answer; HTTP: a non-2xx status not classified otherwise, with `status()`, `path()`, `yahooEnvelope()`, `yahooCode()`, `yahooDescription()`; data: Yahoo answered, the answer is unusable).

- [ ] **Step 2: Write the failing tests**

```java
// YFinanceExceptionTest (replaces the five hand-written tests)
@Test void readmeErrorTableListsExactlyThePermittedHierarchy() {
    assertThat(readmeRows().keySet()).isEqualTo(concreteSubclassesOf(YFinanceException.class)); // getPermittedSubclasses(), recursive; null = leaf; abstract base has no row
}
@Test void everyRowsRetryabilityIsTheTypes() {
    readmeRows().forEach((type, cell) -> {
        if (cell.equals("yes") || cell.equals("no")) assertThat(SAMPLES.get(type).get().isRetryable()).as(type.getSimpleName()).isEqualTo(cell.equals("yes"));
        else { var listed = parseStatuses(cell);                       // "500, 502, 503, 504"
               IntStream.rangeClosed(400, 599).forEach(s -> assertThat(new YFHttpException(s, "/p", "m").isRetryable()).as("HTTP " + s).isEqualTo(listed.contains(s))); }
    });
}
@Test void retryabilityNeverReadsTheCause() {
    assertThat(new YFDataException("wrapped", new IOException("io")).isRetryable()).isFalse();
    assertThat(new YFHttpException(503, "/p", "m", null, null, null, new IOException("io")).isRetryable()).isTrue();
}
@Test void granularityMismatchNamesAllThreeIntervals() {
    assertThat(new YFGranularityMismatchException(Symbol.of("XYZ"), Interval.ONE_DAY, Interval.ONE_DAY, Interval.ONE_WEEK))
            .hasMessage("Yahoo served 1wk bars for XYZ, requested 1d");
    assertThat(new YFGranularityMismatchException(Symbol.of("XYZ"), Interval.THIRTY_MINUTES, Interval.FIFTEEN_MINUTES, Interval.SIXTY_MINUTES))
            .hasMessage("Yahoo served 60m bars for XYZ, requested 30m (fetched as 15m)");
}
@Test void httpExceptionKeepsEnvelopeCodeDescriptionAndCause() { /* 7-arg ctor: accessors present; 3-arg ctor: all three empty, no cause */ }

// D11 pins: FanOutTest.anExceptionEscapingTheWorkerBecomesFailed and TickersTest.fetchTurnsNullAndRuntimeFailuresIntoFailed add
assertThat(f.error()).isExactlyInstanceOf(YFDataException.class);
assertThat(f.isRetryable()).isFalse();
// BatchTest:184-186: the IOException-caused YFDataException line becomes a YFTransportException (retryable) and a YFDataException with that cause (not retryable)
// Transitional: the unknown-history assertions at TickersTest:144-145, 158 and YFinanceTest:231 expect YFHttpException
// (no longer a YFDataException); Task 9 turns them into Skipped(NO_DATA).
```
`SAMPLES` is a `Map<Class<?>, Supplier<YFinanceException>>` with one instance per concrete type; a missing entry fails the test.

- [ ] **Step 3: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.exception.YFinanceExceptionTest'`
Expected: FAIL to compile (`YFGranularityMismatchException`, the 7-arg constructor and `TransientStatus` missing).

- [ ] **Step 4: Implement the tree above**

The `isRetryable()` overrides in `YFMissingDataException` (`:35-39`), `YFSkippedException` (`:34-38`) and `YFClassMismatchException` (`:32-36`) are deleted (the `final` one in `YFDataException` forbids them); `YFAuthException` gains its own `isRetryable()` → `false` (the base method is abstract now). `TransientErrorRetryInterceptor` reads `TransientStatus.isTransient` instead of its private `isTransient`. `YFinanceException`'s constructors become package-private. Rewrite each class Javadoc for its new place (no "so existing handlers keep working"). Callers compile unchanged except `Ticker.as`'s `YFClassMismatchException` call (already `Class<I extends Instrument>`).

- [ ] **Step 5: Run the build**

Run: `./gradlew build && ./gradlew compileIntegrationTestJava`
Expected: `BUILD SUCCESSFUL` twice. (`LiveYahooIntegrationTest`'s `Errors` assertions are wrong from here until Task 9; they compile.)

- [ ] **Step 6: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/exception \
  src/main/java/io/github/dimazigel/yfinance/internal/http/TransientStatus.java \
  src/main/java/io/github/dimazigel/yfinance/internal/http/TransientErrorRetryInterceptor.java README.md \
  src/main/java/io/github/dimazigel/yfinance/Tickers.java \
  src/test/java/io/github/dimazigel/yfinance/exception/YFinanceExceptionTest.java \
  src/test/java/io/github/dimazigel/yfinance/batch/BatchTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/batch/FanOutTest.java \
  src/test/java/io/github/dimazigel/yfinance/TickersTest.java src/test/java/io/github/dimazigel/yfinance/YFinanceTest.java
git commit -m "Errors: seal the exception tree, disjoint by cause; isRetryable() per type" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 6: A 5xx whose backoff cannot fit the budget returns that 5xx (D7)

**Files:**
- Modify: `M/internal/http/TransientErrorRetryInterceptor.java:14-21, 53-104`
- Test: `T/internal/http/TransientErrorRetryInterceptorTest.java:133-160`, `T/internal/http/YahooFeignTest.java`

**Interfaces:**
- Consumes: `CallBudget.fits(Chain, long, long, Duration)`, `CallBudget.checkNotCanceled(Chain)`, `TransientStatus.isTransient(int)` (Task 5).
- Produces: no new API. The `"retry wait … exceeds"` `InterruptedIOException` no longer exists.

- [ ] **Step 1: Write the failing tests**

```java
// TransientErrorRetryInterceptorTest: replaces failsFastWhenTheBackoffExceedsTheRemainingCallTimeout
@Test void returnsTheServerErrorWhenTheBackoffCannotFitTheCallTimeout() throws Exception {
    // 503 with Retry-After: 5 and body "busy"; client = new OkHttpClient.Builder().addInterceptor(new TransientErrorRetryInterceptor(
    //         new RetryConfig(3, Duration.ofMillis(100), Duration.ofSeconds(10)), sleeps::add)).callTimeout(Duration.ofSeconds(1)).build();
    // open(OkHttpClient) is a new helper beside call(OkHttpClient) that returns the response unclosed
    try (var log = LogCapture.of(TransientErrorRetryInterceptor.class); Response r = open(client)) {
        assertThat(r.code()).isEqualTo(503);
        assertThat(r.body().string()).isEqualTo("busy");
        assertThat(sleeps).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(1);
        assertThat(log.messages(Level.WARN)).singleElement().asString().startsWith("Giving up on /");
    }
}
// backoffSleepsInSlicesAndStopsWhenTheCallIsCanceled stays: "Canceled" still throws mid-sleep.

// YahooFeignTest
@Test void a5xxWhoseBackoffCannotFitIsAnHttpExceptionWithThatStatus() {
    // the same 503 (Retry-After: 5), client and 1 s callTimeout as above, passed to api(client)
    assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true)).isExactlyInstanceOf(YFHttpException.class)
            .satisfies(e -> { assertThat(((YFHttpException) e).status()).isEqualTo(503);
                              assertThat(((YFHttpException) e).isRetryable()).isTrue(); });
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.http.TransientErrorRetryInterceptorTest' --tests 'io.github.dimazigel.yfinance.internal.http.YahooFeignTest'`
Expected: FAIL with `InterruptedIOException: retry wait of 5000 ms exceeds the remaining call timeout`.

- [ ] **Step 3: Implement**

In `intercept`, compute `delay`, then check `CallBudget.fits(chain, enteredNanos, nanoTime.getAsLong(), delay)` **before** `waited = waited.plus(delay)`, the DEBUG retry line and `response.close()`. When it does not fit, log the same WARN "Giving up" line with the time actually waited (one private `giveUp(Response, int attempt, Duration waited)` used by both exits) and return the open response; only a delay that fits is added to `waited`. The slice loop keeps only `CallBudget.checkNotCanceled` between slices; its budget re-check (`:92-94`) goes.

- [ ] **Step 4: Run the build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/internal/http/TransientErrorRetryInterceptor.java \
  src/test/java/io/github/dimazigel/yfinance/internal/http/TransientErrorRetryInterceptorTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/http/YahooFeignTest.java
git commit -m "HTTP: a 5xx whose backoff cannot fit the call timeout surfaces as that 5xx" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 7: The error decoder keeps Yahoo's envelope key, code and description (D8)

**Files:**
- Modify: `M/internal/http/YahooErrorDecoder.java:18-23, 32-78`
- Test: `T/internal/http/YahooFeignTest.java:139-157`

**Interfaces:**
- Consumes: the 7-argument `YFHttpException` constructor (Task 5).
- Produces: every `YFHttpException` from the decoder carries `yahooEnvelope()` (the first top-level key whose `error` has a non-blank `code` or `description`), `yahooCode()` and `yahooDescription()`; an HTML or non-JSON body leaves all three empty. Messages unchanged: `Yahoo Finance returned HTTP <s> for <path>: <description | HTML error page (N bytes) | raw text>`.

- [ ] **Step 1: Write the failing tests**

```java
@Test void anEnvelopeExposesItsKeyCodeAndDescription() {
    // 404 {"chart":{"result":null,"error":{"code":"Not Found","description":"No data found, symbol may be delisted"}}}
    assertThatThrownBy(...).isInstanceOfSatisfying(YFHttpException.class, e -> {
        assertThat(e.yahooEnvelope()).contains("chart");
        assertThat(e.yahooCode()).contains("Not Found");
        assertThat(e.yahooDescription()).contains("No data found, symbol may be delisted");
        assertThat(e).hasMessage("Yahoo Finance returned HTTP 404 for /probe/AAPL: No data found, symbol may be delisted");
    });
}
@Test void aDescriptionIsKeptWhenTheCodeIsAbsent() {
    // 404 {"quoteSummary":{"result":null,"error":{"description":"Quote not found for symbol: XYZ"}}}
    // → yahooEnvelope "quoteSummary", yahooCode empty, yahooDescription "Quote not found for symbol: XYZ"
}
@Test void theScreenerMissIsRecordedUnderFinance() {
    // 404 with Fixtures.load("screener/predefined_unknown.json") → yahooEnvelope "finance", yahooCode "Not Found"
}
@Test void anHtmlErrorPageLeavesEnvelopeCodeAndDescriptionEmpty() { /* all three empty; message keeps "HTML error page (N bytes)" */ }
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.http.YahooFeignTest'`
Expected: FAIL, `yahooEnvelope()` empty.

- [ ] **Step 3: Implement**

One body read, as today; replace `yahooErrorDescription` with a private `record EnvelopeError(@Nullable String envelope, @Nullable String code, @Nullable String description)` extracted from the first top-level property whose `error.code` or `error.description` is non-blank. `Retry-After` handling is untouched.

- [ ] **Step 4: Run the build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/internal/http/YahooErrorDecoder.java \
  src/test/java/io/github/dimazigel/yfinance/internal/http/YahooFeignTest.java
git commit -m "HTTP: keep Yahoo's envelope key, error code and description on YFHttpException" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 8: The 30m path stops re-wrapping errors (D3)

Moved ahead of D9 (spec order lists it under History): the not-found skip of Task 9 must reach the caller of a 30m history unwrapped, and today's `catch (YFDataException)` would re-wrap it.

**Files:**
- Modify: `M/internal/service/HistoryService.java:45-51`, `M/enums/Interval.java:9`
- Test: `T/internal/service/HistoryServiceTest.java:296-306`

**Interfaces:**
- Consumes: nothing new.
- Produces: `HistoryService.getHistory` lets every exception of the 15m fetch propagate unchanged.

- [ ] **Step 1: Rewrite the failing test**

```java
@Test void thirtyMinuteErrorPropagatesUnchanged() {   // was thirtyMinuteErrorExplainsFetchedInterval
    // same 200 envelope as today ("15m data not available for startTime=1 and endTime=2.")
    assertThatThrownBy(() -> service.getHistory(AAPL, HistoryQuery.of(Interval.THIRTY_MINUTES).range(Range.ONE_DAY).build()))
            .isExactlyInstanceOf(YFDataException.class)
            .hasMessage("Yahoo error for AAPL: 15m data not available for startTime=1 and endTime=2.")
            .hasNoCause();
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.service.HistoryServiceTest.thirtyMinuteErrorPropagatesUnchanged'`
Expected: FAIL, message ends with `" (30m resampled from 15m)"`.

- [ ] **Step 3: Implement**

Delete the `try`/`catch` at `:46-51`. Give `Interval.THIRTY_MINUTES` Javadoc: Yahoo serves no 30m bars, so the library fetches 15m and resamples; errors and limits are those of 15m.

- [ ] **Step 4: Run the build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/internal/service/HistoryService.java \
  src/main/java/io/github/dimazigel/yfinance/enums/Interval.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/HistoryServiceTest.java
git commit -m "History: let 30m errors propagate with their own type, status and retryability" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 9: Chart and options not-found is `Skipped(NO_DATA)` (D9, part 1)

**Files:**
- Modify: `M/batch/SkipReason.java:3-15`
- Create: `M/internal/dto/YahooErrorCodes.java`, `M/internal/mapper/NotFound.java`
- Modify: `M/internal/service/HistoryService.java:61-79`, `M/internal/mapper/ChartMapper.java:45-57`, `M/internal/service/OptionsService.java:23-38`, `M/internal/mapper/OptionsMapper.java:31-44`
- Modify: `M/YFinance.java:381`, `M/Ticker.java:133, 138` (the `options` Javadoc names `YFSkippedException(NO_DATA)` / `Skipped` for a symbol Yahoo has no data for)
- Modify: `T/testsupport/YahooDispatcher.java:145-159` (options for `UNKNOWN` serve `Captures.options("options-unknown")`; every other symbol keeps today's routing, so `YFinanceTest:213`'s EURUSD=X stays `Ok(empty)`)
- Modify: `IT/LiveYahooIntegrationTest.java:943-958`
- Test: `T/internal/service/HistoryServiceTest.java`, `T/internal/service/OptionsServiceTest.java`, `T/YFinanceTest.java:222-248`, `T/TickersTest.java:139-159, 205-213`

**Interfaces:**
- Consumes: `YFHttpException.yahooEnvelope()/yahooCode()/yahooDescription()` (Task 7), `YFSkippedException(Symbol, SkipReason, String, @Nullable Throwable)` (Task 5), `Captures` (Task 1), the dispatcher's `UNKNOWN` → C5 route (Task 2).
- Produces:
  - `SkipReason.NO_DATA`, Javadoc: "Yahoo answered that it has no data for this symbol on this endpoint: unknown, delisted, or never traded. Not worth retrying."
  - `public final class YahooErrorCodes` (internal/dto): `NOT_FOUND` (= C5's code, expected `"Not Found"`), envelope keys `CHART = "chart"`, `OPTION_CHAIN = "optionChain"`, `QUOTE_SUMMARY = "quoteSummary"`, and `public static boolean notFoundUnder(YFHttpException e, String envelope)` = `e.status() == 404 && e.yahooEnvelope().equals(Optional.of(envelope)) && e.yahooCode().equals(Optional.of(NOT_FOUND))` (both accessors are `Optional<String>`; comparing a `String` to them is always false and fails Error Prone's `EqualsIncompatibleType` under `-Werror`).
  - `public final class NotFound` (internal/mapper): `public static YFSkippedException skipped(Symbol symbol, String yahooDescription, @Nullable Throwable cause)` → `new YFSkippedException(symbol, NO_DATA, yahooDescription, cause)`.

- [ ] **Step 1: Write the failing tests**

```java
// HistoryServiceTest; new constant ONE_MONTH_DAILY = HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).build()
@Test void unknownSymbolIsSkippedWithYahoosDescription() {            // C5 at its recorded status
    server.enqueue(Captures.chart("unknown").response());
    assertThatThrownBy(() -> service.getHistory(Symbol.of("NO_SUCH_SYMBOL_XYZ"), ONE_MONTH_DAILY))
            .isInstanceOfSatisfying(YFSkippedException.class, e -> {
                assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA);
                assertThat(e.field()).isEqualTo(C5_DESCRIPTION);       // literal from the capture
                assertThat(e).hasCauseInstanceOf(YFHttpException.class);
                assertThat(e.isRetryable()).isFalse(); });
}
@Test void theSameEnvelopeAt2xxIsSkippedWithoutCause() { /* C5 body at 200 → YFSkippedException(NO_DATA), no cause */ }
@Test void thirtyMinuteUnknownSymbolIsSkippedUnwrapped() { /* 30m query, C5 → YFSkippedException(NO_DATA) */ }
@Test void otherChartEnvelopeErrorsStayDataOrHttpErrors() {
    // C6 at 200 → YFDataException "Yahoo error for AAPL: <C6 description>"; C6 at its recorded non-2xx → YFHttpException with yahooCode
}
@Test void notFoundElsewhereStaysAnHttpException() {
    // each → isExactlyInstanceOf(YFHttpException.class) with the status sent:
    // an HTML 404; Fixtures.load("screener/predefined_unknown.json") at 404 (finance envelope);
    // Captures.chart("misroute").response() (C15, its recorded status); a chart-envelope "Not Found" at 400
}
@Test void aDelistedSymbolIsSkippedLikeAnUnknownOne() { /* only if C7 matched C5: delisted-ride → NO_DATA */ }

// OptionsServiceTest (C8 shapes per the Task 1 table; under (c) the unknown-symbol tests expect Optional.empty() / Ok(empty)
// and are named …HasNoChain)
@Test void unknownUnderlyingIsSkipped() {                               // C8 at its recorded status
    server.enqueue(Captures.options("options-unknown").response());
    assertThatThrownBy(() -> service.getOptionChain(Symbol.of("NO_SUCH_SYMBOL_XYZ")))
            .isInstanceOfSatisfying(YFSkippedException.class, e -> assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA));
}
@ParameterizedTest @ValueSource(ints = {404, 200})
void theOptionsNotFoundEnvelopeIsSkippedAtEitherStatus(int status) {
    // the optionChain "Not Found" envelope (C8's body under (a), else inline) → YFSkippedException(NO_DATA):
    // 404 exercises the OptionsService catch, 200 the OptionsMapper check
}
@Test void notFoundElsewhereOnOptionsStaysAnHttpException() {
    // an HTML 404 and Fixtures.load("screener/predefined_unknown.json") at 404 → isExactlyInstanceOf(YFHttpException.class), status 404
}
// emptyExpirationDatesYieldNoChain stays green: a present result without expirationDates is Optional.empty().

// YFinanceTest
@Test void optionsOfAnUnknownSymbolIsSkipped() {                            // §8 item 12, batch options
    var batch = yf.options(symbols("AAPL", YahooDispatcher.UNKNOWN));
    assertThat(batch.values()).singleElement().satisfies(c -> assertThat(c).isPresent());
    assertThat(batch.failed()).isEmpty();
    assertThat(batch.skipped()).singleElement().satisfies(s -> assertThat(s.reason()).isEqualTo(SkipReason.NO_DATA));
}

// YFinanceTest.historiesPreserveInputOrderAndIsolateFailures, YFinanceTest.historiesWithQueryUsesAnExplicitWindowAndPreservesOrder,
// TickersTest.historiesKeepOrderAndIsolateFailures, TickersTest.historiesWithQueryUsesAnExplicitWindowAndKeepsOrder:
assertThat(batch.failed()).isEmpty();
assertThat(batch.skipped()).singleElement().satisfies(s -> {
    assertThat(s.symbol()).isEqualTo(Symbol.of(YahooDispatcher.UNKNOWN));
    assertThat(s.reason()).isEqualTo(SkipReason.NO_DATA); });
// TickersTest.fanOutLogsASummary…: INFO "Fetched 2 symbols: 1 ok, 1 skipped, 0 failed in \\d+ ms";
// DEBUG line starts with UNKNOWN + " skipped: NO_DATA ("
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.service.HistoryServiceTest' --tests 'io.github.dimazigel.yfinance.internal.service.OptionsServiceTest' --tests 'io.github.dimazigel.yfinance.YFinanceTest' --tests 'io.github.dimazigel.yfinance.TickersTest'`
Expected: FAIL to compile (`NO_DATA` missing), then FAIL with `YFHttpException` where a skip is expected.

- [ ] **Step 3: Implement**

- `HistoryService.fetch`: wrap `api.chart(...)`; `catch (YFHttpException e)`: `notFoundUnder(e, CHART)` → `throw NotFound.skipped(symbol, e.yahooDescription().orElse(NOT_FOUND), e)`, else rethrow.
- `ChartMapper.toPriceHistory`: before `MapperSupport.firstResult` (`:50`), a `chart.error()` whose `code` is `NOT_FOUND` → `throw NotFound.skipped(requested, <description or code>, null)`. `firstResult` stays generic.
- `OptionsService.getOptionChain`: the same catch with `OPTION_CHAIN`. `OptionsMapper.toOptionChain`: the same envelope check before `firstResult`; and, only when C8 was shape (b), a `result` null or empty → `NotFound.skipped(requested, "Yahoo returned no option chain", null)`.
- `YahooDispatcher.options`: `UNKNOWN` → `Captures.options("options-unknown").response()`.
- `LiveYahooIntegrationTest.Errors`: `unknownSymbolSurfacesYahooReasonNotTheEnvelope` expects `YFSkippedException` with `reason()` `NO_DATA`; `unsupportedIntervalRangeComboSurfacesYahooReason` expects C6's type (Task 1 table).

- [ ] **Step 4: Run the build**

Run: `./gradlew build && ./gradlew compileIntegrationTestJava`
Expected: `BUILD SUCCESSFUL` twice; JaCoCo branch floor holds (one test per status × envelope × endpoint branch above).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/batch/SkipReason.java \
  src/main/java/io/github/dimazigel/yfinance/YFinance.java src/main/java/io/github/dimazigel/yfinance/Ticker.java \
  src/test/java/io/github/dimazigel/yfinance/testsupport/YahooDispatcher.java \
  src/main/java/io/github/dimazigel/yfinance/internal/dto/YahooErrorCodes.java \
  src/main/java/io/github/dimazigel/yfinance/internal/mapper/NotFound.java \
  src/main/java/io/github/dimazigel/yfinance/internal/service/HistoryService.java \
  src/main/java/io/github/dimazigel/yfinance/internal/mapper/ChartMapper.java \
  src/main/java/io/github/dimazigel/yfinance/internal/service/OptionsService.java \
  src/main/java/io/github/dimazigel/yfinance/internal/mapper/OptionsMapper.java \
  src/integrationTest/java/io/github/dimazigel/yfinance/LiveYahooIntegrationTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/HistoryServiceTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/OptionsServiceTest.java \
  src/test/java/io/github/dimazigel/yfinance/YFinanceTest.java src/test/java/io/github/dimazigel/yfinance/TickersTest.java
git commit -m "Errors: a chart or options symbol Yahoo has no data for is Skipped(NO_DATA)" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 10: quoteSummary 404s by envelope; industry 404 keeps its cause (D9, part 2)

**Files:**
- Modify: `M/internal/http/RawQuoteClient.java:67-82`, `M/internal/service/DomainService.java:49-53`, `M/batch/SkipReason.java:5` (the `UNKNOWN_SYMBOL` Javadoc no longer says "404 on quoteSummary" without qualification)
- Modify: `T/testsupport/YahooDispatcher.java:126-135` (the no-fixture branch serves `Captures.quoteSummary("qs-unknown")`)
- Test: `T/internal/http/RawQuoteClientTest.java:84-97`, `T/internal/service/DetailServiceTest.java`, `T/internal/service/InstrumentServiceTest.java`, `T/internal/service/DomainServiceTest.java:191-203`

**Interfaces:**
- Consumes: `YahooErrorCodes.notFoundUnder(YFHttpException, String)`, `QUOTE_SUMMARY` (Task 9); `YFMissingDataException(String, String, String, @Nullable Throwable)` (Task 5).
- Produces: `RawQuoteClient.modules` returns `Optional.empty()` only for C9's recogniser (envelope rule if C9 was shape (a), description prefix `Quote not found for symbol` on a 404 if (b)) or a 2xx with `result` null or empty; any other 404 throws `YFHttpException`.

- [ ] **Step 1: Write the failing tests**

```java
// RawQuoteClientTest (splits modulesIsEmptyForUnknownSymbolAndPropagatesOtherErrors)
@Test void theQuoteSummaryNotFoundCaptureIsNoResult() {
    server.enqueue(Captures.quoteSummary("qs-unknown").response());
    assertThat(client.modules(Symbol.of("NO_SUCH_SYMBOL_XYZ"), List.of("price"))).isEmpty();
}
@Test void anyOther404IsAnHttpException() {
    // an HTML 404, a "{}" 404 and the finance-envelope 404 each → YFHttpException with status 404
}
// DetailServiceTest
@Test void aMisrouted404IsFailedNotSkipped() { /* HTML 404 → Outcome.Failed holding YFHttpException(404) */ }
// InstrumentServiceTest
@Test void aFallbackThatMeetsABare404FailsThatSymbol() { /* v7 row short of a field, quoteSummary HTML 404 → Failed */ }
// DomainServiceTest.anIndustryYahooDoesNotKnowIsMissingData adds
assertThat(e).hasCauseInstanceOf(YFHttpException.class);
assertThat(((YFHttpException) e.getCause()).status()).isEqualTo(404);
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.http.RawQuoteClientTest' --tests 'io.github.dimazigel.yfinance.internal.service.DetailServiceTest' --tests 'io.github.dimazigel.yfinance.internal.service.InstrumentServiceTest' --tests 'io.github.dimazigel.yfinance.internal.service.DomainServiceTest'`
Expected: FAIL; a bare 404 returns `Optional.empty()`, the industry exception has no cause.

- [ ] **Step 3: Implement** the recogniser chosen in Task 1 in `RawQuoteClient.modules` (Javadoc `:67-71` rewritten), and `new YFMissingDataException("industry", normalized, "Yahoo has no industry \"" + normalized + "\"", e)` in `DomainService`.

- [ ] **Step 4: Run the build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/internal/http/RawQuoteClient.java \
  src/main/java/io/github/dimazigel/yfinance/internal/service/DomainService.java \
  src/main/java/io/github/dimazigel/yfinance/batch/SkipReason.java \
  src/test/java/io/github/dimazigel/yfinance/testsupport/YahooDispatcher.java \
  src/test/java/io/github/dimazigel/yfinance/internal/http/RawQuoteClientTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/DetailServiceTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/InstrumentServiceTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/DomainServiceTest.java
git commit -m "Errors: only quoteSummary's own not-found answer means no result; a bare 404 fails" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 11: `Range.MAX` is sent as an explicit period (D1)

**Files:**
- Modify: `M/internal/service/HistoryService.java:20-38, 61-79`
- Modify: `IT/LiveYahooIntegrationTest.java:286-300` (History)
- Test: `T/internal/service/HistoryServiceTest.java`, `T/TickerTest.java:285-287`

**Interfaces:**
- Consumes: `HistoryService(ChartApi api, Clock clock)`; the C4 and C14 captures.
- Produces (package-private, read by Task 12 and the tests):
  - `static final Instant EARLIEST = Instant.ofEpochSecond(-2_208_988_800L)` (1900-01-01T00:00:00Z).
  - `static final Map<Interval, Duration> MAX_LOOKBACK` (unmodifiable `EnumMap`): `ONE_MINUTE` 7 d; `TWO_MINUTES`, `FIVE_MINUTES`, `FIFTEEN_MINUTES`, `THIRTY_MINUTES`, `NINETY_MINUTES` 59 d; `SIXTY_MINUTES`, `ONE_HOUR` 729 d (or C4's corrected values, Task 1 table).
  - For `range == MAX`: `range` sent as `null`, `period1` = `EARLIEST` for `1d`/`5d`/`1wk`/`1mo`/`3mo`, else `clock.instant() − MAX_LOOKBACK.get(fetched)`; `period2` = `clock.instant()`. `HistoryQuery.range()` still reports `MAX`.

- [ ] **Step 1: Write the failing tests** (`NOW = Instant.parse("2026-11-30T12:00:00Z")`; new helper `HttpUrl sent(HistoryQuery query)` enqueues the capture whose granularity matches the fetched interval (C2 for 1d, `aapl-max-<wire>` for coarse, `cap-<wire>-at` for intraday, `cap-15m-at` for 30m, so the tests stay green once Task 12's check is on), calls `getHistory(AAPL, query)` on `new HistoryService(Fixtures.api(server, ChartApi.class), Clock.fixed(NOW, ZoneOffset.UTC))` and returns `server.takeRequest().getRequestUrl()`)

```java
@ParameterizedTest @EnumSource(names = {"ONE_DAY", "FIVE_DAYS", "ONE_WEEK", "ONE_MONTH", "THREE_MONTHS"})
void maxSendsAPeriodFrom1900ForDailyAndCoarser(Interval interval) {          // enqueue the matching C2/C14 capture
    var url = sent(HistoryQuery.range(Range.MAX, interval));
    assertThat(url.queryParameter("range")).isNull();
    assertThat(url.queryParameter("period1")).isEqualTo("-2208988800");
    assertThat(url.queryParameter("period2")).isEqualTo(String.valueOf(NOW.getEpochSecond()));
}
@ParameterizedTest @CsvSource({"ONE_MINUTE,7", "TWO_MINUTES,59", "FIVE_MINUTES,59", "FIFTEEN_MINUTES,59",
        "NINETY_MINUTES,59", "SIXTY_MINUTES,729", "ONE_HOUR,729"})
void maxSendsTheLookbackCapForIntraday(Interval interval, long days) {        // enqueue cap-<wire>-at
    assertThat(sent(HistoryQuery.range(Range.MAX, interval)).queryParameter("period1"))
            .isEqualTo(String.valueOf(NOW.minus(Duration.ofDays(days)).getEpochSecond()));
}
@Test void thirtyMinuteMaxFetches15mWithThe15mCap() { /* interval=15m, period1 = NOW − 59 d */ }
// TickerTest.historyOverloadsAndDividendsAndSplits: dividends() reaches the wire as
assertThat(url.queryParameter("range")).isNull();
assertThat(url.queryParameter("period1")).isEqualTo("-2208988800");
```
`sendsRangeIntervalAndEventParams` stays: non-MAX ranges are unchanged.

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.service.HistoryServiceTest' --tests 'io.github.dimazigel.yfinance.TickerTest'`
Expected: FAIL, `range=max` sent and `period1` absent.

- [ ] **Step 3: Implement** `EARLIEST` and `MAX_LOOKBACK` first, then add (it references them, so it is not in Step 1's red run)

```java
@Test void everyIntradayIntervalHasALookbackCap() {
    assertThat(HistoryService.MAX_LOOKBACK).containsOnlyKeys(ONE_MINUTE, TWO_MINUTES, FIVE_MINUTES, FIFTEEN_MINUTES,
            THIRTY_MINUTES, SIXTY_MINUTES, NINETY_MINUTES, ONE_HOUR);
    assertThat(HistoryService.MAX_LOOKBACK.get(THIRTY_MINUTES)).isEqualTo(HistoryService.MAX_LOOKBACK.get(FIFTEEN_MINUTES));
}
```
then the resolution in `fetch` with the fetched interval (15m on the 30m path). Live suite: `adjustedHistoryMatchesAutoAdjustSemantics` adds "median gap between consecutive bars ≤ 4 days" (a test assertion, not library logic); add `maxIntradayAnswersAtEachCapGroup` asserting non-empty bars for `Range.MAX` at `ONE_MINUTE`, `FIFTEEN_MINUTES` and `ONE_HOUR`.

- [ ] **Step 4: Run the build**

Run: `./gradlew build && ./gradlew compileIntegrationTestJava`
Expected: `BUILD SUCCESSFUL` twice.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/internal/service/HistoryService.java \
  src/integrationTest/java/io/github/dimazigel/yfinance/LiveYahooIntegrationTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/HistoryServiceTest.java \
  src/test/java/io/github/dimazigel/yfinance/TickerTest.java
git commit -m "History: send Range.MAX as period1/period2 so Yahoo serves the requested bars" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 12: The served granularity is checked (D2)

**Files:**
- Modify: `M/internal/service/HistoryService.java` (after Task 11), `M/market/HistoryMetadata.java:13-29`
- Modify: `docs/superpowers/specs/2026-09-26-typed-instrument-model-appendix.md:359, 374`
- Test: `T/internal/service/HistoryServiceTest.java`, `T/TickersTest.java`

**Interfaces:**
- Consumes: `YFGranularityMismatchException(Symbol, Interval, Interval, Interval)` (Task 5); `YahooDispatcher.COARSE` (Task 2); captures C1, C4, C10, C11, C13, C14.
- Produces: `static boolean sameGranularity(Interval fetched, Interval served)` (package-private): equal, or `{SIXTY_MINUTES, ONE_HOUR}`, or an alias the C13/C14 captures forced. `getHistory` throws `YFGranularityMismatchException(symbol, requested, fetched, served)`, `symbol` the requested one (not the capture's `meta.symbol`), when a non-empty history's `dataGranularity` is present and not `sameGranularity`; on the 30m path a passing history reports `dataGranularity` `Optional.of(THIRTY_MINUTES)` (absent stays absent).

- [ ] **Step 1: Write the failing tests**

```java
@Test void aCoarseAnswerToADailyRequestThrows() {                              // C1
    server.enqueue(Captures.chart("max-range-1d").response());
    assertThatThrownBy(() -> service.getHistory(AAPL, HistoryQuery.range(Range.MAX, Interval.ONE_DAY)))
            .isInstanceOfSatisfying(YFGranularityMismatchException.class, e -> {
                assertThat(e.requested()).isEqualTo(Interval.ONE_DAY);
                assertThat(e.fetched()).isEqualTo(Interval.ONE_DAY);
                assertThat(e.served()).isEqualTo(C1_SERVED);                 // ONE_WEEK or ONE_MONTH, from the capture
                assertThat(e).hasMessage("Yahoo served " + C1_SERVED.wireValue() + " bars for AAPL, requested 1d");
                assertThat(e.isRetryable()).isFalse(); });
}
@Test void anExplicitPeriodDailyQueryServedCoarseBarsAlsoThrows() { /* Review Focus 1: C1 body, .period(start, end) query → same exception */ }
@Test void sixtyMinutesAndOneHourAreTheSameGranularity() { /* aapl-5d-60m to a 1h request and aapl-5d-1h to a 60m request both pass */ }
@ParameterizedTest @ValueSource(strings = {"5d", "1wk", "1mo", "3mo"})
void coarseIntervalsPassOnTheirCapturedLabels(String wire) { /* aapl-2y-<wire> with range 2y and aapl-max-<wire> with MAX both pass */ }
@Test void absentOrUnknownGranularityPasses() { /* inline fullMeta(...) without dataGranularity, and with "7m" */ }
@Test void anEmptyWindowSkipsTheCheck() { /* aapl-weekend-1d → empty bars, no exception */ }
@Test void thirtyMinutePathChecksAgainst15mAndReports30m() {                   // cap-15m-at answering the 15m fetch
    assertThat(history.metadata().dataGranularity()).contains(Interval.THIRTY_MINUTES);
}
@Test void thirtyMinuteMismatchNamesRequestedFetchedAndServed() {            // aapl-5d-60m answering the 15m fetch
    // C10_60M_SERVED: the interval aapl-5d-60m reports (SIXTY_MINUTES, or ONE_HOUR if Yahoo labels it 1h), from the Task 1 table
    assertThatThrownBy(...).hasMessage("Yahoo served " + C10_60M_SERVED.wireValue() + " bars for AAPL, requested 30m (fetched as 15m)");
}
// TickersTest
@Test void aGranularityMismatchInABatchIsFailedNotSkipped() {                  // Review Focus 2
    var batch = yf.tickers("AAPL", YahooDispatcher.COARSE).histories(Range.MAX, Interval.ONE_DAY);
    assertThat(batch.skipped()).isEmpty();
    assertThat(batch.values()).hasSize(1);
    assertThat(batch.failed()).singleElement().satisfies(f -> {
        assertThat(f.error()).isInstanceOf(YFGranularityMismatchException.class);
        assertThat(f.isRetryable()).isFalse(); });
}
```
`metadataCarriesGranularityRangesAndTradingPeriods` keeps `contains(Interval.ONE_DAY)` on C2.

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.service.HistoryServiceTest' --tests 'io.github.dimazigel.yfinance.TickersTest'`
Expected: FAIL; coarse bars are returned, 30m metadata reports 15m.

- [ ] **Step 3: Implement** the check after `ChartMapper.toPriceHistory`, with the requested interval passed down to `fetch`. `HistoryMetadata`'s `dataGranularity` Javadoc and appendix `:359`, `:374` become D2's text: "the interval of the returned bars. The library verifies it equals the interval fetched and throws `YFGranularityMismatchException` otherwise. Absent when Yahoo omits it or names an interval this version does not know."

- [ ] **Step 4: Run the build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL` (`AppendixConformanceTest` does not cover the chart section; check the appendix edit by reading it).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/internal/service/HistoryService.java \
  src/main/java/io/github/dimazigel/yfinance/market/HistoryMetadata.java \
  docs/superpowers/specs/2026-09-26-typed-instrument-model-appendix.md \
  src/test/java/io/github/dimazigel/yfinance/internal/service/HistoryServiceTest.java \
  src/test/java/io/github/dimazigel/yfinance/TickersTest.java
git commit -m "History: reject a history whose served granularity differs from the one fetched" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 13: Counts decode as `BigDecimal` and map exactly (D18)

**Files:**
- Modify: `M/internal/dto/chart/ChartResponse.java:58`, `M/internal/dto/options/OptionChainResponse.java:36-37`
- Modify: `M/internal/mapper/MapperSupport.java` (add `count`), `M/internal/mapper/ChartMapper.java:167-204`, `M/internal/mapper/OptionsMapper.java:58-65, 75-127`
- Modify: `M/market/PriceBar.java:20`, `M/market/OptionContract.java:21-22`, `docs/superpowers/specs/2026-09-26-typed-instrument-model-appendix.md:336-337, 355`
- Create: `T/internal/mapper/ChartMapperTest.java`, `T/internal/mapper/OptionsMapperTest.java`
- Test: `T/internal/mapper/MapperSupportTest.java`, `T/internal/service/HistoryServiceTest.java`

**Interfaces:**
- Consumes: `YahooJsonMapper.create()`, `LogCapture.of(Class)`.
- Produces: `static @Nullable Long count(@Nullable BigDecimal value)` in `MapperSupport`: `longValueExact()`, `null` when absent, fractional, outside `long` or negative; `1.0` → `1`. Public types stay `Optional<Long>`.

- [ ] **Step 1: Write the failing tests**

```java
// ChartMapperTest: six bars with complete OHLC, decoded with YahooJsonMapper.create() into ChartResponse
@Test void volumeIsKeptOnlyAsAWholeNonNegativeLong() {
    // "volume":[1.0, 1.5, 9.3e18, -1, null, {"raw": 7}]
    try (var log = LogCapture.of(ChartMapper.class)) {
        assertThat(ChartMapper.toPriceHistory(response, AAPL).bars()).extracting(PriceBar::volume)
                .containsExactly(Optional.of(1L), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(7L));
        assertThat(log.messages(Level.DEBUG)).containsExactly("Dropped volume of 3 of 6 bars: not a whole number in range");
    }   // null is absent, not dropped: four empties, three counted drops
}
// OptionsMapperTest
@Test void aBadCountEmptiesTheFieldButKeepsTheContract() {                     // Review Focus 3
    // two complete contracts: {volume 1.5, openInterest -3} and {volume 10, openInterest {"raw": 4}}
    assertThat(chain.calls()).hasSize(2);
    assertThat(chain.calls().get(0).volume()).isEmpty();
    assertThat(chain.calls().get(0).openInterest()).isEmpty();
    assertThat(chain.calls().get(1).volume()).contains(10L);
    assertThat(chain.calls().get(1).openInterest()).contains(4L);
    assertThat(log.messages(Level.DEBUG)).containsExactly("Dropped 2 volume or open-interest values of 2 contracts: not a whole number in range");
}
// HistoryServiceTest
@Test void aNonNumericVolumeFailsTheResponseAsMalformed() {                   // "volume":["N/A"]
    assertThatThrownBy(...).isExactlyInstanceOf(YFDataException.class)
            .hasMessage("Yahoo Finance returned malformed JSON for /v8/finance/chart/AAPL");
}
```

- [ ] **Step 2: Run them to verify they fail, and record how**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.internal.mapper.ChartMapperTest' --tests 'io.github.dimazigel.yfinance.internal.mapper.OptionsMapperTest' --tests 'io.github.dimazigel.yfinance.internal.service.HistoryServiceTest.aNonNumericVolumeFailsTheResponseAsMalformed'`
Expected: the two mapper tests FAIL in one of two ways on Jackson 3.2.4 with the `Long` DTO: truncation (`Optional[1]` at index 1) or a decode failure (`JacksonException` on `1.5` or `9.3e18`). Whether `aNonNumericVolumeFailsTheResponseAsMalformed` passes on the `Long` DTO depends on what 3.2.4's `JsonNode.asLong()` does with `"N/A"` (no 3.2.x jar was available to check); record that result too. Write both into the commit body: the defect is pinned, not assumed. All three must pass after Step 3.

- [ ] **Step 3: Implement**

First add, with `MapperSupport.count` (so Step 2's run compiled without it):

```java
// MapperSupportTest
@Test void countIsExactOrNull() {
    assertThat(MapperSupport.count(new BigDecimal("1.0"))).isEqualTo(1L);
    assertThat(MapperSupport.count(BigDecimal.valueOf(Long.MAX_VALUE))).isEqualTo(Long.MAX_VALUE);
    assertThat(MapperSupport.count(BigDecimal.valueOf(Long.MAX_VALUE).add(BigDecimal.ONE))).isNull();
    assertThat(MapperSupport.count(new BigDecimal("1.5"))).isNull();
    assertThat(MapperSupport.count(new BigDecimal("-1"))).isNull();
    assertThat(MapperSupport.count(null)).isNull();
}
```

DTOs: `@Nullable List<@Nullable BigDecimal> volume`; `@Nullable BigDecimal volume`, `@Nullable BigDecimal openInterest`. `ChartMapper.mapBars` counts drops (a present value whose `count` is `null`) and logs one DEBUG line with key-values `dropped`, `total`, like the OHLC line. `OptionsMapper`: `MappedContracts` gains `droppedCounts`; `mapContracts` sums per side, `toOptionChain` sums both sides and logs one DEBUG line next to the contract-drop line. Javadoc of `PriceBar.volume`, `OptionContract.openInterest`/`volume` and appendix rows `:336-337`, `:355` gain: "absent when Yahoo reported none or a value that is not a whole non-negative number".

- [ ] **Step 4: Run the build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/internal/dto/chart/ChartResponse.java \
  src/main/java/io/github/dimazigel/yfinance/internal/dto/options/OptionChainResponse.java \
  src/main/java/io/github/dimazigel/yfinance/internal/mapper/MapperSupport.java \
  src/main/java/io/github/dimazigel/yfinance/internal/mapper/ChartMapper.java \
  src/main/java/io/github/dimazigel/yfinance/internal/mapper/OptionsMapper.java \
  src/main/java/io/github/dimazigel/yfinance/market/PriceBar.java \
  src/main/java/io/github/dimazigel/yfinance/market/OptionContract.java \
  docs/superpowers/specs/2026-09-26-typed-instrument-model-appendix.md \
  src/test/java/io/github/dimazigel/yfinance/internal/mapper/ChartMapperTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/mapper/OptionsMapperTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/mapper/MapperSupportTest.java \
  src/test/java/io/github/dimazigel/yfinance/internal/service/HistoryServiceTest.java
git commit -m "Market: drop a volume or open interest that is not a whole non-negative long" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 14: Jackson annotations become a public dependency (D12)

**Files:**
- Modify: `gradle/libs.versions.toml:31-33`, `build.gradle.kts:152-166`, `src/main/java/module-info.java:14`
- Test: `T/http/DependencyHygieneTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: catalog entry `jackson-annotations = { module = "com.fasterxml.jackson.core:jackson-annotations" }` (no version: the Jackson BOM manages it); `api(platform(libs.jackson.bom))`, `api(libs.jackson.annotations)`, databind and Feign stay `implementation`; `requires transitive com.fasterxml.jackson.annotation;`.

- [ ] **Step 1: Write the guard test**

```java
@Test void theOnlyJacksonPackageExportedTypesReferenceIsAnnotations() throws Exception {
    // every annotation on an exported public type, its public members, parameters and record components:
    // a type under com.fasterxml.jackson. or tools.jackson. must be in com.fasterxml.jackson.annotation
    assertThat(jacksonAnnotationPackages(exportedClasses())).allMatch("com.fasterxml.jackson.annotation"::equals);
}
```
It passes now (no annotations yet); it guards Tasks 15–16.

- [ ] **Step 2: Verify the dependency is not yet exposed**

Run: `./gradlew generatePomFileForMavenJavaPublication && grep -A3 'jackson-annotations' build/publications/mavenJava/pom-default.xml`
Expected: no match (consumers do not get it at compile scope today).

- [ ] **Step 3: Implement** the catalog, Gradle and `module-info` changes.

- [ ] **Step 4: Verify**

Run: `./gradlew generatePomFileForMavenJavaPublication && grep -A3 'jackson-annotations' build/publications/mavenJava/pom-default.xml && ./gradlew build`
Expected: `jackson-annotations` listed with `<scope>compile</scope>`; the version resolves from `tools.jackson:jackson-bom:3.2.4` (`./gradlew dependencies --configuration runtimeClasspath | grep jackson-annotations`); `BUILD SUCCESSFUL`. If the BOM does not manage it, stop and ask the owner (the spec pins no version).

- [ ] **Step 5: Commit**

```bash
git add gradle/libs.versions.toml build.gradle.kts src/main/java/module-info.java \
  src/test/java/io/github/dimazigel/yfinance/http/DependencyHygieneTest.java
git commit -m "Build: jackson-annotations is an api dependency and a requires transitive module" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 15: Polymorphic `Instrument` and `Outcome`; plain-string value objects (D13, D14, D16)

**Files:**
- Modify: `M/instrument/Instrument.java:6-23`, `M/instrument/Fund.java`, `M/instrument/Quoted.java`, `M/instrument/IntradayTraded.java`, `M/instrument/QuoteCurrency.java:27-30`
- Modify: `M/batch/Outcome.java:11-113`
- Modify: `M/valueobject/Symbol.java:12-30`, `M/valueobject/Isin.java:13-45`
- Create: `T/InstrumentJsonTest.java` (root package: `YFinance.fromApis` is package-private there, and `testsupport.Instruments` builds only equities)
- Test: `T/valueobject/SymbolTest.java`, `T/valueobject/IsinTest.java`, `T/instrument/ValueTypesTest.java`, `T/batch/BatchTest.java`

**Interfaces:**
- Consumes: Task 14's dependency; `YFinance.fromApis(Fixtures.apis(server))` over `YahooDispatcher`, with `yf.instruments(symbols("AAPL", "SPY", "VFIAX", "^GSPC", "BTC-USD", "EURUSD=X", "ES=F", "BAC-PL"))` as the one instrument per class (as `YFinanceTest:73`; BAC-PL is the `Unclassified`, `TickerTest:100`).
- Produces:
  - `Instrument`: `@JsonTypeInfo(use = Id.NAME, include = As.EXISTING_PROPERTY, property = "assetClass")`, `@JsonSubTypes` naming the 8 records `EQUITY`, `ETF`, `MUTUAL_FUND`, `INDEX`, `CRYPTO`, `FX`, `FUTURE`, `UNCLASSIFIED`; `assetClass()` gets `@JsonProperty(value = "assetClass", access = READ_ONLY)`. `Fund`, `Quoted`, `IntradayTraded` get the same `@JsonTypeInfo` and their own subset (D13 primary). No `requireTypeIdForSubtypes`; `FundDetail` unannotated.
  - `Outcome`: `enum Status { OK, SKIPPED, FAILED }`, `Status status()` (a constant per record), `@JsonTypeInfo(use = NAME, include = EXISTING_PROPERTY, property = "status")`, `@JsonSubTypes` `OK`/`SKIPPED`/`FAILED`; `status()` and `Failed.isRetryable()` (`value = "retryable"`) are `READ_ONLY`.
  - `QuoteCurrency.isPence()`: `@JsonProperty(access = READ_ONLY)` (written as `pence`).
  - `Symbol`, `Isin`: `@JsonValue` on `value()`, `@JsonCreator(mode = DELEGATING)` on `of(String)`.

- [ ] **Step 1: Write the failing tests** (`DEFAULT = JsonMapper.builder().build()`, `STRICT` = the same with `DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES` enabled)

```java
// SymbolTest / IsinTest (Review Focus 4)
@Test void jsonReadRevalidates() {
    assertThat(DEFAULT.writeValueAsString(Symbol.of("brk-b"))).isEqualTo("\"BRK-B\"");
    assertThat(STRICT.readValue("\" aapl \"", Symbol.class)).isEqualTo(Symbol.of("AAPL"));
    assertThatThrownBy(() -> STRICT.readValue("\"  \"", Symbol.class)).isInstanceOf(JacksonException.class);
    // IsinTest: "US0378331005" round-trips as a plain string; "US0378331006" (bad check digit) throws
}
// ValueTypesTest
@Test void quoteCurrencyWritesPenceAndReadsBackOnAStrictMapper() {
    String json = DEFAULT.writeValueAsString(QuoteCurrency.of("GBp"));
    assertThat(json).contains("\"pence\":true");
    assertThat(STRICT.readValue(json, QuoteCurrency.class)).isEqualTo(QuoteCurrency.of("GBp"));
}
// InstrumentJsonTest
@Test void everyInstrumentClassRoundTripsAsInstrument() { /* one fixture instrument per class, both mappers, equals */ }
@Test void subtypeNamesAreABijectionWithAssetClassAndPermits() {
    // names of Instrument's @JsonSubTypes == {AssetClass.values() names}; their classes == Instrument.class.getPermittedSubclasses()
}
@Test void tierInterfaceListsRoundTrip() {                                      // D13's riskiest interaction
    // List<Quoted>, List<Fund>, List<IntradayTraded> of fixture instruments via TypeReference, both mappers, equals
}
// BatchTest
@Test void okAndSkippedOutcomesRoundTripWithTheirStatus() {
    // Batch<Instrument> of an Ok(Equity) and a Skipped(NO_DATA) via new TypeReference<Batch<Instrument>>() {}, both mappers, equals;
    // the JSON carries "status":"OK" and "assetClass":"EQUITY" inside Ok.value
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.InstrumentJsonTest' --tests 'io.github.dimazigel.yfinance.instrument.*' --tests 'io.github.dimazigel.yfinance.valueobject.*' --tests 'io.github.dimazigel.yfinance.batch.BatchTest'`
Expected: FAIL (abstract-type and unknown-property `pence`/`retryable` errors; `Symbol` written as an object).

- [ ] **Step 3: Implement** the annotations above, after adding `Outcome.Status`/`status()` and with them `BatchTest.statusIsAConstantPerVariant` (OK, SKIPPED, FAILED; it references `Status`, so it is not in Step 2's red run).

- [ ] **Step 4: Run them, then decide the D13 branch**

Run: the Step 2 command, then `./gradlew build`.
Expected: PASS. If only `tierInterfaceListsRoundTrip` fails on 3.2.4, take D13's fallback: remove the annotations from the three tier interfaces, delete that test, and record "D13 fallback taken" for Tasks 17 and 18 (README, covered set, §8 item 17 wording).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/instrument src/main/java/io/github/dimazigel/yfinance/batch/Outcome.java \
  src/main/java/io/github/dimazigel/yfinance/valueobject \
  src/test/java/io/github/dimazigel/yfinance/InstrumentJsonTest.java \
  src/test/java/io/github/dimazigel/yfinance/instrument src/test/java/io/github/dimazigel/yfinance/valueobject \
  src/test/java/io/github/dimazigel/yfinance/batch/BatchTest.java
git commit -m "JSON: Instrument and Outcome carry their discriminators; Symbol and Isin are plain strings" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 16: Exceptions serialize through the public `YFError` record (D15)

**Files:**
- Create: `M/exception/YFError.java`
- Modify: `M/exception/YFinanceException.java` (`toError`, `fromError`), `YFTransportException.java`, `YFSkippedException.java`, `YFClassMismatchException.java`, `YFGranularityMismatchException.java` (package-private verbatim constructors)
- Create: `T/exception/YFErrorTest.java`
- Test: `T/batch/BatchTest.java`

**Interfaces:**
- Consumes: the D4 tree (Task 5), Task 15's `Outcome` annotations.
- Produces:
  - `public record YFError(Kind kind, String message, boolean retryable, Optional<Http> http, Optional<String> path, Optional<Duration> retryAfter, Optional<Missing> missing, Optional<Skip> skip, Optional<ClassMismatch> mismatch, Optional<Granularity> granularity)` with `public enum Kind { TRANSPORT, RATE_LIMIT, AUTH, HTTP, DATA, MISSING_DATA, SKIPPED, CLASS_MISMATCH, GRANULARITY_MISMATCH }`, `public record Http(int status, String path, Optional<String> yahooEnvelope, Optional<String> yahooCode, Optional<String> yahooDescription)`, `public record Missing(String field, String subject)`, `public record Skip(Symbol symbol, SkipReason reason, String detail)`, `public record ClassMismatch(Symbol symbol, AssetClass actual, String requested)`, `public record Granularity(Symbol symbol, Interval requested, Interval fetched, Interval served)`, and `public YFinanceException toException()`. The compact constructor rejects (`IllegalArgumentException`) a cluster of another kind and a missing own cluster (`path`, `retryAfter` optional for their kinds).
  - `YFinanceException`: `@JsonValue public final YFError toError()` (an exhaustive `switch` over `this`) and `@JsonCreator(mode = DELEGATING) public static YFinanceException fromError(YFError error)` → `error.toException()`.
  - Package-private constructors taking the stored message verbatim: `YFTransportException(String message, @Nullable String path)`, `YFSkippedException(String message, Symbol, SkipReason, String detail)`, `YFClassMismatchException(String message, Symbol, AssetClass, Class<? extends Instrument>)`, `YFGranularityMismatchException(String message, Symbol, Interval, Interval, Interval)`. The other kinds' public constructors already take the message. Spec deviation, listed in the commit body and corrected in the spec by Task 18: D4 gives `YFTransportException` a package-private constructor with a `@Nullable` cause, but the JSON form has no cause to pass, and a `@Nullable IOException` parameter would duplicate the public constructor's signature, so the verbatim constructor takes none.
  - `ClassMismatch.requested` resolves only against `Instrument` and its permitted records by simple name; anything else is rejected, never `Class.forName`.

- [ ] **Step 1: Write the failing tests**

```java
// YFErrorTest
@ParameterizedTest @MethodSource("oneOfEveryConcreteType")                    // 9 samples, hand-built
void everyKindRoundTripsAsYFinanceException(YFinanceException original) {
    for (JsonMapper m : List.of(DEFAULT, STRICT)) {
        YFinanceException back = m.readValue(m.writeValueAsString(original), YFinanceException.class);
        assertThat(back).isExactlyInstanceOf(original.getClass()).hasMessage(original.getMessage());
        assertThat(back.isRetryable()).isEqualTo(original.isRetryable());
        assertThat(back.toError()).isEqualTo(original.toError());            // every typed accessor, piecewise
    }
}
@Test void theJsonHasNoStackTraceCauseOrSuppressed() { /* written string contains none of "stackTrace", "cause", "suppressed" */ }
@Test void aClusterOfAnotherKindIsRejected() { /* new YFError(HTTP, ..., skip present) → IllegalArgumentException; same JSON read → JacksonException */ }
@Test void aMissingOwnClusterIsRejected() { /* kind SKIPPED without skip */ }
@Test void anUnknownRequestedClassNameIsRejected() { /* CLASS_MISMATCH with requested "String" */ }
@Test void transportPathAndRateLimitRetryAfterAreOptional() { /* both absent read back */ }
// BatchTest
@Test void aFailedOutcomeWritesRetryableAndReadsBackPiecewise() {
    // Batch<Instrument> with Failed(YFHttpException 503 with envelope/code/description): JSON has "status":"FAILED", "retryable":true,
    // "kind":"HTTP"; read back on both mappers; compare class, message, isRetryable() and every accessor
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.exception.YFErrorTest' --tests 'io.github.dimazigel.yfinance.batch.BatchTest'`
Expected: FAIL to compile (`YFError` missing).

- [ ] **Step 3: Implement** as above; document in `YFinanceException`'s Javadoc that `readValue(json, YFHttpException.class)` is unsupported (read `YFinanceException`, or a `YFError` and call `toException()`).

- [ ] **Step 4: Run the build**

Run: `./gradlew build && ./gradlew compileIntegrationTestJava`
Expected: `BUILD SUCCESSFUL` twice; `DependencyHygieneTest` stays green.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dimazigel/yfinance/exception \
  src/test/java/io/github/dimazigel/yfinance/exception/YFErrorTest.java \
  src/test/java/io/github/dimazigel/yfinance/batch/BatchTest.java
git commit -m "JSON: exceptions serialize as YFError and read back as the exact type" -m "<why; then - bullets of the changes, including the YFTransportException constructor deviation from D4>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 17: The JSON guarantee: reflective round-trip test and module-path smoke (D17)

**Files:**
- Create: `T/PublicModelJsonRoundTripTest.java` (root package, for `YFinance.fromApis`)
- Modify: `src/moduleTest/java/io/github/dimazigel/yfinance/moduletest/ModulePathSmoke.java:36-66`, `src/moduleTest/java/module-info.java:2-5`
- Modify (only if the smoke test needs it): `src/main/java/module-info.java:37-46`

**Interfaces:**
- Consumes: `YFinance.fromApis(YahooApis)`, `Fixtures.apis(MockWebServer)`, `YahooDispatcher`, every annotation from Tasks 15–16.
- Produces: the covered type set (D17) and its exclusion list, each with a reason: `http.*` configuration records and `InMemoryCookieJar`; `screener.ScreenQuery`, `ScreenOptions`, `ScreenField` and its two enums (inputs); `market.HistoryQuery` (an input); `logging.*`; `detail.FundDetail` as a declared polymorphic type; `market.PriceBarResampler` (not a record); `YFinance`, `Ticker`, `Tickers` (the facade, returned by `create`, `ticker`, `tickers`, `withConcurrency`; not results).
- Walk rules (D17 is silent on them; Task 18 adds them to the spec): a type variable resolves to its bound (`instruments(…, Class<I>)`'s `I extends Instrument` → `Instrument`); an unbounded one (`Tickers.fetch`'s `T`, caller-chosen) is skipped. A type with a `@JsonValue` method is replaced by that method's return type, in the type walk and in the reached-sample walk alike: `YFinanceException` → `YFError` (D15), `Symbol`/`Isin` → `String`. So the sealed exception classes never enter the covered set, and the `@JsonTypeInfo` check never meets them.

- [ ] **Step 1: Write the failing test** (§9 JSON items 1–7)

```java
@Test void coveredTypesAreDiscoveredFromTheFacade() {
    // walk generic return types of public methods of YFinance, Ticker, Tickers through record components,
    // Optional, List, Map (enum, String, LocalDate keys), Batch/Outcome type arguments and sealed permits; minus EXCLUDED
    assertThat(covered()).contains(Equity.class, PriceHistory.class, YFError.class)
            .doesNotContain(HistoryQuery.class, YFinanceException.class, Ticker.class);
}
@Test void everyCoveredTypeIsReachedByASample() { assertThat(reachedRecordClasses(samples())).isEqualTo(coveredRecordClasses()); }
@TestFactory Stream<DynamicTest> everyResultRoundTripsOnDefaultAndStrictMappers() {
    // samples(): instruments, listings, the four detail kinds, histories (incl. VFIAX for CapitalGain), both statements
    // batch forms, options, shares, valuation, news, search, lookup, sector, industry, the three screens, plus synthetic
    // Skipped and Failed outcomes for every exception kind (transport, rate limit, auth, granularity mismatch by hand)
    // each: TypeReference of its declared type; equals, or piecewise where a Failed is inside
}
@Test void sealedTypesCarryTypeInfoCoveringTheirPermits() {
    // every sealed type in the covered set (after the @JsonValue rule) has @JsonTypeInfo and @JsonSubTypes ⊇ getPermittedSubclasses();
    // tier interfaces exempt only under D13's fallback
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew test --tests 'io.github.dimazigel.yfinance.PublicModelJsonRoundTripTest'`
Expected: FAIL first on whatever the earlier tasks missed (a sealed type without `@JsonTypeInfo`, a record unreachable by a sample); fix the model or add the sample, never widen `EXCLUDED` without a spec reason.

- [ ] **Step 3: Add the module-path round trip**

`ModulePathSmoke` builds a consumer `JsonMapper` and round-trips `yf.instruments(...)` as `Batch<Instrument>` and a `Batch` holding a `Failed`, comparing as in Step 1 and calling `require(...)`. `src/moduleTest/java/module-info.java` gains `requires tools.jackson.databind;`.

- [ ] **Step 4: Run the smoke test and decide the D17 branch**

Run: `./gradlew moduleSmokeTest`
Expected: `module path smoke: OK`. If it fails with `InaccessibleObjectException` on a model package, add `opens <package> to tools.jackson.databind;` for each covered package in `src/main/java/module-info.java` and record "qualified opens needed" for Task 18; otherwise add nothing and record "no opens".

- [ ] **Step 5: Run the build and commit**

```bash
./gradlew spotlessApply && ./gradlew build
git add src/test/java/io/github/dimazigel/yfinance/PublicModelJsonRoundTripTest.java \
  src/moduleTest/java/io/github/dimazigel/yfinance/moduletest/ModulePathSmoke.java \
  src/moduleTest/java/module-info.java src/main/java/module-info.java
git commit -m "JSON: every facade result round-trips through a consumer JsonMapper, on the module path too" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 18: Documentation and `CHANGELOG.md` (D20, §8)

**Files:**
- Modify: `README.md:118-124, 187-188, 273-277, 322-326, 356-360, 377-381`, a new "Serialization" section after "Nullability" (`:496`), a link to `CHANGELOG.md` near "Building, testing, consuming" (`:591`)
- Modify: `AGENTS.md:22, 30, 31, 34, 40, 45, 58, 60, 62, 66` (`:31`, the `RawQuoteClient.modules` "404 or 200, not distinguished" sentence, is not in D20's list but is stale after Task 10)
- Modify: `docs/superpowers/specs/2026-09-26-feign-jackson3-design.md:15` (one-line pointer: D3 and §5 are superseded by `2026-11-30-yfinance-2-0-fixes-design.md`)
- Modify: `docs/superpowers/specs/2026-11-30-yfinance-2-0-fixes-design.md` (where the build deviated; Step 2)
- Create: `CHANGELOG.md`

**Interfaces:**
- Consumes: the Task 1 decision table, the D13 branch (Task 15), the D17 branch (Task 17), the Task 13 red-test result.
- Produces: the migration reference the PR body and the release link to.

- [ ] **Step 1: Write the stale-text check (fails now)**

Run: `rg -n 'status(\(\))? >= 500|cause is an .IOException|30m resampled from 15m|requires transitive. only|a 404 or a 200|no consumers yet|maps I/O failures to .YFDataException|plain .InterruptedIOException\("retry wait|TransientCrumbFailure|one chart' README.md AGENTS.md`
Expected: matches in `AGENTS.md:22, 30, 31, 40, 60, 62, 66` (the README table rows matched on the base are gone since Task 5).

- [ ] **Step 2: Edit the docs**

- README: `Failed` row of the `Outcome` table (`:122`): transport, 429, 5xx (500/502/503/504) retryable; HTTP 4xx, auth, unusable data not. `:187-188`: unknown symbol is `YFSkippedException` / `Skipped` (`NO_DATA` for history and options). `:275-276` and `:324-326`: D2/D3 (granularity verified; 30m errors are 15m's). `:358` screener 400 and `:379` industry: the new types and the cause. Serialization: the guarantee and its two mappers, the `TypeReference` note, the exception form (`YFError`, no stack trace, read as `YFinanceException`), the D13 and D17 outcomes, Jackson 2 unsupported but expected to work with the jdk8 and jsr310 modules.
- AGENTS.md: `:22` scopes (`api` adds jackson-annotations; `requires transitive` adds `com.fasterxml.jackson.annotation`); `:30` error mapping (transport, envelope key/code/description); `:31` `modules` empty only for quoteSummary's own not-found answer (Task 10); `:34` batch (`Skipped(NO_DATA)`, `Failed.isRetryable()`); `:40` the 5xx budget (D7); `:45` crumb transient types (D10); `:58` the drop list gains volume and open interest; `:60` the chart captures (`fixtures/chart/<case>.<status>.json`, `Captures`, `CaptureChartFixtures`, `CAPTURE_ONLY`) replacing "one chart"; `:62` the D4 tree and the D5 rule; `:66` becomes: "breaking changes are allowed, ship in the next major version, and are listed in `CHANGELOG.md`".
- The 2.0 spec, so design and code agree: D4's `YFTransportException` sentence (the verbatim constructor takes no cause, Task 16); §9 Errors cites `YFinanceTest.java:222-248` and the batch `options(...)` test (Task 9); §9 JSON item 5 and D17 gain the facade exclusions, the type-variable rule and the `@JsonValue` rule (Task 17); D19 says only the new C8/C9 captures record status (Task 1); C4's over-cap answer is evidence only.
- `CHANGELOG.md`: `# Changelog`, `## 2.0.0` with §8's 19 items under Exceptions / History / Other behaviour / JSON and modules (item 12's options clause per C8; item 17's tier-interface clause per D13), then `### Migrating from 1.x`: catch `YFinanceException` (or `YFHttpException` explicitly) where `catch (YFDataException)` caught HTTP errors; branch on `isRetryable()`, not on the cause; handle `SkipReason.NO_DATA` in exhaustive switches; expect daily bars from `Range.MAX` and a `YFGranularityMismatchException` instead of silently coarse bars; read `Batch<X>` JSON with a `TypeReference`.

- [ ] **Step 3: Verify**

Run: the Step 1 `rg` (expected: no output), then `./gradlew build`
Expected: `BUILD SUCCESSFUL` (`YFinanceExceptionTest` re-reads the README table; `AppendixConformanceTest` stays green).

- [ ] **Step 4: Commit**

```bash
git add README.md AGENTS.md CHANGELOG.md docs/superpowers/specs/2026-09-26-feign-jackson3-design.md \
  docs/superpowers/specs/2026-11-30-yfinance-2-0-fixes-design.md
git commit -m "Docs: 2.0.0 changelog and migration guide; README and AGENTS.md follow the new contract" -m "<why; then - bullets of the changes>" -m "Verified: ./gradlew build green; <other gates this task ran>"
```

---

## Task 19: Final gates, PR and release (owner-gated)

**Files:** none changed, except `CHANGELOG.md` on the 2.0.1 branch of Step 6 and the plan's archive move in Step 7.

**Interfaces:**
- Consumes: the whole branch.
- Produces: a PR into `main` and, on the owner's word, release `v2.0.0` (or `v2.0.1`).

- [ ] **Step 1: Full local gates**

Run: `./gradlew clean build && ./gradlew compileIntegrationTestJava && ./gradlew moduleSmokeTest`
Expected: `BUILD SUCCESSFUL` three times; `module path smoke: OK (io.github.dimazigel.yfinance)`.

- [ ] **Step 2 (owner): Live suite once, after the captures are committed**

Run: `./gradlew integrationTest --rerun` (`--rerun`: an earlier skipped run of the same inputs would otherwise be UP-TO-DATE)
Expected: green, including the median-gap assertion, the intraday MAX tests and the new `Errors` types. A failure is reported to the owner with the failing test and Yahoo's answer; fixtures are not edited to match.

- [ ] **Step 3 (owner's word): Push and open the PR**

Run: `git push -u origin yfinance-2-0-fixes`, then `gh pr create --base main --title "yfinance-java 2.0.0: history, error model, JSON round trip, volume"` with a body listing §8's 19 breaking changes, the Task 1 decision table, the D13/D17 outcomes and the Task 13 red-test result. Print the PR URL bare on its own line.

- [ ] **Step 4: Merge only on the owner's word**, with a merge commit (`gh pr merge --merge`), never squash or rebase.

- [ ] **Step 5 (owner): Pre-check the registry**

Run the HEAD request `.github/scripts/check-published.sh` makes (`:15-30`) for `…/yfinance-java/2.0.0/yfinance-java-2.0.0.pom` with a `read:packages` token.
Expected: 404. Then Actions → Release on `main` with `bump: major` (latest tag `v1.0.1` → `2.0.0`, tag `v2.0.0`).

- [ ] **Step 6 (owner): 2.0.1 instead, only on a 200 or a refused upload**

First merge into `main` a PR renaming `## 2.0.0` to `## 2.0.1` in `CHANGELOG.md` with the sentence "2.0.0 was published and withdrawn on 2026-10-02 and cannot be reused; 2.0.1 is the first 2.x release." (the tag is cut from `main`'s HEAD and is immutable). Then run Release with `version: 2.0.1` (`release.yml:22, 58-59`), and add the same sentence to the GitHub release text after the workflow creates it.

- [ ] **Step 7: After merge, archive this plan**

Move `docs/superpowers/plans/2026-11-30-yfinance-2-0-fixes.md` to `docs/superpowers/archive/plans/` (spec §10) in a follow-up commit, on the owner's word like any change to `main`.

---

## Traceability

| Spec item | Task |
|---|---|
| D1 MAX as period, `EARLIEST`, `MAX_LOOKBACK`, 30m cap | 11 (caps settled by C4 in 1) |
| D2 granularity check, aliases, 30m metadata, Javadoc/appendix `:359, :374` | 12 (aliases from C13/C14 in 1; stop rule C1 in 1) |
| D3 30m no re-wrap, `THIRTY_MINUTES` Javadoc | 8 |
| D4 sealed tree, constructors, `yahooEnvelope()`, cause constructors, `requested()` type, `serialVersionUID` | 5 (transport type 3; envelope values 7) |
| D5 `isRetryable()` per type, `TransientStatus`, README-reading test | 5 |
| D6 every IOException wrap → `YFTransportException` | 3 (crumb site 4) |
| D7 5xx over budget returns the 5xx | 6 |
| D8 envelope key, code, description | 7 |
| D9 not-found per endpoint, `NO_DATA`, `NotFound`, `YahooErrorCodes` | 9 (chart, options, batch `options` via the dispatcher's `UNKNOWN` route), 10 (quoteSummary, industry) |
| D10 `TransientCrumbFailure` removed | 4 |
| D11 foreign wraps stay `YFDataException` | 5 (pinned in `FanOutTest`, `TickersTest`) |
| D12 jackson-annotations `api`, `requires transitive`, hygiene assertion | 14 |
| D13 `Instrument` and tier interfaces polymorphic, fallback | 15 |
| D14 `Outcome.Status`, `status()`, `retryable` | 15 |
| D15 `YFError`, `toError`/`fromError` | 16 |
| D16 `QuoteCurrency.pence`, `Symbol`/`Isin` as strings | 15 |
| D17 scope, round-trip test, module-path smoke, `opens` | 17 |
| D18 counts as `BigDecimal`, `count`, DEBUG lines, Javadoc/appendix `:336-337, :355` | 13 |
| D19 `CaptureChartFixtures`, status recording, dispatcher, old fixture deleted | 1, 2 (AGENTS `:60` in 18) |
| D20 README, AGENTS.md, appendix, feign-jackson3 pointer | 18 (error table 5; appendix 12, 13) |
| C1–C15 | 1 (C1 → 12; C2 → 2; C3 evidence only; C4 → 11, over-cap answer evidence only; C5/C7/C15 → 9; C6 → 9; C8 → 9; C9 → 10; C10, C11, C13, C14 → 12; C12 → 17) |
| §8 items 1–9 (exceptions) | 1, 2, 4, 8: 5; 3, 6, 9: 3; 5: 6; 7: 5 and 7; all listed in `CHANGELOG.md` by 18 |
| §8 items 10–14 (history) | 10: 11; 11: 12; 12–13: 9; 14: 8, 12 |
| §8 items 15–16 | 15: 10; 16: 13 |
| §8 items 17–19 (JSON, modules) | 17: 15, 16; 18: 15; 19: 14 |
| §9 History bullets | 11, 12, 8; `TickerTest` period1 11 |
| §9 Errors bullets | `YFinanceExceptionTest` 5; `YahooFeignTest` 3, 6, 7; `TransientErrorRetryInterceptorTest` 6; `FanOutTest` 3; `CrumbStoreTest` 4; not-found 9, 10; `DomainServiceTest`, `RawQuoteClientTest` 10; `TickersTest`/`YFinanceTest` 9 |
| §9 JSON items 1–7 | 17 (annotations and tier lists first in 15; exception kinds in 16) |
| §9 Smoke | 17 |
| §9 Volume (values, red test, `"N/A"`) | 13 |
| §9 Live (spacing, `Errors`, intraday MAX) | 11, 9 |
| §9 Gates | every task; 19 |
| §10 order, branch, PR | 0, 19 (D3 moved ahead of D9, Task 8) |
| Spec corrections where the build deviates (D4 transport constructor, D17 walk rules, D19 status recording, §9 citations) | 18 |
| §11 release, 2.0.1 fallback | 19 |
