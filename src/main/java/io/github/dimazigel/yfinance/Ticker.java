package io.github.dimazigel.yfinance;

import io.github.dimazigel.yfinance.calendar.EarningsEvent;
import io.github.dimazigel.yfinance.detail.CryptoDetail;
import io.github.dimazigel.yfinance.detail.EquityDetail;
import io.github.dimazigel.yfinance.detail.EtfDetail;
import io.github.dimazigel.yfinance.detail.MutualFundDetail;
import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.NewsTab;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.exception.YFClassMismatchException;
import io.github.dimazigel.yfinance.fundamentals.AnalystRating;
import io.github.dimazigel.yfinance.fundamentals.FinancialStatement;
import io.github.dimazigel.yfinance.fundamentals.SharesOutstanding;
import io.github.dimazigel.yfinance.fundamentals.ValuationMeasures;
import io.github.dimazigel.yfinance.instrument.Crypto;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.instrument.MutualFund;
import io.github.dimazigel.yfinance.market.Dividend;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.OptionChain;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.market.Split;
import io.github.dimazigel.yfinance.news.NewsItem;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A handle to a single instrument: every call returns a value or throws. Batch work goes through
 * {@link Tickers} or the {@code YFinance} batch methods, which never throw per symbol.
 */
public final class Ticker {

    /** {@link #news()}'s item count; Python yfinance's {@code get_news} default. */
    private static final int DEFAULT_NEWS_COUNT = 10;

    private final YFinance yf;
    private final Symbol symbol;

    Ticker(YFinance yf, Symbol symbol) {
        this.yf = yf;
        this.symbol = Objects.requireNonNull(symbol, "symbol");
    }

    public Symbol symbol() {
        return symbol;
    }

    /**
     * The instrument at snapshot depth, typed by asset class; {@code switch} over the sealed
     * {@link Instrument} to get at class-specific fields, or use {@link #as(Class)}.
     *
     * @throws io.github.dimazigel.yfinance.exception.YFSkippedException when Yahoo does not know
     *     the symbol ({@code reason() == UNKNOWN_SYMBOL}) or quotes it without a field every instrument has
     *     ({@code INCOMPLETE})
     */
    public Instrument instrument() {
        return yf.instruments.instrument(symbol);
    }

    /**
     * {@link #instrument()} as {@code type}, e.g. {@code ticker.as(Equity.class)}: the proof token
     * that {@link #detail(Equity)} and {@link #statements} take.
     *
     * @throws YFClassMismatchException when the instrument is another class (a downgraded
     *     instrument reports {@link io.github.dimazigel.yfinance.instrument.AssetClass#UNCLASSIFIED})
     */
    public <I extends Instrument> I as(Class<I> type) {
        Instrument instrument = instrument();
        if (type.isInstance(instrument)) {
            return type.cast(instrument);
        }
        throw new YFClassMismatchException(symbol, instrument.assetClass(), type);
    }

    /**
     * Equity detail (profile, statistics, financial health, analyst view, ownership). Sugar for
     * {@link YFinance#detail(Equity)} that also checks the proof belongs to this ticker.
     *
     * @throws IllegalArgumentException if {@code equity} is for a different symbol
     * @throws io.github.dimazigel.yfinance.exception.YFSkippedException when quoteSummary no longer
     *     knows the symbol ({@code UNKNOWN_SYMBOL}) or lacks a guaranteed module ({@code MODULE_ABSENT})
     */
    public EquityDetail detail(Equity equity) {
        return yf.detail(proof(equity));
    }

    /**
     * Equity detail with EPS on the given basis: {@link YFinance#detail(Equity, EpsMethodology)}
     * after the same proof check as {@link #detail(Equity)}.
     *
     * @param equity the equity, for this ticker's symbol
     * @param methodology the basis of the EPS lists
     * @return the detail record
     * @throws IllegalArgumentException if {@code equity} is for a different symbol
     */
    public EquityDetail detail(Equity equity, EpsMethodology methodology) {
        return yf.detail(proof(equity), methodology);
    }

    /** ETF detail; see {@link #detail(Equity)} for the contract. */
    public EtfDetail detail(Etf etf) {
        return yf.detail(proof(etf));
    }

    /** Mutual fund detail; see {@link #detail(Equity)} for the contract. */
    public MutualFundDetail detail(MutualFund fund) {
        return yf.detail(proof(fund));
    }

    /** Cryptocurrency detail; see {@link #detail(Equity)} for the contract. */
    public CryptoDetail detail(Crypto crypto) {
        return yf.detail(proof(crypto));
    }

