package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.MissionRepository;
import org.springframework.util.StringUtils;

/** Small rules shared by MissionService and MissionExpenseService. */
public final class MissionRules {

    /** Max reason length: the history note (« Mission reportée — » + reason) must fit NVARCHAR(1000). */
    public static final int MAX_REASON = 900;

    private MissionRules() {}

    /** Read path. */
    public static Mission load(MissionRepository repo, Long id) {
        return repo.findById(id).orElseThrow(() -> notFound(id));
    }

    /** Write path: row locked (PESSIMISTIC_WRITE) until the end of the transaction. */
    public static Mission loadForUpdate(MissionRepository repo, Long id) {
        return repo.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
    }

    public static void assertReason(String reason, String messageIfMissing) {
        if (!StringUtils.hasText(reason)) throw new AppException(ErrorCode.MISSION_REASON_REQUIRED, messageIfMissing);
        if (reason.trim().length() > MAX_REASON) {
            throw new AppException(ErrorCode.MISSION_REASON_TOO_LONG, "Motif trop long (" + MAX_REASON + " caractères maximum)");
        }
    }

    public static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static AppException notFound(Long id) {
        return new AppException(ErrorCode.MISSION_NOT_FOUND, "Mission introuvable : id=" + id);
    }
}
