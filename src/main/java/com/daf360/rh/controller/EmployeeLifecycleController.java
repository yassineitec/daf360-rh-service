package com.daf360.rh.controller;

import com.daf360.rh.dto.lifecycle.*;
import com.daf360.rh.lifecycle.EmployeeLifecycleService;
import com.daf360.rh.lifecycle.LifecycleAlertJob;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class EmployeeLifecycleController {

    private final EmployeeLifecycleService lifecycleService;
    private final LifecycleAlertJob        alertJob;
    private final com.daf360.rh.lifecycle.ContractDecisionService decisionService;
    private final com.daf360.rh.lifecycle.ContractProcessService  processService;
    private final com.daf360.rh.lifecycle.ContractStartJob        startJob;
    private final com.daf360.rh.service.CdiSalaryTransfer         cdiSalaryTransfer;

    // ── Employee contracts ────────────────────────────────────────────────────

    @GetMapping("/api/hr/employees/{id}/contracts")
    public List<ContractListDto> getContracts(@PathVariable Long id) {
        return lifecycleService.getContractsForEmployee(id);
    }

    @PostMapping("/api/hr/employees/{id}/contracts")
    @ResponseStatus(HttpStatus.CREATED)
    public ContractDetailDto createContract(
            @PathVariable Long id,
            @Valid @RequestBody CreateContractRequest dto,
            Authentication auth) {
        dto.setEmployeeProfileId(id);
        return lifecycleService.createContract(dto, actorId(auth));
    }

    @GetMapping("/api/hr/employees/{id}/lifecycle-history")
    public List<ContractTransitionHistoryDto> getLifecycleHistory(@PathVariable Long id) {
        return lifecycleService.getEmployeeLifecycleHistory(id);
    }

    // ── Single contract operations ────────────────────────────────────────────

    @GetMapping("/api/hr/contracts/{id}")
    public ContractDetailDto getContract(@PathVariable Long id) {
        return lifecycleService.getContract(id);
    }

    @PostMapping("/api/hr/contracts/{id}/transition")
    public ContractDetailDto transition(
            @PathVariable Long id,
            @Valid @RequestBody TransitionRequest dto,
            Authentication auth) {
        return lifecycleService.transitionState(id, dto, actorId(auth));
    }

    @PostMapping("/api/hr/contracts/{id}/validate-trial")
    public ContractDetailDto validateTrial(
            @PathVariable Long id,
            @Valid @RequestBody ValidateTrialRequest dto,
            Authentication auth) {
        return lifecycleService.validateTrialPeriod(id, dto, actorId(auth));
    }

    @PostMapping("/api/hr/contracts/{id}/renew-cdd")
    public ContractDetailDto renewCDD(
            @PathVariable Long id,
            @Valid @RequestBody RenewCDDRequest dto,
            Authentication auth) {
        return lifecycleService.renewCDD(id, dto, actorId(auth));
    }

    @PostMapping("/api/hr/contracts/{id}/convert-to-cdi")
    @ResponseStatus(HttpStatus.CREATED)
    public ContractDetailDto convertToCDI(
            @PathVariable Long id,
            @Valid @RequestBody ConvertToCDIRequest dto,
            Authentication auth) {
        ContractDetailDto cdi = lifecycleService.convertToCDI(id, dto, actorId(auth));
        // The conversion is committed here: payroll being down must not undo it.
        cdi.setPayrollSalaryStatus(cdiSalaryTransfer.transfer(id, cdi, actorId(auth)));
        return cdi;
    }

    /** The choices offered on this contract's current deadline (end of trial / of contract). */
    @GetMapping("/api/hr/contracts/{id}/decisions")
    public ContractDecisionOptionsDto getDecisions(@PathVariable Long id) {
        return decisionService.getOptions(id);
    }

    @PostMapping("/api/hr/contracts/{id}/decide")
    public ContractDetailDto decide(
            @PathVariable Long id,
            @Valid @RequestBody ContractDecisionRequest dto,
            Authentication auth) {
        return decisionService.decide(id, dto, actorId(auth));
    }

    /**
     * A process step (start, signature, détachement return / integration / rupture, mission…).
     * The steps offered now are in each contract's {@code processActions}.
     */
    @PostMapping("/api/hr/contracts/{id}/process")
    public ContractDetailDto process(
            @PathVariable Long id,
            @Valid @RequestBody ContractProcessRequest dto,
            Authentication auth) {
        return processService.perform(id, dto, null, actorId(auth));
    }

    /**
     * Same, with the signed contract attached (part {@code file}): SIGN_CONTRACT, and
     * START_CONTRACT of a CDI / CDD / CIVP not signed yet ({@code requiresFile} on the option).
     */
    @PostMapping(value = "/api/hr/contracts/{id}/process", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ContractDetailDto processWithFile(
            @PathVariable Long id,
            @RequestParam String action,
            @RequestParam(required = false) String commentaire,
            @RequestPart("file") MultipartFile file,
            Authentication auth) {
        ContractProcessRequest dto = new ContractProcessRequest();
        dto.setAction(action);
        dto.setCommentaire(commentaire);
        return processService.perform(id, dto, file, actorId(auth));
    }

    @GetMapping("/api/hr/contracts/{id}/history")
    public List<ContractTransitionHistoryDto> getContractHistory(@PathVariable Long id) {
        return lifecycleService.getContractHistory(id);
    }

    // ── Alerts ────────────────────────────────────────────────────────────────

    @GetMapping("/api/hr/lifecycle/alerts")
    public List<LifecycleAlertDto> getAlerts(
            @RequestParam Long paysId,
            @RequestParam(required = false) Boolean acknowledged) {
        return lifecycleService.getAlerts(paysId, acknowledged);
    }

    @PostMapping("/api/hr/lifecycle/alerts/{id}/acknowledge")
    public LifecycleAlertDto acknowledgeAlert(
            @PathVariable Long id,
            Authentication auth) {
        return lifecycleService.acknowledgeAlert(id, actorId(auth));
    }

    /**
     * Runs the daily alert job now. Was open to any authenticated caller; it sends
     * notifications and e-mails to HR, so it takes the alert-management permission.
     * The job itself refuses to run twice at once ({@code ran=false} in the reply).
     */
    @PostMapping("/api/hr/lifecycle/alerts/process")
    @PreAuthorize("hasPermission(null, 'RH_MANAGE_ALERTS')")
    public LifecycleAlertJob.RunSummary triggerAlertJob() {
        // Same order as the nightly jobs: start the contracts whose date has come (07:30),
        // then compute the alerts (08:00) — a trial started today is announced today.
        int started = startJob.runNow();
        return alertJob.processLifecycleAlerts().withStarted(started);
    }

    // ── Config ────────────────────────────────────────────────────────────────

    @GetMapping("/api/hr/lifecycle/config")
    public ContractTypeConfigDto getConfig(
            @RequestParam Long paysId,
            @RequestParam String contractTypeCode) {
        return lifecycleService.getConfig(paysId, contractTypeCode);
    }

    /** The nature rows of one pays (fallbacks since V170; per-type rules: /type-configs). */
    @GetMapping("/api/hr/lifecycle/configs")
    public List<ContractTypeConfigDto> listConfigs(@RequestParam Long paysId) {
        return lifecycleService.listConfigs(paysId);
    }

    @PostMapping("/api/hr/lifecycle/configs")
    @ResponseStatus(HttpStatus.CREATED)
    public ContractTypeConfigDto createConfig(
            @RequestParam Long paysId,
            @RequestParam String contractTypeCode,
            @Valid @RequestBody(required = false) UpdateContractTypeConfigRequest dto,
            Authentication auth) {
        return lifecycleService.createConfig(paysId, contractTypeCode, dto, actorId(auth));
    }

    /**
     * V170 — the rules of every contract type of an entity (Listes configurables › Type de
     * contrat): the type's own row, or ({@code inherited}) what it follows today.
     */
    @GetMapping("/api/hr/lifecycle/type-configs")
    public List<ContractTypeConfigDto> listTypeConfigs(@RequestParam Long paysId) {
        return lifecycleService.listTypeConfigs(paysId);
    }

    /** Saves ONE contract type's rules in an entity (creates its row on the first save). */
    @PutMapping("/api/hr/lifecycle/type-configs/{typeId}")
    public ContractTypeConfigDto saveTypeConfig(
            @PathVariable Long typeId,
            @RequestParam Long paysId,
            @Valid @RequestBody UpdateContractTypeConfigRequest dto,
            Authentication auth) {
        return lifecycleService.saveTypeConfig(paysId, typeId, dto, actorId(auth));
    }

    @PatchMapping("/api/hr/lifecycle/config/{id}")
    public ContractTypeConfigDto updateConfig(
            @PathVariable Long id,
            @Valid @RequestBody UpdateContractTypeConfigRequest dto,
            Authentication auth) {
        return lifecycleService.updateConfig(id, dto, actorId(auth));
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try {
            return Long.valueOf(auth.getPrincipal().toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
