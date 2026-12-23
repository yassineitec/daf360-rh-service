package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.CandidateStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * Maps [dbo].[candidates] in DAF360_HR.
 * Schema verified 2026-06-01 (23 columns).
 * FK_Candidate_Pays → pays, FK_Candidate_CreatedBy / AcceptedBy → Users.
 *
 * contract_type: CONTRACT_TYPE row id (copy of employment_type_id) — CK_Candidate_ContractType
 *                dropped by sql/2026-10-09_candidates_contract_type_id.sql.
 * CK_Candidate_Status:       PENDING | ACCEPTED | REJECTED | IT_IN_PROGRESS |
 *                            EMAIL_RECEIVED | HR_IN_PROGRESS | HIRED | ARCHIVED
 */
@Entity
@Table(name = "candidates")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Candidate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    @Column(name = "first_name", nullable = false, length = 100, columnDefinition = "nvarchar(100)")
    private String firstName;

    @Column(name = "last_name", nullable = false, length = 100, columnDefinition = "nvarchar(100)")
    private String lastName;

    @Column(name = "email_personal", nullable = false, length = 255)
    private String emailPersonal;

    @Column(name = "phone", length = 50)
    private String phone;

    @Column(name = "date_of_birth")
    private LocalDate dateOfBirth;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "nationality_id")
    private Nationality nationality;

    // No CIN / passport on a candidature (2026-11-25): both are captured once, at onboarding,
    // on the employee profile. candidates.national_id / passport_number are dropped by V139.

    /**
     * Candidate gender — canonical GENDER list value_code (MALE/FEMALE/OTHER/
     * UNSPECIFIED). Free-form string column with no DB constraint; kept canonical
     * on write via {@link com.daf360.rh.common.GenderNormalizer}. Flows through to
     * the employee profile at onboarding time. (V40)
     */
    @Column(name = "gender", length = 30)
    private String gender;

    @Column(name = "applied_position", length = 255, columnDefinition = "nvarchar(255)")
    private String appliedPosition;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "applied_grade_id")
    private Grade appliedGrade;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "applied_discipline_id")
    private Discipline appliedDiscipline;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private HrDepartment department;

    @Column(name = "expected_start_date")
    private LocalDate expectedStartDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private CandidateStatus status = CandidateStatus.PENDING;

    @Column(name = "rejection_reason", length = 500, columnDefinition = "nvarchar(500)")
    private String rejectionReason;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "accepted_by")
    private Long acceptedBy;

    @Column(name = "accepted_at", columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime acceptedAt;

    @Column(name = "created_at", nullable = false, updatable = false,
            columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime updatedAt;

    @Column(name = "notes", length = 1000, columnDefinition = "nvarchar(1000)")
    private String notes;

    // ── CV attachment ─────────────────────────────────────────────────────────
    /** Local filesystem path to the uploaded CV file. */
    @Column(name = "cv_path", length = 500)
    private String cvPath;

    /** Original filename as uploaded by the user (for display). */
    @Column(name = "cv_original_name", length = 255)
    private String cvOriginalName;

    @Column(name = "cv_uploaded_at", columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime cvUploadedAt;

    /**
     * SharePoint copy of the current CV (V166), written by CandidateCvMirror after the upload
     * commits; null = no copy yet. Reset on every new upload — the previous copy stays in
     * SharePoint, only this pointer moves.
     */
    @Column(name = "cv_sharepoint_path", length = 1000, columnDefinition = "nvarchar(1000)")
    private String cvSharepointPath;

    @Column(name = "recruitment_demand_id")
    private Long recruitmentDemandId;

    // ── Archiving (V137) ──────────────────────────────────────────────────────
    @Column(name = "archived_at", columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime archivedAt;

    /** Null when the system archived it (demand filled). */
    @Column(name = "archived_by")
    private Long archivedBy;

    /** POSITION_FILLED | DEMAND_CLOSED | MANUAL — see {@link #ARCHIVE_POSITION_FILLED}. */
    @Column(name = "archive_reason", length = 30)
    private String archiveReason;

    @Column(name = "archive_note", length = 500, columnDefinition = "nvarchar(500)")
    private String archiveNote;

    /** The status before archiving: an archived HIRED recruit still occupies its post. */
    @Column(name = "archived_from_status", length = 30)
    private String archivedFromStatus;

    public static final String ARCHIVE_POSITION_FILLED = "POSITION_FILLED";
    public static final String ARCHIVE_DEMAND_CLOSED   = "DEMAND_CLOSED";
    public static final String ARCHIVE_MANUAL          = "MANUAL";

    @Column(name = "employment_type_id")
    private Long employmentTypeId;

    /**
     * Copy of {@link #employmentTypeId} as text — the CONTRACT_TYPE row id, the same thing
     * employee_profiles.contract_type stores. Never set by hand: {@link #syncContractType}
     * mirrors employmentTypeId on every write, so the two cannot diverge.
     */
    @Setter(AccessLevel.NONE)
    @Column(name = "contract_type", length = 50)
    private String contractType;

    @PrePersist
    @PreUpdate
    void syncContractType() {
        contractType = employmentTypeId != null ? String.valueOf(employmentTypeId) : null;
    }

    /** Years of professional experience (V39). */
    @Column(name = "experience_years")
    private Integer experienceYears;

    /** Candidate location / city (V39). */
    @Column(name = "location", length = 150, columnDefinition = "nvarchar(150)")
    private String location;

    /** Net salary declared by the candidate (used for cost simulation). */
    @Column(name = "salaire_net_candidat", precision = 18, scale = 4)
    private BigDecimal salaireNetCandidat;

    /** Net salary as assessed by HR (used for cost simulation). */
    @Column(name = "salaire_net_rh", precision = 18, scale = 4)
    private BigDecimal salaireNetRh;

    // TODO: run migration: ALTER TABLE [dbo].[candidates] ADD fit_score INT NULL;
    // @Column(name = "fit_score") -- re-enable after migration
    @jakarta.persistence.Transient
    private Integer fitScore;
}
