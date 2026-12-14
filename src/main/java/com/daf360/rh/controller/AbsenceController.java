package com.daf360.rh.controller;

import com.daf360.rh.common.PageResponse;
import com.daf360.rh.dto.absence.AbsenceDto;
import com.daf360.rh.service.AbsenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/hr/absences")
@RequiredArgsConstructor
public class AbsenceController {

    private final AbsenceService absenceService;

    /**
     * GET /api/hr/absences?profileId={id}&page=0&size=10
     * Paginated absences for a given employee profile.
     *
     * <p>Review RH-049 (+): was open to every logged-in user for any profile id. Now the same
     * readers as the leave figures of the dossier ({@code ProfileAccess.LEAVE_BALANCES}: the
     * profile readers and the leave desks) or the employee himself, and — except for the
     * owner — only for a profile of one of the caller's entities (403 otherwise).
     */
    @GetMapping
    @PreAuthorize("@profileAccess.canReadLeaveBalances(#profileId, authentication)")
    public ResponseEntity<PageResponse<AbsenceDto>> getAbsences(
            @RequestParam Long profileId,
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "10") int size,
            Authentication auth) {
        absenceService.requireProfileInScope(profileId, auth);
        return ResponseEntity.ok(
                PageResponse.from(absenceService.getAbsences(profileId, page, size)));
    }
}
