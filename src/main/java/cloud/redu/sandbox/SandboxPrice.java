package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * What a template's size costs, in GBP. Every amount is floating point.
 *
 * @param cpuPerVcpuHourBusy per vCPU-hour of busy CPU time: an idle CPU costs nothing
 * @param memoryPerGbHour per GB-hour of memory while the sandbox runs or is paused
 * @param includedDiskGb the disk included in the price
 * @param idlePerHour an hour running with its CPU idle: its memory only
 * @param busyPerHour an hour with every vCPU busy all the time, and its memory
 * @param storagePerGbMonth the storage rate, per GB-month: what a paused or suspended sandbox's memory, and a
 *     snapshot's size, cost; null (as the two below) before the redu API version that prices storage
 * @param pausedOrSuspendedPerHour an hour paused or suspended: storage only, its memory at the storage rate
 * @param pausedOrSuspendedPerMonth a month (730 hours) paused or suspended: what the hour's rounding hides shows here
 */
public record SandboxPrice(
        @JsonProperty("currency") String currency,
        @JsonProperty("cpu_per_vcpu_hour_busy") double cpuPerVcpuHourBusy,
        @JsonProperty("memory_per_gb_hour") double memoryPerGbHour,
        @JsonProperty("included_disk_gb") double includedDiskGb,
        @JsonProperty("idle_per_hour") double idlePerHour,
        @JsonProperty("busy_per_hour") double busyPerHour,
        @JsonProperty("storage_per_gb_month") Double storagePerGbMonth,
        @JsonProperty("paused_or_suspended_per_hour") Double pausedOrSuspendedPerHour,
        @JsonProperty("paused_or_suspended_per_month") Double pausedOrSuspendedPerMonth) {
}
