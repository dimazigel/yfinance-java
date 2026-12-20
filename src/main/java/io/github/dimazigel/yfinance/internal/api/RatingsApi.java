package io.github.dimazigel.yfinance.internal.api;

import feign.Param;
import feign.RequestLine;
import io.github.dimazigel.yfinance.internal.dto.ratings.RatingsResponse;

/** Feign binding for Yahoo's analyst ratings, the "Top Analysts" table of a quote's analyst insights. */
public interface RatingsApi {

    @RequestLine("GET /v2/ratings/?symbol={symbol}&limit={limit}&offset={offset}"
            + "&order_by=fin_score&desc=true&exclude_noncurrent=true")
    RatingsResponse ratings(@Param("symbol") String symbol, @Param("limit") int limit, @Param("offset") int offset);
}
