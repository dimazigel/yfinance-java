package io.github.dimazigel.yfinance.detail;

import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Shared fund detail across ETFs and mutual funds. */
public sealed interface FundDetail permits EtfDetail, MutualFundDetail {

    Symbol symbol();

    String family();

    LocalDate inceptionDate();

    TrailingReturns trailingReturns();

    List<YearReturn> annualTotalReturns();

    Allocation allocation();

    EquityValuation equityValuation();

    List<Holding> holdings();

    List<SectorWeight> sectorWeightings();

    List<BondRating> bondRatings();

    Optional<String> category();

    Instant fetchedAt();

    /** Returns over various periods. */
    record TrailingReturns(BigDecimal ytd, BigDecimal oneMonth, BigDecimal threeMonth, BigDecimal oneYear,
                           BigDecimal threeYear, BigDecimal fiveYear, BigDecimal tenYear, LocalDate asOf) {}

    /** Annual return for one year. */
    record YearReturn(int year, BigDecimal value) {}

    /** Allocation percentages by asset class. */
    record Allocation(BigDecimal stock, BigDecimal bond, BigDecimal cash, BigDecimal preferred,
                      BigDecimal convertible, BigDecimal other) {}

    /**
     * How the stocks the fund holds are valued, as multiples (a P/E of 24.8). Each is empty when Yahoo has none:
     * a bond or a gold fund has no stocks to value.
     *
     * <p><b>These can be wrong by a large factor.</b> They are Yahoo's averages over the whole fund, and for some
     * funds Yahoo's figure is not credible: on 2027-01-02 it gave the Brazil fund EWZ a P/E of 0.26 and VEUR.L a
     * P/B of 0.07. The pattern suggests one holding with bad data, which distorts every fund that owns it. The
     * library passes the values on and cannot tell which are wrong; a believable one can be wrong too (4.40 for
     * the emerging markets fund EEM). Compare with a similar fund or with the stocks in {@link #holdings()}.
     */
    record EquityValuation(Optional<BigDecimal> priceToEarnings, Optional<BigDecimal> priceToBook,
                           Optional<BigDecimal> priceToSales, Optional<BigDecimal> priceToCashflow) {}

    /** One holding in the fund. */
    record Holding(String symbol, String name, BigDecimal weight) {}

    /** Sector weight. */
    record SectorWeight(String sector, BigDecimal weight) {}

    /** Bond rating weight. */
    record BondRating(String rating, BigDecimal weight) {}
}
