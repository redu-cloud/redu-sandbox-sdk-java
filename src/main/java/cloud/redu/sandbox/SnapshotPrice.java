package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * What a snapshot costs to keep, in GBP, from when it is taken until it is deleted ({@link SandboxSnapshot#price()}).
 *
 * @param perGbMonth the storage rate: per GB-month of its size (a GB is 2^30 bytes, a month 730 hours)
 * @param perMonth a month of keeping it at its size; null while its size is not known (nothing is charged for it then)
 */
public record SnapshotPrice(
        @JsonProperty("currency") String currency,
        @JsonProperty("per_gb_month") double perGbMonth,
        @JsonProperty("per_month") Double perMonth) {
}