    /**
     * Price history for this ticker's symbol.
     *
     * @throws io.github.dimazigel.yfinance.exception.YFSkippedException with
     *     {@link io.github.dimazigel.yfinance.batch.SkipReason#NO_DATA} when Yahoo has no data for the
     *     symbol (unknown, delisted or never traded)
     * @throws io.github.dimazigel.yfinance.exception.YFGranularityMismatchException when Yahoo reports
     *     serving another interval than the one fetched (not retryable)
     */
    public PriceHistory history(HistoryQuery query) {
        return yf.history.getHistory(symbol, query);
    }

    /** Price history over {@code range}; see {@link #history(HistoryQuery)} for what it throws. */
    public PriceHistory history(Range range, Interval interval) {
        return history(HistoryQuery.range(range, interval));
    }

    /**
     * Convenience for historical backfill over an explicit {@code [start, end)} window; see
     * {@link HistoryQuery} for the bars at its edges and {@link #history(HistoryQuery)} for what it throws.
     */
    public PriceHistory history(Instant start, Instant end, Interval interval) {
        return history(HistoryQuery.period(start, end, interval));
    }

    /**
     * All dividends over the instrument's full history ({@link Range#MAX} at {@link Interval#ONE_DAY});
     * see {@link #history(HistoryQuery)} for what it throws.
     */
    public List<Dividend> dividends() {
        return fullHistory().dividends();
    }

    /**
     * All splits over the instrument's full history ({@link Range#MAX} at {@link Interval#ONE_DAY});
     * see {@link #history(HistoryQuery)} for what it throws.
     */
    public List<Split> splits() {
        return fullHistory().splits();
    }

    /**
     * The nearest expiration's option chain, or empty when this instrument has no listed options.
     *
     * @throws io.github.dimazigel.yfinance.exception.YFSkippedException with
     *     {@link io.github.dimazigel.yfinance.batch.SkipReason#NO_DATA} when Yahoo has no data for the
     *     symbol (unknown or delisted)
     */
    public Optional<OptionChain> options() {
        return yf.options.getOptionChain(symbol);
    }

    /**
     * The option chain for a specific expiration, or empty when this instrument has no listed options.
     *
     * @throws io.github.dimazigel.yfinance.exception.YFSkippedException with
     *     {@link io.github.dimazigel.yfinance.batch.SkipReason#NO_DATA} when Yahoo has no data for the
     *     symbol (unknown or delisted)
     */
    public Optional<OptionChain> options(Instant expiration) {
        return yf.options.getOptionChain(symbol, expiration);
    }

    /**
     * The option chains of every expiration in one request, nearest first, or an empty list when this
     * instrument has no listed options. The answer can be large: 52 chains and 19,000 contracts for
     * {@code ^SPX}, about 6 MB. An expiration Yahoo lists in {@link OptionChain#expirationDates()} but answers
     * without contracts has no chain here.
     *
     * @throws io.github.dimazigel.yfinance.exception.YFSkippedException with
     *     {@link io.github.dimazigel.yfinance.batch.SkipReason#NO_DATA} when Yahoo has no data for the
     *     symbol (unknown or delisted)
     */
    public List<OptionChain> allOptions() {
        return yf.options.getAllOptionChains(symbol);
    }

    /**
     * Every earnings announcement Yahoo knows for this symbol, oldest first: the past reports with EPS
     * estimate, actual and surprise, then the next date. How far back they go differs (AAPL to 1999,
     * GOOG to 2010), and some have gaps (VOD.L has none from 2016 to its next one); a secondary listing
     * such as {@code APC.SG} usually has the next date only. One request.
     *
     * @return the events; empty for a symbol without any, such as a fund, and for an unknown one
     */
    public List<EarningsEvent> earningsDates() {
        return yf.calendar.earnings(symbol);
    }

    /**
     * A financial statement for this ticker's symbol. Statements are equities-only; {@code proof}
     * is the compile-time evidence that this instrument is an {@link Equity} (Yahoo's timeseries
     * endpoint returns empty series for every other class).
     *
     * @throws IllegalArgumentException if {@code proof} is for a different symbol; a proof for MSFT
     *     passed through the AAPL ticker would otherwise silently fetch MSFT's statement
     */
    public FinancialStatement statements(Equity proof, StatementType type, Frequency frequency) {
        return yf.statements(proof(proof), type, frequency);
    }

