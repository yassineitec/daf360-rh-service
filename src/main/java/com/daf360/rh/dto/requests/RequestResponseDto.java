package com.daf360.rh.dto.requests;

import com.daf360.rh.domain.enums.RequestAction;
import com.daf360.rh.domain.enums.RequestStatus;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

@Data
public class RequestResponseDto {
    private Long                    id;
    private Long                    employeeProfileId;
    private Long                    requestTypeId;
    private String                  typeCode;
    private String                  typeDisplayNameFr;
    private String                  typeDisplayNameEn;
    private String                  employeeName;
    private Long                    paysId;
    private String                  paysName;
    /** `pays.english_label` — null when absent (the UI then shows `paysName`). */
    private String                  paysNameEn;
    private OffsetDateTime          submissionDate;
    private String                  submissionChannel;
    private RequestStatus           status;
    private Long                    assignedOfficerId;
    private String                  assignedOfficerName;
    private OffsetDateTime          resolutionDate;
    /** When HR took it in charge (« Prendre en charge », or the first decision). */
    private OffsetDateTime          takenInChargeAt;
    /** The decision's comment once decided, else the employee's message (older screens). */
    private String                  closureComment;
    /** What the employee wrote. */
    private String                  employeeMessage;
    /** Refusal reason or acceptance answer. */
    private String                  decisionComment;
    private String                  attachmentUrl;
    private OffsetDateTime          createdAt;
    private List<ApprovalSummaryDto> approvals;

    // ── What accepting does (request type settings, V167) ────────────────────
    private RequestAction           acceptanceAction;
    /** L1 = one approval, L2 = two different people. */
    private String                  approvalLevel;
    /** The document can be produced by the application; otherwise HR uploads a PDF. */
    private boolean                 canGenerateDocument;
    /** Languages it can be produced in (« fr », « en »). Only on the request page, null in lists. */
    private List<String>            documentLanguages;
    /** Old / requested / applied values. Only on the request page, null in lists. */
    private List<RequestFieldDto>   fields;
}
