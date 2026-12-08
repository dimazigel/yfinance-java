package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.enums.NewsTab;
import io.github.dimazigel.yfinance.internal.api.NewsApi;
import io.github.dimazigel.yfinance.internal.dto.news.NewsRequest;
import io.github.dimazigel.yfinance.internal.dto.news.NewsResponse;
import io.github.dimazigel.yfinance.internal.mapper.NewsMapper;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.news.NewsItem;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A symbol's news stream ({@code Ticker.news} parity), read a page at a time with Yahoo's cursor:
 * the first request asks for {@code min(count, PAGE_SIZE)} entries, each further one for
 * {@link #PAGE_SIZE}, until {@code count} items are in hand, the stream ends, or the cursor stops
 * advancing. A request for more than about fifty entries comes back with the entries past the first
 * 50–110 unhydrated, and for some symbols they were still unhydrated a minute later (META, PLUG;
 * Apple's had recovered within minutes), while pages of fifty hydrated whole streams on a first
 * read (live-probed 2026-12-07), so a page is never larger. Yahoo's stream holds at most
 * {@link NewsRequest#STREAM_SIZE} entries, which bounds a call to {@link #MAX_REQUESTS} requests.
 *
 * <p>The stream is newest first, so an item published or updated between two page requests shifts
 * the stream under the cursor: the next page can repeat an item already read, which is skipped
 * (the first occurrence and Yahoo's order are kept, and paging goes on until {@code count} distinct
 * items are in hand), or an item can move above the cursor and be missed, which the client cannot
 * detect. A failed request fails the whole call, a later page included: the items already read are
 * not returned, as a failed chunk fails a whole statement in {@link FundamentalsService}.
 */
public final class NewsService {

    private static final Logger LOG = LoggerFactory.getLogger(NewsService.class);

    /** Entries asked for per request after the first page. */
    public static final int PAGE_SIZE = 50;

    /** The most requests one call makes: a full stream after a short first page. */
    static final int MAX_REQUESTS = 1 + NewsRequest.STREAM_SIZE / PAGE_SIZE;

    private final NewsApi api;

    public NewsService(NewsApi api) {
        this.api = Objects.requireNonNull(api, "api");
    }

    /**
     * Up to {@code count} items of {@code symbol}'s stream on {@code tab}, newest first; empty
     * when Yahoo has nothing for the symbol (an unknown symbol included). An item a later page
     * repeats is skipped; a failed request on any page fails the call.
     *
     * @throws IllegalArgumentException if {@code count} is less than 1
     */
    public List<NewsItem> getNews(Symbol symbol, NewsTab tab, int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be >= 1, was " + count);
        }
        try (var ignored = LogContext.scope("news", symbol)) {
            var items = new ArrayList<NewsItem>();
            var seen = new HashSet<String>();
            int duplicates = 0;
            String after = null;
            int first = Math.min(count, PAGE_SIZE);
            for (int request = 1; request <= MAX_REQUESTS; request++) {
                NewsResponse page = api.news(NewsRequest.tickerNews(tab, symbol.value(), first, after));
                for (NewsItem item : NewsMapper.toItems(page)) {
                    if (seen.add(item.id())) {
                        items.add(item);
                    } else {
                        duplicates++;
                    }
                }
                String next = NewsMapper.nextCursor(page);
                if (items.size() >= count || next == null || next.equals(after)) {
                    break;
                }
                after = next;
                first = PAGE_SIZE;
            }
            if (duplicates > 0) {
                LOG.atDebug().addKeyValue("duplicates", duplicates)
                        .log("Skipped {} news items a later page repeated", duplicates);
            }
            return List.copyOf(items.subList(0, Math.min(count, items.size())));
        }
    }
}
