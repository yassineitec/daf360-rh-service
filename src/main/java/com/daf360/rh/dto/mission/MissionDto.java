package com.daf360.rh.dto.mission;

import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * A mission as every screen reads it — « Gestion des missions », « Historique », « Frais des
 * missions », the finance queue and the employee's self-service card all take this one shape.
 *
 * The display names are resolved and inlined (employeeName, decidedByName…): the finance
 * frontend calls the RH API directly and has no users_ref replica of its own to join against.
 */
@Data
public class MissionDto {

    private Long id;
    private Long paysId;
    /** Pays de rattachement du collaborateur (libellé). */
    private String employeePaysName;

    private Long   employeeUserId;
    private String employeeName;
    /** Face of the employee (photo of their profile, else initials / gendered placeholder). */
    private Long employeeProfileId;
    private String employeePhotoUrl;
    private String employeeGender;
    private String employeeRoleName;

    private Long   createdBy;
    private String createdByName;

    private String    title;
    private String    details;
    private LocalDate startDate;
    private LocalDate endDate;
    /** Inclusive day count — computed, never stored. */
    private Integer   durationDays;

    private MissionScope scope;
    private Long         destinationPaysId;
    private String       countryLabel;
    private String       city;
    /** « Ville, Pays ». */
    private String       destinationLabel;

    private MissionStatus status;

    /** Dernière décision RH (validation / refus). */
    private Long           decidedBy;
    private String         decidedByName;
    private OffsetDateTime decidedAt;
    private String         decisionReason;

    /** Frais : NULL = « Non saisis ». */
    private MissionExpenseStatus expenseStatus;
    private String               expenseCurrency;
    /** Somme des lignes — calculée, jamais stockée. */
    private BigDecimal           expenseTotal;
    private Long                 expenseSubmittedBy;
    private String               expenseSubmittedByName;
    private OffsetDateTime       expenseSubmittedAt;
    /** Motif du dernier refus finance (historique EXPENSES PENDING_FINANCE → DRAFT). Détail seulement. */
    private String               lastFinanceRefusal;

    private Long           financeDecidedBy;
    private String         financeDecidedByName;
    private OffsetDateTime financeDecidedAt;
    private String         financeNotes;

    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;

    /** Detail only. */
    private List<MissionExpenseLineDto>  expenseLines;
    /** Detail only. */
    private List<MissionChangeDto>       changes;
    /** Detail only. */
    private List<MissionHistoryEntryDto> history;
}
