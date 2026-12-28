package app.mizan.reporting.internal;

import app.mizan.reporting.AgingBucket;
import java.util.ArrayList;
import java.util.List;

/**
 * The four aging buckets of R1 (PRODUCT 7): 0-7, 8-14, 15-30 and more than 30 business days. The index of a bucket is
 * {@code reporting.fn_age_bucket(bd)} = {@code width_bucket(bd, array[8, 15, 31])}; {@link #indexOf} is its Java twin.
 */
public final class AgingBuckets {

    public static final int COUNT = 4;

    static final String[] KEYS = {"0-7", "8-14", "15-30", "30-plus"};
    static final String[] LABELS = {"0-7 business days", "8-14 business days", "15-30 business days",
            "Over 30 business days"};
    static final Integer[] FROM = {0, 8, 15, 31};
    static final Integer[] TO = {7, 14, 30, null};

    private AgingBuckets() {
    }

    /** The bucket of a business-day age (negative ages count as 0). */
    public static int indexOf(int businessDays) {
        if (businessDays < 8) {
            return 0;
        }
        if (businessDays < 15) {
            return 1;
        }
        return businessDays < 31 ? 2 : 3;
    }

    /** The four buckets with the given amounts and counts (arrays of length {@link #COUNT}). */
    public static List<AgingBucket> of(long[] amounts, long[] counts) {
        List<AgingBucket> buckets = new ArrayList<>(COUNT);
        for (int i = 0; i < COUNT; i++) {
            buckets.add(new AgingBucket(KEYS[i], LABELS[i], FROM[i], TO[i], amounts[i], counts[i]));
        }
        return buckets;
    }

    /** Four empty buckets. */
    public static List<AgingBucket> empty() {
        return of(new long[COUNT], new long[COUNT]);
    }
}
