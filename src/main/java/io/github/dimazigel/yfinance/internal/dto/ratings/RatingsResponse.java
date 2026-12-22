package io.github.dimazigel.yfinance.internal.dto.ratings;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** One page of {@code /v2/ratings/}; the scores arrive as {@code {raw, fmt}} objects. */
public record RatingsResponse(@Nullable List<Item> items, @Nullable Integer total) {

    public record Item(
            @Nullable String analyst,
            @JsonProperty("fin_score") @Nullable BigDecimal finScore,
            @Nullable BigDecimal dir,
            @Nullable BigDecimal pt,
            @JsonProperty("rating_current") @Nullable String ratingCurrent,
            @JsonProperty("pt_current") @Nullable BigDecimal ptCurrent,
            @JsonProperty("adjusted_pt_current") @Nullable BigDecimal adjustedPtCurrent,
            @JsonProperty("announcement_date") @Nullable String announcementDate) {}
}
