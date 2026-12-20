package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.fundamentals.AnalystRating;
import io.github.dimazigel.yfinance.internal.dto.ratings.RatingsResponse;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Maps analyst ratings rows: a row without a firm, or repeating an earlier row's firm, is dropped. The
 * price target is the split-adjusted one, which {@code pt_current} is not (BKNG's targets from before its
 * April 2026 split), unlike upstream's {@code top_analysts}.
 */
public final class RatingsMapper {

    private static final Logger LOG = LoggerFactory.getLogger(RatingsMapper.class);

    private RatingsMapper() {}

    public static List<AnalystRating> toRatings(List<RatingsResponse.Item> items) {
        var firms = new HashSet<String>();
        List<AnalystRating> ratings = items.stream()
                .filter(item -> item.analyst() != null && !item.analyst().isBlank() && firms.add(item.analyst()))
                .map(item -> new AnalystRating(
                        Objects.requireNonNull(item.analyst()),
                        Optional.ofNullable(item.finScore()),
                        Optional.ofNullable(item.dir()),
                        Optional.ofNullable(item.pt()),
                        Optional.ofNullable(item.ratingCurrent()).filter(rating -> !rating.isBlank()),
                        Optional.ofNullable(item.adjustedPtCurrent() != null ? item.adjustedPtCurrent() : item.ptCurrent()),
                        Optional.ofNullable(MapperSupport.localDate(item.announcementDate()))))
                .toList();
        if (ratings.size() < items.size()) {
            LOG.atDebug().log("Dropped {} analyst rating row(s) without a firm or repeating one", items.size() - ratings.size());
        }
        return ratings;
    }
}
