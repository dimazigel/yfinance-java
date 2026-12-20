package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.fundamentals.AnalystRating;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.internal.api.RatingsApi;
import io.github.dimazigel.yfinance.internal.dto.ratings.RatingsResponse;
import io.github.dimazigel.yfinance.internal.mapper.RatingsMapper;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Analyst ratings ({@code Ticker.top_analysts} parity, yfinance#3072). */
public final class RatingsService {

    /** Yahoo's largest page; no surveyed symbol has this many firms, so one request is the usual cost. */
    static final int PAGE_SIZE = 100;

    static final int MAX_REQUESTS = 10;

    private final RatingsApi api;

    public RatingsService(RatingsApi api) {
        this.api = Objects.requireNonNull(api, "api");
    }

    /**
     * Each firm's current rating, best overall score first; empty when Yahoo has none, which is its answer
     * for some listings (TTE.PA).
     */
    public List<AnalystRating> getTopAnalysts(Equity equity) {
        Symbol symbol = equity.symbol();
        try (var ignored = LogContext.scope("ratings", symbol)) {
            var items = new ArrayList<RatingsResponse.Item>();
            for (int request = 0; request < MAX_REQUESTS; request++) {
                RatingsResponse response = api.ratings(symbol.value(), PAGE_SIZE, items.size());
                List<RatingsResponse.Item> page = response.items();
                if (page == null) {
                    throw new YFDataException("Malformed ratings response: no items");
                }
                items.addAll(page);
                Integer total = response.total();
                // Without a total, only a short page says the list has ended.
                if (page.isEmpty() || (total == null ? page.size() < PAGE_SIZE : items.size() >= total)) {
                    break;
                }
            }
            return RatingsMapper.toRatings(items);
        }
    }
}
