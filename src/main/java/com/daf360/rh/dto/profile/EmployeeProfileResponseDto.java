package com.daf360.rh.dto.profile;

import com.daf360.rh.domain.enums.LifecycleStatus;
import lombok.Data;

import java.time.LocalDate;
import java.time.OffsetDateTime;

@Data
public class EmployeeProfileResponseDto {

    private Long   id;
    private Long   userId;
    /**
     * The entity's id, not just its label.
     *
     * Every write the profile page makes on the employee's behalf needs it — creating a
     * contract, assigning a regime — and it was absent while `paysLabel` was present, so the
     * frontend's `EmployeeProfile.paysId` typed fine and was `undefined` at runtime. That is
     * what made POST /lifecycle/contracts reject `paysId: ne doit pas être nul`.
     */
    private Long   paysId;
    private String   paysLabel;
    private LifecycleStatus lifecycleStatus;

    // ── Identité ──────────────────────────────────────────────────────────────
    /** employee_profiles.payroll_matricule. Was Users.employee_id, which is NULL for
     *  every row in prod — the field rendered blank on the detail page for all 158
     *  profiles. Kept under the name `matricule` so the frontend binding is unchanged. */
    private String matricule;
    /** True when the caller holds HR_ADMIN_ROLES — the only permission allowed to set or
     *  change the matricule (EmployeeProfileService.applyPayrollMatricule). */
    private boolean canEditMatricule;
    private String fullName;   // Users.fullName

    // ── Contract ──────────────────────────────────────────────────────────
    private LocalDate hireDate;
    /** Code of the CONTRACT_TYPE list value (CDI…), resolved from {@link #contractTypeId}. */
    private String    contractType;
    /** configurable_list_values.id — what employee_profiles.contract_type stores. */
    private Long      contractTypeId;
    private LocalDate contractEndDate;
    private LocalDate probationEndDate;
    private Boolean   isOnProbation;

    // ── Position ──────────────────────────────────────────────────────────
    private Long   departmentId;
    private String department;
    private Long   gradeId;
    private String grade;
    private Long   disciplineId;
    private String discipline;
    private Long   nogLevelId;
    private String nogLevel;
    private Long   regimeTemplateId;
    /** The regime that APPLIES today (resolved), not the raw personal column. */
    private String regimeLabelFr;
    /** SEASONAL | EMPLOYEE_OVERRIDE | ROLE_ASSIGNMENT | DEFAULT — null when none is configured. */
    private String regimeAssignmentLevel;
    /** regimeTemplateId / start / end / reason: the personal assignment in force today, else the next one. */
    private LocalDate regimeStartDate;
    private LocalDate regimeEndDate;
    private String regimeReason;

    // ── Personal ──────────────────────────────────────────────────────────
    private LocalDate dateOfBirth;
    private String    gender;
    private Long      nationalityId;
    private String    nationality;
    private String    personalEmail;
    private String    phone;          // professionnel
    private String    personalPhone;  // personnel
    private String    personalAddress;
    private String    photoUrl;

    // ── Emergency contact ─────────────────────────────────────────────────
    private String emergencyContactName;
    private String emergencyContactRelation;
    private String emergencyContactPhone;

    // ── Sensitive — masked unless caller has HR_MANAGER / FINANCE_OFFICER ─
    private String nationalId;
    private String passportNumber;
    private Long   bankId;
    private String bankName;
    private String iban;
    private String bankAccountNumber;
    private String rib;
    private String socialSecurityNumber;
    private String taxId;
    /** True when iban, account, rib, social numbers and CNSS are masked (« •••• 5678 »): the
     *  employee reveals them with their document PIN (security/PinProtectedFields). */
    private Boolean sensitiveMasked;

    // ── Onboarding & administratif ────────────────────────────────────────────
    private String        cnssNumber;
    private java.time.LocalDate cnssAffiliationDate;
    private String        maritalStatus;
    private Integer       numberOfChildren;
    private Boolean       onboardingCompleted;
    private OffsetDateTime onboardingCompletedAt;

    // ── Salaires ──────────────────────────────────────────────────────────────
    private java.math.BigDecimal salaireNetCandidat;
    private java.math.BigDecimal salaireNetRh;
    /** The candidature this employee was hired from; null for a profile not created by recruitment. */
    private Long candidateId;

    // ── Audit ─────────────────────────────────────────────────────────────
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
