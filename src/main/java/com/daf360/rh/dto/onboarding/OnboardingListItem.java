package com.daf360.rh.dto.onboarding;

import com.daf360.rh.domain.enums.CandidateStatus;
import com.daf360.rh.domain.enums.ItProvisioningStatus;
import lombok.Builder;
import lombok.Data;
import java.time.LocalDate;
import java.time.OffsetDateTime;

@Data @Builder
public class OnboardingListItem {
    private Long candidateId;
    private String candidateFullName;
    private String appliedPosition;
    private Long paysId;
    /** Entity name in French / English (`pays.french_label` / `english_label`). */
    private String paysLabel;
    private String paysLabelEn;
    private LocalDate expectedStartDate;
    private CandidateStatus candidateStatus;
    private String ms365Email;
    private ItProvisioningStatus itProvisioningStatus;
    private OffsetDateTime ms365EmailCreatedAt;
    private Long itProvisioningId;
    /** IT has not assigned the Microsoft 365 email yet: the file is locked (V163). */
    private boolean itBlocked;
    /**
     * Canonical GENDER value_code (MALE/FEMALE/OTHER/…), passed through so the list can
     * show a gendered avatar instead of initials. Nullable — the UI falls back to initials.
     */
    private String gender;
}
