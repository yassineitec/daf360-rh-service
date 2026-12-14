package com.daf360.rh.controller;

import com.daf360.rh.dto.contract.*;
import com.daf360.rh.service.ContractHistoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class ContractHistoryController {

    private final ContractHistoryService service;
    private final com.daf360.rh.security.ProfileAccess profileAccess;

    // ── TypeContrat reference ─────────────────────────────────────────────────

    @GetMapping("/api/hr/ref/type-contrat")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<List<TypeContratDto>> getTypeContrats() {
        return ResponseEntity.ok(service.getAllTypeContrats());
    }

    @PostMapping("/api/hr/ref/type-contrat")
    @PreAuthorize("hasPermission(null,'ADMIN_LISTS')")
    public ResponseEntity<TypeContratDto> createTypeContrat(@RequestBody TypeContratDto req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createTypeContrat(req));
    }

    @DeleteMapping("/api/hr/ref/type-contrat/{id}")
    @PreAuthorize("hasPermission(null,'ADMIN_LISTS')")
    public ResponseEntity<Void> deleteTypeContrat(@PathVariable Long id) {
        service.deleteTypeContrat(id);
        return ResponseEntity.noContent().build();
    }

    // ── Contract history ──────────────────────────────────────────────────────

    // Contrats tab — the contract codes (review RH-002, ProfileAccess.CONTRACTS);
    // also the employee on their own dossier (shell « Mon profil »).
    // The net salary of each entry: Rémunération readers or the employee themself (review RH-002).
    @GetMapping("/api/hr/profiles/{profileId}/contrats")
    @PreAuthorize("@profileAccess.canReadOwnContracts(#profileId, authentication)")
    public ResponseEntity<List<ContractHistoryDto>> getHistory(@PathVariable Long profileId,
                                                               Authentication auth) {
        List<ContractHistoryDto> rows = service.getHistory(profileId);
        if (!canSeeSalary(profileId, auth)) rows.forEach(r -> r.setSalaireNet(null));
        return ResponseEntity.ok(rows);
    }

    @GetMapping("/api/hr/profiles/{profileId}/contrats/actif")
    @PreAuthorize("@profileAccess.canReadOwnContracts(#profileId, authentication)")
    public ResponseEntity<ContractHistoryDto> getActiveContract(@PathVariable Long profileId,
                                                                Authentication auth) {
        ContractHistoryDto active = service.getActiveContract(profileId);
        if (active == null) return ResponseEntity.noContent().build();
        if (!canSeeSalary(profileId, auth)) active.setSalaireNet(null);
        return ResponseEntity.ok(active);
    }

    private boolean canSeeSalary(Long profileId, Authentication auth) {
        return profileAccess.canReadSalary(auth) || profileAccess.isOwnProfile(profileId, auth);
    }

    // Written by « Nouveau contrat » right after the lifecycle contract — same code
    // (RH_CREATE_CONTRACT, review RH-002).
    @PostMapping("/api/hr/profiles/{profileId}/contrats")
    @PreAuthorize("hasAuthority('RH_CREATE_CONTRACT')")
    public ResponseEntity<ContractHistoryDto> addContract(
            @PathVariable Long profileId,
            @Valid @RequestBody CreateContractRequest req,
            Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.addContract(profileId, req, auth));
    }
}
