package io.github.dimazigel.yfinance.internal.dto.news;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.dimazigel.yfinance.enums.NewsTab;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * JSON body posted to Yahoo's news gateway ({@code https://nexus-gateway-prod.media.yahoo.com/}): a
 * GraphQL request whose {@link #QUERY} is a trimmed copy of the {@code FinancePolarisTickerListNews}
 * query the finance.yahoo.com quote page sends (captured 2026-10-13), keeping only the fields
 * {@code NewsMapper} reads, plus {@code pageInfo} and the {@code after} cursor to page through the
 * stream.
 *
 * <p>The gateway validates the document against its schema, so a field it does not know is a
 * 400 with {@code GRAPHQL_VALIDATION_FAILED}; the listing flags and the four client-context fields
 * are all required ({@code BAD_USER_INPUT} / {@code VALIDATION_INVALID_TYPE_VARIABLE} otherwise).
 * Two variables differ from the October capture, both from a live probe on 2026-12-07:
 * <ul>
 *   <li>{@code mlRecsInput.count} ({@link #STREAM_SIZE}) sizes the stream. Without it the stream
 *       holds ten entries whatever {@code first} asks for; with it, 134–198 entries on the news and
 *       all tabs of every symbol probed (a count of 1,000 returned no more than 200).
 *   <li>The ranking is recency only ({@code aboutnessWeight} 0, {@code boostDurationHours} 0): the
 *       stream is then newest first by each item's display time (when Yahoo last updated it), with
 *       no inversion over five symbols' full streams on two tabs. The captured 0.05 and 16 put a few
 *       featured items at the head and mix relevance into the rest.
 * </ul>
 */
public record NewsRequest(String operationName, String query, Variables variables) {

    /** The operation name of {@link #QUERY}. */
    public static final String OPERATION = "TickerNews";

    /** The {@code mlRecsInput.count} sent: the size of the stream Yahoo ranks for the request. */
    public static final int STREAM_SIZE = 200;

    /** The GraphQL document; {@code mlRecsStream(first:, after:)} is one page of the stream. */
    public static final String QUERY = """
            query TickerNews($listInput: LightyearListInput!, $clientContext: ClientContext!, $mlRecsInput: MLRecsInput!, $first: Int, $after: String) {
              lightyearList: financeTickerList(list_input: $listInput, cc: $clientContext) {
                main: mlRecsStream(mlRecsInput: $mlRecsInput, first: $first, after: $after) {
                  edges { node { asset { __typename ... on Story { ...StoryFields } ... on Video { ...VideoFields } } } }
                  totalCount
                  pageInfo { hasNextPage endCursor }
                }
              }
            }
            fragment Attributes on ContentAttributes {
              summary
              pubDate: publishTime
              canonicalUrl
              clickthroughUrl(cc: $clientContext)
              provider { displayName url }
              thumbnail { originalUrl: url originalHeight: height originalWidth: width }
            }
            fragment StoryFields on Story { id: uuid title isPremiumNews contentAttributes { ...Attributes } }
            fragment VideoFields on Video { id: uuid title contentAttributes { ...Attributes } }
            """;

    private static final ClientContext CLIENT_CONTEXT = new ClientContext("desktop", "en-US", "US", "finance");

    /**
     * One page of {@code symbol}'s stream on {@code tab}: up to {@code first} entries after the
     * cursor {@code after}, or from the start when it is null.
     */
    public static NewsRequest tickerNews(NewsTab tab, String symbol, int first, @Nullable String after) {
        List<String> symbols = List.of(symbol);
        return new NewsRequest(OPERATION, QUERY, new Variables(
                CLIENT_CONTEXT,
                new ListInput(false, false, true, false, true, new QueryVariables(symbols), tab.wireValue()),
                new MlRecsInput(STREAM_SIZE, "FINANCE", new RankInput(new FinanceQuoteNewsV2(0, 0, 24, 1, symbols))),
                first,
                after));
    }

    /** The query's variables; {@code after} is null on the first page. */
    public record Variables(
            ClientContext clientContext, ListInput listInput, MlRecsInput mlRecsInput, int first, @Nullable String after) {}

    /** Who is asking; every field is required by the schema. */
    public record ClientContext(String device, String lang, String region, String site) {}

    /** Which list to read: the tab's slug, for the symbol. */
    public record ListInput(
            boolean disableDedupe,
            boolean enableBlockedContent,
            boolean enableQueryTimeLicenseCheck,
            boolean filterClientContext,
            @JsonProperty("getFullList") boolean getFullList,
            QueryVariables queryVariables,
            String slug) {}

    /** The list's symbol filter. */
    public record QueryVariables(List<String> tickerSymbol) {}

    /** How many entries the stream holds and how they are ranked. */
    public record MlRecsInput(int count, String instance, RankInput rankInput) {}

    /** The ranking model. */
    public record RankInput(FinanceQuoteNewsV2 financeQuoteNewsV2) {}

    /** The ranking weights: recency only, no relevance and no boost window. */
    public record FinanceQuoteNewsV2(
            double aboutnessWeight, int boostDurationHours, int halfLifeHours, double recencyWeight, List<String> tickerSymbol) {}
}
