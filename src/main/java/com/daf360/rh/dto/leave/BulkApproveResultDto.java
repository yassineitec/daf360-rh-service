package com.daf360.rh.dto.leave;

import java.util.List;

/**
 * Outcome of approving a queue in one action.
 *
 * Partial success is the normal case, not the exception: a bulk approve stops on no single
 * failure, because one employee's exhausted balance must not block the other nineteen
 * decisions. Each failure is reported with the id and the reason so the manager can see
 * exactly what did not go through.
 */
public record BulkApproveResultDto(
        int approved,
        int failed,
        List<Failure> failures,
        /** Requests left pending because their payroll month is locked (deadline passed or closed). */
        int skipped,
        List<Skipped> skippedItems
) {
    /** The pre-payroll-lock shape: nothing skipped. */
    public BulkApproveResultDto(int approved, int failed, List<Failure> failures) {
        this(approved, failed, failures, 0, List.of());
    }

    public record Failure(Long leaveRequestId, String employee, String reason) {}

    /** Not approved because a touched payroll month is locked; {@code reason} is the 409 message. */
    public record Skipped(Long leaveRequestId, String employee, String reason) {}
}
