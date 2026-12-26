package com.daf360.rh.dto.lifecycle;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDate;

/** POST /api/hr/contracts/{id}/process — one process step (ContractProcessAction). */
@Data
public class ContractProcessRequest {

    @NotBlank
    private String action;

    /** NEW_MISSION: new end of mission. INTEGRATE: start of the CDI in the host entity. */
    private LocalDate date;

    private String commentaire;

    /** INTEGRATE — « accord explicite du collaborateur ». */
    private Boolean employeeConsent;

    /** INTEGRATE — « avenant CDI entité B » signed. */
    private Boolean avenantSigned;
}
