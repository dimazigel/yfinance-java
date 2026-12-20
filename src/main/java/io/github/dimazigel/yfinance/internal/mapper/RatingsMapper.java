package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.detail.rows.AnalystRating;
import io.github.dimazigel.yfinance.internal.dto.ratings.RatingsResponse;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Maps analyst ratings rows; a row without a firm is dropped. */
public final class RatingsMapper {

    private static final Logger LOG = LoggerFactory.getLogger(RatingsMapper.class);

    private RatingsMapper() {}

    public static List<AnalystRating> toRatings(List<RatingsResponse.Item> items) {
        List<AnalystRating> ratings = items.stream()
                .filter(item -> item.analyst() != null && !item.analyst().isBlank())
                .map(item -> new AnalystRating(
                        Objects.requireNonNull(item.analyst()),
                        Optional.ofNullable(item.finScore()),
                        Optional.ofNullable(item.dir()),
                        Optional.ofNullable(item.pt()),
                        Optional.ofNullable(item.ratingCurrent()),
                        Optional.ofNullable(item.ptCurrent()),
                        Optional.ofNullable(MapperSupport.localDate(item.announcementDate()))))
                .toList();
        if (ratings.size() < items.size()) {
            LOG.atDebug().log("Dropped {} analyst rating row(s) without a firm", items.size() - ratings.size());
        }
        return ratings;
    }
}