    /**
     * Several statements for this ticker's symbol in as few timeseries requests as the key count
     * allows (≤ 320 keys each; a single statement is one request, the full 3×3 form is five) —
     * every requested statement type at every requested frequency; see
     * {@link YFinance#statements(Equity, Set, Set)}. {@code proof} is the {@link Equity} evidence, as
     * for {@link #statements(Equity, StatementType, Frequency)}.
     *
     * @param proof this ticker's equity
     * @param types the statements wanted; not empty
     * @param frequencies the frequencies wanted; not empty
     * @return statement type → frequency → statement, unmodifiable
     * @throws IllegalArgumentException if {@code proof} is for a different symbol, either set is
     *     empty, or the only pair is the trailing balance sheet
     */
    public Map<StatementType, Map<Frequency, FinancialStatement>> statements(
            Equity proof, Set<StatementType> types, Set<Frequency> frequencies) {
        return yf.statements(proof(proof), types, frequencies);
    }

    /**
     * Historical shares-outstanding reports for this ticker's symbol over {@code [start, end]};
     * {@code proof} is the compile-time {@link Equity} evidence, as for {@link #statements}.
     *
     * @throws IllegalArgumentException if {@code proof} is for a different symbol, or if
     *     {@code start} is not before {@code end}
     */
    public List<SharesOutstanding> sharesOutstanding(Equity proof, Instant start, Instant end) {
        return yf.sharesOutstanding(proof(proof), start, end);
    }

    /** {@link #sharesOutstanding(Equity, Instant, Instant)} over the default 18-month window. */
    public List<SharesOutstanding> sharesOutstanding(Equity proof) {
        return yf.sharesOutstanding(proof(proof));
    }

    /**
     * Valuation measures for this ticker's symbol at each recent period end, oldest first;
     * {@code proof} is the compile-time {@link Equity} evidence, as for {@link #statements}. See
     * {@link YFinance#valuationHistory(Equity, Frequency)}.
     *
     * @throws IllegalArgumentException if {@code proof} is for a different symbol, or for
     *     {@link Frequency#TRAILING}
     */
    public List<ValuationMeasures> valuationHistory(Equity proof, Frequency frequency) {
        return yf.valuationHistory(proof(proof), frequency);
    }

    /** {@link #valuationHistory(Equity, Frequency)} by quarter. */
    public List<ValuationMeasures> valuationHistory(Equity proof) {
        return yf.valuationHistory(proof(proof));
    }

    /** Each analyst firm's current rating of this equity; see {@link YFinance#topAnalysts}. */
    public List<AnalystRating> topAnalysts(Equity proof) {
        return yf.topAnalysts(proof(proof));
    }

    /** Up to ten items of this symbol's {@link NewsTab#NEWS} tab, newest first; see {@link #news(NewsTab, int)}. */
    public List<NewsItem> news() {
        return news(NewsTab.NEWS, DEFAULT_NEWS_COUNT);
    }

    /**
     * This symbol's news stream: up to {@code count} items of {@code tab}, newest first by the time
     * Yahoo last updated each item, so an item updated after publication can come before a newer
     * one by {@link NewsItem#published()}. The stream is read in pages of fifty, one request each,
     * and holds about 200 entries at most; an entry Yahoo cannot serve is left out, so fewer than
     * {@code count} items can come back while the stream is longer. An item published or updated
     * while the pages are read shifts the stream: an item a later page repeats is left out (each
     * item comes back once, in Yahoo's order), while one that moves above the page already read is
     * missed, which cannot be detected. A failed request on any page fails the whole call; the items
     * of the pages already read are not returned.
     *
     * @return the items; empty when Yahoo has none for the symbol, an unknown symbol included
     * @throws IllegalArgumentException if {@code count} is less than 1
     * @throws io.github.dimazigel.yfinance.exception.YFinanceException if a request fails, on any page
     */
    public List<NewsItem> news(NewsTab tab, int count) {
        return yf.news(symbol, tab, count);
    }

    private PriceHistory fullHistory() {
        return history(HistoryQuery.range(Range.MAX, Interval.ONE_DAY));
    }

    /** {@code instrument} itself, once it is confirmed to be this ticker's; the proof-token guard. */
    private <I extends Instrument> I proof(I instrument) {
        if (!instrument.symbol().equals(symbol)) {
            throw new IllegalArgumentException(instrument.getClass().getSimpleName() + " proof is for "
                    + instrument.symbol() + " but this ticker is " + symbol);
        }
        return instrument;
    }
}
