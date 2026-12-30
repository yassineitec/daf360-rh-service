package com.daf360.rh.controller;

import com.daf360.rh.dto.onboarding.*;
import com.daf360.rh.service.OnboardingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/hr/onboarding")
@RequiredArgsConstructor
public class OnboardingController {

    private final OnboardingService onboardingService;
    private final com.daf360.rh.service.CandidateHistoryService candidateHistoryService;
    private final com.daf360.rh.history.CandidateActivityService onboardingActivityService;

    @GetMapping("/kpi")
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public OnboardingKpiDto getKpi(
            // Drapeaux de la navbar : paysId=179,64 (absent = tout le périmètre du rôle).
            @RequestParam(required = false) List<Long> paysId) {
        return onboardingService.getKpi(paysId);
    }

    @GetMapping("/pending")
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public List<OnboardingListItem> getPendingList(
            // Drapeaux de la navbar : paysId=179,64 (absent = tout le périmètre du rôle).
            @RequestParam(required = false) List<Long> paysId) {
        return onboardingService.getPendingList(paysId);
    }

    /**
     * « Historique » tab — every onboarding action of the caller's entities, newest first.
     * [from, to] are calendar days, both included (none = the last 12 months).
     */
    @GetMapping("/history")
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public List<com.daf360.rh.history.HistoryEntryDto> history(
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(required = false) java.util.List<Long> paysId) {   // drapeaux de la navbar
        return candidateHistoryService.onboardingHistory(from, to, paysId);
    }

    /** « Activité » panel of one onboarding file — the new arrival's whole road, newest first. */
    @GetMapping("/{candidateId}/historique")
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public List<com.daf360.rh.history.ProfileHistoryService.Entry> activity(@PathVariable Long candidateId) {
        onboardingService.requireInScope(candidateId);   // review RH-015: the caller's entities only
        return onboardingActivityService.getActivity(candidateId);
    }

    @GetMapping("/{candidateId}/form")
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public OnboardingFormResponse getForm(@PathVariable Long candidateId) {
        return onboardingService.getOnboardingForm(candidateId);
    }

    @PostMapping("/{candidateId}/draft")
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public Map<String, Object> saveDraft(
            @PathVariable Long candidateId,
            @RequestBody SaveDraftRequest dto,
            Authentication auth) {
        return onboardingService.saveDraft(candidateId, dto, actorId(auth));
    }

    /**
     * POST /api/hr/onboarding/{candidateId}/contract-document
     *
     * Uploads the signed contract PDF on the Contrat step, which runs BEFORE completion
     * creates the employee profile — so the file is staged against the candidate and returned
     * as {url, name} for the draft to carry. Completion turns it into a document on the
     * profile (documentType CONTRACT_SIGNED).
     */
    @PostMapping(value = "/{candidateId}/contract-document",
                 consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public Map<String, String> uploadContractDocument(
            @PathVariable Long candidateId,
            @RequestParam("file") MultipartFile file) throws IOException {
        return onboardingService.stageContractDocument(candidateId, file);
    }

    /**
     * « Relancer l'IT » on a file locked by the IT gate: in-app reminder to the IT team,
     * at most once per 24 h per file (429 otherwise).
     */
    @PostMapping("/{candidateId}/it-reminder")
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public Map<String, Object> remindIt(@PathVariable Long candidateId, Authentication auth) {
        return onboardingService.remindIt(candidateId, actorId(auth));
    }

    @PostMapping("/{candidateId}/complete")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public CompletionResult completeProfile(
            @PathVariable Long candidateId,
            @Valid @RequestBody CompleteProfileRequest dto,
            Authentication auth) {
        return onboardingService.completeEmployeeProfile(candidateId, dto, actorId(auth));
    }

    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try { return Long.valueOf(auth.getPrincipal().toString()); }
        catch (NumberFormatException e) { return null; }
    }
}
