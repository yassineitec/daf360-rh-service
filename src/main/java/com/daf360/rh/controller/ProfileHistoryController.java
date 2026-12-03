package com.daf360.rh.controller;

import com.daf360.rh.history.ProfileHistoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * « Historique » tab of the employee profile (see {@link ProfileHistoryService}). Same
 * authorities as the profile's contract history; the export is a POST because it carries the
 * rows on screen — it is a read.
 */
@RestController
@RequestMapping("/api/hr/profiles/{profileId}/historique")
@RequiredArgsConstructor
@PreAuthorize("hasAnyAuthority('HR_UPDATE_PROFILE','HR_CREATE_PROFILE','HR_ADMIN_ROLES','ADMIN_ROLES')")
public class ProfileHistoryController {

    private final ProfileHistoryService service;

    public record ExportRequest(List<ProfileHistoryService.ExportRow> rows) {}

    @GetMapping
    public List<ProfileHistoryService.Entry> history(@PathVariable Long profileId, Authentication auth) {
        return service.getHistory(profileId, auth);
    }

    @PostMapping("/export.xlsx")
    public ResponseEntity<byte[]> export(@PathVariable Long profileId,
                                         @RequestBody(required = false) ExportRequest req,
                                         @RequestParam(required = false) String lang,
                                         Authentication auth) {
        return service.export(profileId, req != null ? req.rows() : null, lang, auth);
    }
}
