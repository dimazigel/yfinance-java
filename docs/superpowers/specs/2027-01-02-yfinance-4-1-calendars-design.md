# yfinance-java 4.1.0: earnings dates, calendars, whole option chains, ETF screener

Approved 2027-01-02. Additive only: no existing signature or record changes.

## Why

The consumer (`ztrade`) can only guess announcement dates by watching `nextEarnings` roll over, and
reads up to three option expirations per company with one request each.

## Approaches

1. **Typed methods per calendar (picked).** Yahoo silently ignores a filter on a field it does not
   know and answers the whole table (705,785 rows), so filters must come from code we control.
2. A general query object over `/v1/finance/visualization`, as Python's `CalendarQuery`: flexible,
   but every typo is a wrong answer without an error.
3. Scraping the calendar pages: needs HTML parsing, and gives nothing the JSON lacks.

## API

| Call | Result | Requests |
|---|---|---|
| `ticker.earningsDates()` | `List<EarningsEvent>`, oldest first, next announcement last | 1 |
| `yf.earningsDates(symbols, from, to)` | `Batch<List<EarningsEvent>>`, `Instant` `[from, to)` | 1 per 200 symbols and 250 events |
| `yf.earningsCalendar(from, to)` | `List<EarningsEvent>` of every company | 1 per 250 events |
| `yf.splitCalendar(from, to)` | `List<SplitEvent>`, `LocalDate` `[from, to)` | 1 per 250 splits |
| `ticker.allOptions()`, `yf.allOptions(symbols)` | `List<OptionChain>`, one per expiration | 1 per symbol |
| `yf.screenEtfs(query[, options])` | `ScreenResult` | 1 |

New exported package `calendar` (`EarningsEvent`, `SplitEvent`), enum `enums.EarningsTiming`, enum
`screener.EtfScreenField`.

## Wire facts (probed 2027-01-01 and 2027-01-02)

- `POST query1/v1/finance/visualization`, entities `sp_earnings` and `splits`. The `earnings` entity
  Python uses stopped in mid-2025. The answer is `columns[]` plus `rows[][]`.
- A page is at most 250 rows (1,000 is a 400). Paging stops 10,000 rows deep: offset 10,000 and 20,000
  answer the page at 9,750 again. Deeper reads continue from the last row's time.
- An `OR` of 250 symbols works, of 500 is a 400 "Too many operators". A nested `AND` is a 500.
- A plain date bound means midnight in New York, so bounds are sent as instants.
- `ERA` rows are reports (always with an actual EPS in 4,752 rows but one); `EAD` rows are
  announced or expected dates. An `EAD` row can stay beside the `ERA` row of the same fiscal period
  (10 of 5,092); the report wins.
- `epssurprisepct` is a percent. It is 0 on rows without an actual, and on rows whose estimate and
  actual differ (19 of 4,751); both are placeholders.
- Timing: `TAS` exact time, `BMO`, `AMC`, and `TNS` (no time known; the hour is a placeholder).
- 343 of 4,750 reports are stamped midnight UTC and 47 midnight New York, all called exact: dates without a
  time, mapped to `UNKNOWN` (found in review).
- `intradaymarketcap` is in pence for London and has no currency beside it, so it is not offered (found in
  review); `instruments(...)` has it with its currency.
- Splits are stamped at midnight New York. Ratios are whole numbers: 0 or equal sides mean the real
  ratio was lost, so the ratio is empty and the event kept.
- `getAllData=true` gives every expiration in `expirationDates` order (six optionable symbols up to
  `^SPX`: 52 expirations, 6 MB, 3.4 s), the first bucket equal to the plain answer.
- ETF rows: 2 of the 250 largest US funds lack a required field, but 185 of 250 German and 192 of
  250 British ones do (no `ytdReturn`), and come as `Unclassified`, as any screen's short rows.

## Safety

An answer holding a row that was not asked for (another symbol, a time outside the range) means the
filter was ignored: `YFDataException`, never a wrong list and never a read of the whole table.

## Left out

IPO calendar (249 of 250 rows without a price range), economic calendar (released events mostly
vanish, no forecasts). Price targets on upgrades and pre-market prices change records: 5.0.0.
