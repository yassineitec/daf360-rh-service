package com.daf360.rh.dto.onboarding;

import lombok.Builder;
import lombok.Data;

@Data @Builder
public class CompletionResult {
    private Long employeeProfileId;
    private Long candidateId;
    private Long userId;
    private Long workflowInstanceId;
    private String ms365Email;
    private String message;
    /** The employee's contract; null when it could not be created — RH creates it from the Contrats tab. */
    private Long contractId;
    /** Its status right after creation (PERIODE_ESSAI, ACTIF, RECRUTEMENT when it starts later…). */
    private String contractStatusCode;
    private java.time.LocalDate contractStartDate;
    /** CDI / CDD / CIVP without its signed contract: it will not start until RH attaches it (V171). */
    private boolean contractAwaitingSignature;
    /** The agreed salary in payroll: SAVED, TO_CONFIRM, FAILED ({@code HiringSalaryTransfer}); null without a salary. */
    private String payrollSalaryStatus;
}
