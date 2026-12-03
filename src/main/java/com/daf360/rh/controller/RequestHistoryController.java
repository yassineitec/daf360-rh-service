package com.daf360.rh.controller;

import com.daf360.rh.history.RequestHistoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The chronology shown in the detail of a congé, an autorisation or a télétravail (see
 * {@link RequestHistoryService}). Authenticated only: who may read which request is decided
 * per request by the service — the employee, its approvers, and the roles that see them all.
 */
@RestController
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class RequestHistoryController {

    private final RequestHistoryService service;

    @GetMapping("/api/hr/leave/{id}/historique")
    public List<RequestHistoryService.Entry> leave(@PathVariable Long id, Authentication auth) {
        return service.leave(id, auth);
    }

    @GetMapping("/api/hr/autorisations/{id}/historique")
    public List<RequestHistoryService.Entry> autorisation(@PathVariable Long id, Authentication auth) {
        return service.autorisation(id, auth);
    }

    @GetMapping("/api/hr/teletravail/{id}/historique")
    public List<RequestHistoryService.Entry> teletravail(@PathVariable Long id, Authentication auth) {
        return service.teletravail(id, auth);
    }
}
