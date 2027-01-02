# yfinance-java 4.1.0 Implementation Plan

**Goal:** the six calls of the design, additive, in one pull request. Executed natively in one session.

**Spec:** `docs/superpowers/specs/2027-01-02-yfinance-4-1-calendars-design.md`

## Global constraints

AGENTS.md applies: fixture-first, no `@Nullable` in the public model, drop and log at DEBUG, heavy
commands one at a time.

## Review focus

- More than 10,000 matching rows: every row once, no endless loop when all share one instant.
- Yahoo ignores the filter: an exception, not foreign rows.
- A failed chunk of symbols: only its symbols fail.
- An upcoming date with surprise 0: no surprise.
- `getAllData` ignored by Yahoo (one bucket for many dates): an exception, not a partial chain.

## Tasks

- [x] 1. Fixtures: `CaptureCalendarFixtures`, `options_all_*`, `screener/custom_etf`, `screener/fields_etf`.
- [x] 2. Whole option chains: `OptionsMapper.toOptionChains`, `OptionsService.getAllOptionChains`, facade.
- [x] 3. ETF screener: `EtfScreenField` mirrors the catalogue (`ScreenFieldsTest`), `screenEtfs`, drift test.
- [x] 4. Calendars: `CalendarApi`, `CalendarRequest`, `CalendarMapper`, `CalendarService`, model, facade.
- [x] 5. Module exports and smoke test, JSON round trip, live tests, README, AGENTS.md, CHANGELOG.
- [x] 6. Full build, live suite, fault injection, independent review, pull request.
