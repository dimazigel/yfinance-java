package io.github.dimazigel.yfinance.instrument;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/**
 * An exchange-traded fund (Yahoo {@code quoteType} ETF). {@code expenseRatio} is present for the
 * large majority of surveyed ETFs (89 %); some listings lack it, hence {@code Optional} rather
 * than the guarantee {@link MutualFund} gives the same field.
 *
 * <p>{@code trailingPE} can be wrong by a large factor: Yahoo's average over the fund's stocks has the same
 * fault as {@link io.github.dimazigel.yfinance.detail.FundDetail.EquityValuation}, which describes it.
 */
public record Etf(
        Core core,
        Session session,
        Optional<TopOfBook> book,
        BigDecimal ytdReturn,
        BigDecimal threeMonthReturn,
        Optional<BigDecimal> netAssets,
        Optional<BigDecimal> expenseRatio,
        Optional<BigDecimal> yield,
        Optional<BigDecimal> navPrice,
        Optional<BigDecimal> beta3Year,
        Optional<BigDecimal> trailingThreeMonthNavReturns,
        Optional<BigDecimal> trailingPE,
        Optional<EquityLikeStats> equityLikeStats,
        Optional<TrailingDividend> trailingDividend,
        Optional<PostMarket> postMarket,
        Instant fetchedAt) implements Instrument, IntradayTraded, Quoted, Fund {

    @Override
    public AssetClass assetClass() {
        return AssetClass.ETF;
    }
}
