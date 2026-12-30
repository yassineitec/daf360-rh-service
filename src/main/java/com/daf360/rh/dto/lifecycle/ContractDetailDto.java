package com.daf360.rh.dto.lifecycle;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

@Data
@Builder
public class ContractDetailDto {

    private Long id;
    private Long employeeProfileId;
    private Long paysId;

    /** Lifecycle nature (CDI, CDD, CIVP, STAGE, FREELANCE, DETACHEMENT) — what the rules key on. */
    private String contractTypeCode;

    /** configurable_list_values.id of the CONTRACT_TYPE value — what employee_contracts stores. */
    private Long contractTypeId;

    /** The CONTRACT_TYPE value's label (« contrat », « CDI — Durée indéterminée »…). */
    private String contractTypeLabel;
    private String currentStatusCode;

    private LocalDate dateDebut;
    private LocalDate dateFinPrevue;
    private LocalDate dateFinReelle;
    private LocalDate dateFinPeriodeEssai;
    private Boolean periodeEssaiRenouvelee;
    private LocalDate dateFinPeRenouvellement;

    /**
     * Préavis frozen on this contract (V69), in calendar days; null on contracts created
     * before it existed. `noticePeriodSource` says where it came from so the UI can render
     * "30 j (défaut du grade)" rather than an unexplained number.
     */
    private Integer noticePeriodDays;
    /** GRADE_DEFAULT | NEGOTIATED | MANUAL */
    private String noticePeriodSource;

    private String endReasonCode;
    private String endNotes;
    private String referenceContrat;

    // CIVP
    private String civpAnetiReference;
    private LocalDate civpConventionDate;

    // STAGE
    private String stageEcole;
    private Long stageTuteurId;
    private Boolean stageConventionSignee;

    // FREELANCE
    private BigDecimal freelanceTjm;
    private String freelanceDevise;
    private String freelanceSociete;

    // DETACHEMENT
    private Long detachementEntiteOrigineId;
    private Long detachementEntiteAccueilId;
    private LocalDate detachementRetourPrevu;
    /** The contract a détachement is attached to (V169). */
    private Long detachementOrigineContractId;

    // CDD
    private Integer cddRenouvellementCount;
    private Long cddContratParentId;
    private Long avenantParentId;

    /** CDI / CDD / CIVP not started yet and without its signed contract (V171). */
    private boolean awaitingSignature;
    /** Answer to a conversion only: the validated CDI salary in payroll ({@code CdiSalaryTransfer}). */
    private String payrollSalaryStatus;
    private Boolean isActive;
    private Boolean isArchived;
    private Boolean dossierLocked;
    private Long createdBy;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
