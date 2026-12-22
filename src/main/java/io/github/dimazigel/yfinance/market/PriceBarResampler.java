package io.github.dimazigel.yfinance.market;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Aggregates finer candles into coarser buckets (like pandas {@code resample}), aligned to the epoch
 * or to an anchor the caller names: open = first, high = max, low = min, close/adjClose = last (the last present adjClose), volume =
 * sum. A bucket's volume is absent unless every source bar in it reported one: a partial sum would
 * read as the bucket's total, so a missing volume (one Yahoo did not report, or one the chart mapper
 * dropped as not a whole non-negative number) empties it rather than being skipped. Buckets without
 * any source bar are not emitted.
 */
public final class PriceBarResampler {

    private PriceBarResampler() {}

    /** Resamples time-ordered {@code bars} into epoch-aligned buckets of {@code bucket} length. */
    public static List<PriceBar> resample(List<PriceBar> bars, Duration bucket) {
        return resample(bars, bucket, Instant.EPOCH);
    }

    /**
     * Resamples time-ordered {@code bars} into buckets of {@code bucket} length with a boundary at
     * {@code anchor}, and so one every {@code bucket} before and after it. A session open as the anchor
     * gives the bars of a market that opens off the grid, such as 09:15, its own boundaries.
     */
    public static List<PriceBar> resample(List<PriceBar> bars, Duration bucket, Instant anchor) {
        long size = bucket.toSeconds();
        long offset = Math.floorMod(anchor.getEpochSecond(), size);
        var out = new ArrayList<PriceBar>();
        Bucket current = null;
        for (PriceBar bar : bars) {
            long start = Math.floorDiv(bar.timestamp().getEpochSecond() - offset, size) * size + offset;
            if (current == null || current.start != start) {
                if (current != null) {
                    out.add(current.toBar());
                }
                current = new Bucket(start, bar);
            } else {
                current.add(bar);
            }
        }
        if (current != null) {
            out.add(current.toBar());
        }
        return out;
    }

    private static final class Bucket {
        private final long start;
        private final BigDecimal open;
        private BigDecimal high;
        private BigDecimal low;
        private BigDecimal close; // every bucket holds at least one bar, and bars always have a close
        private Optional<BigDecimal> adjClose;
        private Optional<Long> volume;

        Bucket(long start, PriceBar first) {
            this.start = start;
            this.open = first.open();
            this.high = first.high();
            this.low = first.low();
            this.close = first.close();
            this.adjClose = first.adjClose();
            this.volume = first.volume();
        }

        void add(PriceBar bar) {
            if (bar.high().compareTo(high) > 0) {
                high = bar.high();
            }
            if (bar.low().compareTo(low) < 0) {
                low = bar.low();
            }
            close = bar.close();
            if (bar.adjClose().isPresent()) {
                adjClose = bar.adjClose();
            }
            volume = volume.flatMap(sum -> bar.volume().map(v -> sum + v));
        }

        PriceBar toBar() {
            return new PriceBar(Instant.ofEpochSecond(start), open, high, low, close, adjClose, volume);
        }
    }
}
