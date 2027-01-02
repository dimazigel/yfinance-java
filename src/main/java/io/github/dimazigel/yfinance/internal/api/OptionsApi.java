package io.github.dimazigel.yfinance.internal.api;

import feign.Param;
import feign.RequestLine;
import io.github.dimazigel.yfinance.internal.dto.options.OptionChainResponse;
import org.jspecify.annotations.Nullable;

/** Feign binding for Yahoo's options endpoint. */
public interface OptionsApi {

    @RequestLine("GET /v7/finance/options/{symbol}?date={date}")
    OptionChainResponse options(@Param("symbol") String symbol, @Param("date") @Nullable Long date);

    /** Every expiration's contracts in one answer, one {@code options} entry per {@code expirationDates} entry. */
    @RequestLine("GET /v7/finance/options/{symbol}?getAllData=true")
    OptionChainResponse allOptions(@Param("symbol") String symbol);
}
