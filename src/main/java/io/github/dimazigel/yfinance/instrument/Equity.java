package io.github.dimazigel.yfinance.instrument;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * A common stock (Yahoo {@code quoteType} EQUITY). Non-null fields are the Appendix A "R" rows.
 *
 * <p>{@code nextEarnings} is empty when Yahoo names no release that is still ahead: the library drops a window
 * that ended before the day of {@code fetchedAt} on the exchange. {@code lastEarnings} is the newest release before
 * that, as far as Yahoo names one; the window of a release it never confirmed is not one.
 *
 * <p>{@code corporateActions} are the dividends and splits Yahoo shows as announced, read from the
 * same quote row as the rest of the snapshot; empty when none is announced.
 *
 * <p>{@code bookValue} and {@code priceToBook} are wrong by a large factor at Yahoo for some depositary receipts
 * (on 2027-01-02 ASML in New York had a price to book of 1,163 and in Amsterdam 22.4). The price to book of
 * {@code YFinance.valuationHistory}, as of a quarter's end, had both right.
 * {@code priceToBook} can also be off by the exchange rate when {@link #reportsInAnotherCurrency()} (TEVA.TA: 19.2 where
 * 5.7 is right); for most such companies it is not.
 */
public record Equity(
        Core core,
        Session session,
        Optional<TopOfBook> book,
        Valuation valuation,
        Optional<NextEarnings> nextEarnings,
        Optional<Instant> lastEarnings,
        Optional<BigDecimal> bookValue,
        Optional<BigDecimal> priceToBook,
        Optional<BigDecimal> trailingEps,
        Optional<BigDecimal> forwardEps,
        Optional<BigDecimal> forwardPE,
        Optional<BigDecimal> trailingPE,
        Optional<TrailingDividend> trailingDividend,
        Optional<CurrentDividend> currentDividend,
        Optional<CurrentYearEps> currentYearEps,
        Optional<String> averageAnalystRating,
        Optional<PostMarket> postMarket,
        List<CorporateAction> corporateActions,
        Instant fetchedAt) implements Instrument, IntradayTraded, Quoted {

    public Equity {
        corporateActions = List.copyOf(corporateActions);
    }

    @Override
    public AssetClass assetClass() {
        return AssetClass.EQUITY;
    }

    /**
     * Whether the company reports in another currency than its shares are priced in, as TM does (dollars and yen);
     * pence and pounds are one currency. Yahoo does not convert, so {@code priceToSales}, {@code enterpriseValue} and
     * the two ratios built on it are then wrong in {@link io.github.dimazigel.yfinance.detail.EquityDetail.Statistics},
     * which says what to use instead.
     */
    public boolean reportsInAnotherCurrency() {
        return !core.currency().major().equals(valuation.financialCurrency().major());
    }

    /**
     * Valuation facts. Only {@code financialCurrency} is guaranteed; the size fields are optional
     * because Yahoo withholds them by client region (on 2026-12-08 a US client got RELIANCE.NS and
     * TCS.NS without them, in v7 and quoteSummary alike, while a client in the UAE got them in full)
     * and for preferred shares (BAC-PL has no market cap and no implied share count). A
     * missing one never costs a second request: quoteSummary was not seen to have a size the quote row
     * lacked, and is read for it only when a missing required field has it requested anyway. A
     * {@code 0} is Yahoo's placeholder for "no value" (BAC-PL's share count is sent as 0),
     * never a real size, so it reads as absent.
     *
     * @param marketCap market capitalisation, as Yahoo reports it; never zero
     * @param sharesOutstanding shares outstanding; never zero
     * @param impliedSharesOutstanding Yahoo's implied shares outstanding; never zero
     * @param financialCurrency the currency the company reports its financials in
     */
    public record Valuation(
            Optional<BigDecimal> marketCap,
            Optional<Long> sharesOutstanding,
            Optional<Long> impliedSharesOutstanding,
            QuoteCurrency financialCurrency) {}

    /**
     * The window Yahoo expects the next earnings release in, often a single moment; {@code isEstimate} when the
     * date is not confirmed. JSON written by 3.x has a further {@code expected}, which is ignored.
     */
    @JsonIgnoreProperties("expected")
    public record NextEarnings(Instant windowStart, Instant windowEnd, boolean isEstimate) {}

    /** Forward (declared) dividend; yield is a fraction. Absent for non-payers. */
    public record CurrentDividend(BigDecimal rate, BigDecimal yield) {}

    /** Consensus EPS for the current fiscal year and the price relative to it. */
    public record CurrentYearEps(BigDecimal eps, BigDecimal priceToEps) {}
}
