package com.daf360.rh.controller;

import com.daf360.rh.dto.provisioning.*;
import com.daf360.rh.service.ItProvisioningService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/hr/it-provisioning")
@RequiredArgsConstructor
public class ItProvisioningController {

    private final ItProvisioningService provisioningService;
    private final com.daf360.rh.history.ItProvisioningActivityService activityService;

    @GetMapping("/pending")
    @PreAuthorize("hasPermission(null, 'IT_PROVISIONING')")
    public List<ProvisioningListItem> getPendingList(
            // Drapeaux de la navbar : paysId=179,64 (absent = tout le périmètre du rôle).
            @RequestParam(required = false) List<Long> paysId) {
        return provisioningService.getPendingList(paysId);
    }

    @GetMapping("/all")
    @PreAuthorize("hasPermission(null, 'IT_PROVISIONING')")
    public List<ProvisioningListItem> getAllList(
            // Drapeaux de la navbar : paysId=179,64 (absent = tout le périmètre du rôle).
            @RequestParam(required = false) List<Long> paysId) {
        return provisioningService.getAllList(paysId);
    }

    /** « Activité » panel of the file. */
    @GetMapping("/{id}/historique")
    @PreAuthorize("hasPermission(null, 'IT_PROVISIONING')")
    public java.util.List<com.daf360.rh.history.ProfileHistoryService.Entry> activity(@PathVariable Long id) {
        provisioningService.requireInScope(id);   // review RH-013: the caller's entities only
        return activityService.getActivity(id);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasPermission(null, 'IT_PROVISIONING')")
    public ProvisioningResponse getOne(@PathVariable Long id) {
        return provisioningService.getProvisioning(id);
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasPermission(null, 'IT_PROVISIONING')")
    public ProvisioningResponse update(@PathVariable Long id,
                                       @Valid @RequestBody UpdateProvisioningRequest request,
                                       Authentication auth) {
        return provisioningService.updateProvisioning(id, request, actorId(auth));
    }

    @PostMapping("/{id}/submit-email")
    @PreAuthorize("hasPermission(null, 'IT_PROVISIONING')")
    public ProvisioningResponse submitEmail(@PathVariable Long id,
                                            @Valid @RequestBody SubmitEmailRequest request,
                                            Authentication auth) {
        return provisioningService.submitEmail(id, request.getMs365Email(), actorId(auth));
    }

    @PostMapping("/{id}/complete")
    @PreAuthorize("hasPermission(null, 'IT_PROVISIONING')")
    public ProvisioningResponse complete(@PathVariable Long id, Authentication auth) {
        return provisioningService.completeProvisioning(id, actorId(auth));
    }

    /** JWT sub = String.valueOf(userId) — see portal JwtTokenService. */
    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try {
            return Long.valueOf(auth.getPrincipal().toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
