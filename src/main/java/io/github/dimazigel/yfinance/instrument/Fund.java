package io.github.dimazigel.yfinance.instrument;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.math.BigDecimal;

/** ETFs and mutual funds: what both guarantee at snapshot depth. Detail-tier fund data is in {@code detail.FundDetail}. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "assetClass")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Etf.class, name = "ETF"),
    @JsonSubTypes.Type(value = MutualFund.class, name = "MUTUAL_FUND")
})
public sealed interface Fund permits Etf, MutualFund {
    BigDecimal ytdReturn();

    BigDecimal threeMonthReturn();
}
