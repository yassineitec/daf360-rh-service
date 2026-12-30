package com.daf360.rh.service;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.EmployeeRequest;
import com.daf360.rh.domain.RequestApproval;
import com.daf360.rh.domain.RequestTypeCatalog;
import com.daf360.rh.domain.enums.RequestAction;
import com.daf360.rh.domain.enums.RequestCategory;
import com.daf360.rh.domain.enums.RequestStatus;
import com.daf360.rh.dto.requests.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.*;
import com.daf360.rh.requests.FieldChange;
import com.daf360.rh.requests.RequestField;
import com.daf360.rh.requests.RequestFieldService;
import com.daf360.rh.requests.RequestTypeRules;
import com.daf360.rh.service.pdf.PdfDocumentService;
import com.daf360.rh.service.pdf.PdfGenerationException;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Employee self-service requests, from filing to closing (/rh/requests).
 *
 *   SUBMITTED ──take charge──▶ IN_REVIEW ──accept──▶ APPROVED
 *                                  │  └─(two approvals)─▶ PENDING_L2 ──accept, someone else──▶ APPROVED
 *                                  └──refuse (at any step, with a reason)──▶ REJECTED
 *
 * Accepting DOES the work (V167): the profile is updated, the document generated or filed, the
 * answer recorded — in the decision's transaction. If it fails the request stays open and the
 * officer sees why. What accepting does is set per request type (RequestTypeRules).
 *
 * Every step is written to audit_log in the same transaction as the step itself.
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class EmployeeRequestService {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final List<RequestStatus> OPEN_STATUSES =
            List.of(RequestStatus.SUBMITTED, RequestStatus.IN_REVIEW, RequestStatus.PENDING_L2);
    /** Les demandes qui ont une réponse — l'historique /rh/requests-history. */
    private static final List<RequestStatus> DECIDED_STATUSES =
            List.of(RequestStatus.APPROVED, RequestStatus.REJECTED, RequestStatus.CANCELLED);

    private final EmployeeRequestRepository    requestRepo;
    private final RequestApprovalRepository    approvalRepo;
    private final RequestTypeCatalogRepository typeRepo;
    private final EmployeeProfileRepository    profileRepo;
    private final PdfDocumentService           pdfDocumentService;
    private final NotificationService          notificationService;
    private final NotificationRoutingService   notificationRoutingService;
    private final AuditService                 auditService;
    private final JdbcTemplate                 jdbc;
    /** Recherche par nom des écrans RH (→ ids de profils), appliquée par la base. */
    private final EmployeeNameSearch           nameSearch;
    private final com.daf360.rh.security.TenantService tenantService;
    private final com.daf360.rh.service.photo.PendingPhotoStore pendingPhotos;
    private final EmployeeProfileService       profileService;
    private final RequestFieldService          fieldService;

    // ── Submit ────────────────────────────────────────────────────────────────

    /**
     * Employee submits a new request.
     * Rules: for oneself only (the caller is the token's user, not the profileId sent), and one
     * open request of the same type at a time.
     */
    public RequestResponseDto submitRequest(Long profileId, RequestSubmitDto dto, Authentication auth) {
        EmployeeProfile profile = findProfileOrThrow(profileId);
        Long me = callerUserId(auth);
        if (me == null || !me.equals(profile.getUserId())) {
            throw new AppException(ErrorCode.FORBIDDEN, "Vous ne pouvez déposer une demande que pour vous-même.");
        }
        RequestTypeCatalog type = findTypeOrThrow(dto.getTypeId());

        // Duplicate guard
        if (requestRepo.existsByEmployeeProfileIdAndRequestTypeIdAndStatusIn(
                profileId, dto.getTypeId(), OPEN_STATUSES)) {
            throw new AppException(ErrorCode.REQUEST_DUPLICATE,
                    "Une demande de type " + type.getTypeCode() + " est déjà en cours");
        }

        List<FieldChange> proposed = proposedChanges(profile, type, dto.getChanges());

        OffsetDateTime now = OffsetDateTime.now(PARIS);
        EmployeeRequest request = EmployeeRequest.builder()
                .employeeProfileId(profileId)
                .requestTypeId(type.getId())
                .paysId(profile.getPaysId())
                .submissionDate(now)
                .submissionChannel("WEB")
                .status(RequestStatus.SUBMITTED)
                .attachmentUrl(dto.getAttachmentUrl())
                .closureComment(dto.getComment())
                .fieldChanges(FieldChange.write(proposed))
                .createdAt(now)
                .build();

        EmployeeRequest saved = requestRepo.save(request);

        // Notify HR manager
        afterCommit(() -> notificationService.sendToHrManager(
                "Nouvelle demande #" + saved.getId(),
                "Demande " + type.getDisplayNameFr() + " soumise par profileId=" + profileId
                + "\nSLA: " + type.getDefaultSlaDays() + " jour(s)"));
        notifyHr("REQUEST_SUBMITTED", saved, type, me, null, Map.of());
        warnFrequentBankRequests(saved, type, me, now);

        auditService.logInTransaction(actorId(auth), "SUBMIT_REQUEST", "EmployeeRequest", saved.getId(),
                null, type.getTypeCode());
        return toDetail(saved, type, auth);
    }

    /** More than two bank requests in 30 days: whoever gives the second approval should know. */
    private void warnFrequentBankRequests(EmployeeRequest request, RequestTypeCatalog type, Long me, OffsetDateTime now) {
        if (type.getCategory() != RequestCategory.BANK_DETAILS) return;
        long count = requestRepo.countBankDetailRequestsSince(request.getEmployeeProfileId(), now.minusDays(30));
        if (count <= 2) return;
        notifyHr("REQUEST_BANK_FREQUENCY", request, type, me, null, Map.of("count", String.valueOf(count)));
        String msg = "ALERTE — profileId=" + request.getEmployeeProfileId()
                + " a soumis " + count + " demandes BANK_DETAILS ces 30 derniers jours.";
        afterCommit(() -> {
            notificationService.sendToHrManager("⚠ Fréquence BANK_DETAILS élevée", msg);
            notificationService.sendToFinance("⚠ Contrôle BANK_DETAILS requis", msg);
        });
    }

    /** The employee's new values, checked; those identical to the profile are left out. */
    private List<FieldChange> proposedChanges(EmployeeProfile profile, RequestTypeCatalog type,
                                              Map<String, String> input) {
        if (input == null || input.isEmpty()) return List.of();
        List<FieldChange> out = new ArrayList<>();
        fieldService.check(profile, RequestTypeRules.fieldsOf(type), input).forEach((f, v) -> {
            String current = f.read(profile);
            if (!v.text().equals(current)) {
                out.add(new FieldChange(f.code(), current, v.text(), v.ref(), null, null, null));
            }
        });
        if (out.isEmpty()) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Aucune nouvelle valeur : les informations saisies sont celles du dossier.");
        }
        return out;
    }

    // ── Take in charge ────────────────────────────────────────────────────────

    /**
     * « Prendre en charge »: the caller becomes the officer of the request, which moves to
     * IN_REVIEW — from then on the employee can no longer cancel it. A colleague may take it over;
     * both moves are logged. Nothing is decided here.
     */
    public RequestResponseDto takeCharge(Long requestId, Authentication auth) {
        EmployeeRequest request = lockForDecision(requestId, auth);
        requireAuthority(auth, HR_DESK);
        if (request.getStatus() != RequestStatus.SUBMITTED && request.getStatus() != RequestStatus.IN_REVIEW) {
            throw wrongStatus(request);
        }
        RequestTypeCatalog type = findTypeOrThrow(request.getRequestTypeId());
        boolean first = request.getStatus() == RequestStatus.SUBMITTED;
        Long replaced = assignTo(request, callerUserId(auth), auth);
        EmployeeRequest saved = requestRepo.save(request);
        if (first) notifyTakenInCharge(saved, type, auth);
        notifyReplaced(saved, type, replaced, auth);
        return toDetail(saved, type, auth);
    }

    /** Returns the colleague the request was taken from, null when there was none. */
    private Long assignTo(EmployeeRequest request, Long officer, Authentication auth) {
        Long previous = request.getAssignedOfficerId();
        if (request.getStatus() == RequestStatus.IN_REVIEW && officer.equals(previous)) return null;
        OffsetDateTime now = OffsetDateTime.now(PARIS);
        boolean takenOver = request.getStatus() == RequestStatus.IN_REVIEW && previous != null;
        if (takenOver) {
            auditService.logInTransaction(actorId(auth), "TAKE_OVER_REQUEST", "EmployeeRequest", request.getId(),
                    previous.toString(), officer.toString());
        } else {
            auditService.logInTransaction(actorId(auth), "TAKE_CHARGE_REQUEST", "EmployeeRequest", request.getId(),
                    request.getStatus().name(), RequestStatus.IN_REVIEW.name());
        }
        request.setStatus(RequestStatus.IN_REVIEW);
        request.setAssignedOfficerId(officer);
        request.setTakenInChargeAt(now);
        request.setUpdatedAt(now);
        return takenOver ? previous : null;
    }

    // ── Process ───────────────────────────────────────────────────────────────

    /**
     * Accept or refuse. Deciding without « Prendre en charge » first assigns the request to the
     * caller. The officer is always the token's user; the officerId of older clients is ignored.
     *
     * @param file optional PDF: the document itself (PROVIDE_DOCUMENT) or an attachment (REPLY)
     */
    public RequestResponseDto processRequest(Long requestId, RequestProcessDto dto, MultipartFile file,
                                             Authentication auth) {
        EmployeeRequest request = lockForDecision(requestId, auth);
        RequestTypeCatalog type = findTypeOrThrow(request.getRequestTypeId());
        if (!OPEN_STATUSES.contains(request.getStatus())) throw wrongStatus(request);

        Long officer = callerUserId(auth);
        boolean second = request.getStatus() == RequestStatus.PENDING_L2;
        requireAuthority(auth, second ? RequestFieldService.APPROVE_SENSITIVE : HR_DESK);
        if (second && approvalRepo.findByEmployeeRequestIdOrderByDecisionDate(requestId).stream()
                .anyMatch(a -> "APPROVED".equals(a.getDecision()) && officer.equals(a.getApproverId()))) {
            throw new AppException(ErrorCode.REQUEST_FOUR_EYES);
        }

        boolean approved = "APPROVED".equals(dto.getDecision());
        String comment = blankToNull(dto.getComment());
        if (!approved && comment == null) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Le motif du refus est obligatoire.");
        }
        if (!approved && file != null) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Un refus ne porte pas de document.");
        }

        boolean first = request.getStatus() == RequestStatus.SUBMITTED;
        Long replaced = second ? null : assignTo(request, officer, auth);
        String before = request.getStatus().name();
        boolean toSecond = approved && !second && RequestTypeRules.needsSecondApproval(type);

        if (approved) accept(request, type, dto, comment, file, !toSecond, auth);

        OffsetDateTime now = OffsetDateTime.now(PARIS);
        approvalRepo.save(RequestApproval.builder()
                .employeeRequestId(requestId)
                .level(second ? "L2" : "L1")
                .approverId(officer)
                .decision(approved ? "APPROVED" : "REJECTED")
                .comment(comment)
                .decisionDate(now)
                .build());

        request.setStatus(toSecond ? RequestStatus.PENDING_L2 : approved ? RequestStatus.APPROVED : RequestStatus.REJECTED);
        request.setUpdatedAt(now);
        if (!toSecond) {
            request.setResolutionDate(now);
            request.setDecisionComment(comment);
        }
        EmployeeRequest saved = requestRepo.save(request);
        auditService.logInTransaction(actorId(auth), "PROCESS_REQUEST_" + (approved ? "APPROVED" : "REJECTED"),
                "EmployeeRequest", requestId, before, saved.getStatus().name());

        notifyReplaced(saved, type, replaced, auth);
        if (toSecond) {
            // Still open, and the employee can no longer cancel it: same news as « Prendre en charge ».
            if (first) notifyTakenInCharge(saved, type, auth);
            notifyHr("REQUEST_SECOND_APPROVAL", saved, type, officer, null, Map.of("officer", nameOf(officer)));
            afterCommit(() -> notificationService.sendToFinance(
                    "Validation L2 requise — demande #" + requestId,
                    "La demande " + type.getDisplayNameFr() + " de profileId="
                    + request.getEmployeeProfileId() + " nécessite votre validation."));
        } else {
            if (!approved) deletePendingPhotoOnCommit(request);   // a refused photo is not kept
            notifyRequester(saved, type, approved ? "REQUEST_APPROVED" : "REQUEST_REJECTED", Map.of(
                    "comment", comment == null ? "" : comment,
                    "answer", comment == null ? "" : "Réponse : " + comment));
        }
        return toDetail(saved, type, auth);
    }

    /**
     * Does what the type says. {@code last} = false on the first of two approvals: the values are
     * checked and kept, nothing is written yet.
     */
    private void accept(EmployeeRequest request, RequestTypeCatalog type, RequestProcessDto dto, String comment,
                        MultipartFile file, boolean last, Authentication auth) {
        RequestAction action = actionOf(request, type);
        if (file != null && (!last || action == RequestAction.UPDATE_PROFILE)) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    last ? "Cette demande ne porte pas de document." : "Le document se joint à la seconde validation.");
        }
        switch (action) {
            case UPDATE_PROFILE -> {
                if (RequestTypeRules.fieldsOf(type).contains(RequestField.PHOTO)) {
                    if (last) applyPhoto(request, auth);
                } else {
                    acceptFields(request, type, dto, last, auth);
                }
            }
            case PROVIDE_DOCUMENT -> { if (last) provideDocument(request, type, dto, file, auth); }
            case REPLY -> {
                if (comment == null) {
                    throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Écrivez la réponse au salarié avant d'accepter.");
                }
                if (file != null) fileDocument(request, type, file, auth);
            }
        }
    }

    private void acceptFields(EmployeeRequest request, RequestTypeCatalog type, RequestProcessDto dto,
                              boolean last, Authentication auth) {
        EmployeeProfile profile = findProfileOrThrow(request.getEmployeeProfileId());
        List<FieldChange> stored = FieldChange.parse(request.getFieldChanges());
        boolean second = request.getStatus() == RequestStatus.PENDING_L2;
        boolean kept = stored.stream().anyMatch(c -> c.applied() != null);
        List<RequestField> allowed = fieldsOf(request, type);

        List<FieldChange> accepted;
        if (second && kept) {
            // The second approver confirms what the first one checked: changing it here would
            // leave the new value seen by one person only.
            if (dto.getChanges() != null && !dto.getChanges().isEmpty()) {
                throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                        "La seconde validation porte sur les valeurs déjà vérifiées : refusez la demande si elles sont fausses.");
            }
            accepted = stored;
        } else {
            if (allowed.stream().anyMatch(RequestField::sensitive)
                    && fieldService.visibility(profile, auth) != RequestFieldService.Visibility.CLEAR) {
                throw new AppException(ErrorCode.FORBIDDEN,
                        "Il faut pouvoir lire les données bancaires du salarié pour valider cette demande.");
            }
            Map<String, String> input = dto.getChanges() != null ? dto.getChanges() : requestedValues(stored);
            Map<RequestField, RequestFieldService.Value> values = fieldService.check(profile, allowed, input);
            if (values.isEmpty()) {
                throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                        "Saisissez la nouvelle valeur avant d'accepter la demande.");
            }
            accepted = merge(stored, values, profile);
        }
        if (last) {
            accepted = fieldService.apply(request.getEmployeeProfileId(), accepted, actorId(auth),
                    "Demande #" + request.getId() + " — " + type.getDisplayNameFr());
        }
        request.setFieldChanges(FieldChange.write(accepted));
    }

    private static Map<String, String> requestedValues(List<FieldChange> stored) {
        Map<String, String> m = new HashMap<>();
        stored.forEach(c -> m.put(c.field(), c.requestedRef() != null ? c.requestedRef() : c.requested()));
        return m;
    }

    /** What was asked + what HR keeps. A requested field HR leaves out stays, without applied value. */
    private static List<FieldChange> merge(List<FieldChange> stored, Map<RequestField, RequestFieldService.Value> values,
                                           EmployeeProfile profile) {
        List<FieldChange> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (FieldChange c : stored) {
            seen.add(c.field());
            RequestField f = RequestField.byCode(c.field()).orElse(null);
            RequestFieldService.Value v = f == null ? null : values.get(f);
            out.add(new FieldChange(c.field(), c.submittedBefore(), c.requested(), c.requestedRef(),
                    f == null ? null : f.read(profile), v == null ? null : v.text(), v == null ? null : v.ref()));
        }
        values.forEach((f, v) -> {
            if (!seen.contains(f.code())) {
                out.add(new FieldChange(f.code(), null, null, null, f.read(profile), v.text(), v.ref()));
            }
        });
        return out;
    }

    private void applyPhoto(EmployeeRequest request, Authentication auth) {
        // Kept on disk so the request still shows what was approved.
        Long profileId = request.getEmployeeProfileId();
        var photo = pendingPhotos.read(profileId, request.getAttachmentUrl()).orElseThrow(() ->
                new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                        "La photo proposée est introuvable : la demande ne peut pas être approuvée."));
        profileService.applyApprovedPhoto(profileId, photo.bytes(), photo.ext(), actorId(auth));
    }

    private void provideDocument(EmployeeRequest request, RequestTypeCatalog type, RequestProcessDto dto,
                                 MultipartFile file, Authentication auth) {
        if (file != null) {
            fileDocument(request, type, file, auth);
            return;
        }
        // Already produced for this request before the decision: nothing more to create.
        if (pdfDocumentService.findByRequest(request.getId()).isPresent()) return;
        if (!PdfDocumentService.canGenerate(type.getTypeCode())) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Ce document n'est pas généré par l'application : joignez le PDF pour accepter la demande.");
        }
        try {
            var doc = pdfDocumentService.generateForRequest(type.getTypeCode(), request.getEmployeeProfileId(),
                    request.getId(), callerUserId(auth), dto.getLang() == null ? "fr" : dto.getLang());
            deleteFileOnRollback(doc.getFileUrl());
        } catch (PdfGenerationException e) {
            throw generationFailed(request.getId(), e);
        }
    }

    private void fileDocument(EmployeeRequest request, RequestTypeCatalog type, MultipartFile file, Authentication auth) {
        try {
            var doc = pdfDocumentService.saveUploadedForRequest(type.getTypeCode(), request.getEmployeeProfileId(),
                    request.getId(), callerUserId(auth), pdfBytes(file));
            deleteFileOnRollback(doc.getFileUrl());
        } catch (PdfGenerationException e) {
            log.error("Document of request {} not stored: {}", request.getId(), e.getMessage());
            throw new AppException(ErrorCode.DOCUMENT_GENERATION_FAILED,
                    "Le document n'a pas pu être enregistré. La demande reste ouverte.");
        }
    }

    /** PDF only: every screen that opens these documents reads them as PDF. */
    private static byte[] pdfBytes(MultipartFile file) {
        if (file.getSize() > MAX_PDF_BYTES) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Document trop volumineux. Taille maximale : 10 Mo.");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Le document n'a pas pu être lu.");
        }
        if (bytes.length < 5 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D' || bytes[3] != 'F') {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Le document doit être un PDF.");
        }
        return bytes;
    }

    private static AppException generationFailed(Long requestId, Exception e) {
        log.error("Document of request {} not generated: {}", requestId, e.getMessage());
        return new AppException(ErrorCode.DOCUMENT_GENERATION_FAILED,
                "Le document n'a pas pu être généré. La demande reste ouverte : réessayez ou joignez un PDF.");
    }

    /** The document as it would be generated, for the officer to check before accepting. Saves nothing. */
    @Transactional(readOnly = true)
    public byte[] previewDocument(Long requestId, String lang, Authentication auth) {
        EmployeeRequest request = findRequestOrThrow(requestId);
        requireDecidable(request, auth);
        requireAuthority(auth, HR_DESK);
        if (!OPEN_STATUSES.contains(request.getStatus())) throw wrongStatus(request);
        RequestTypeCatalog type = findTypeOrThrow(request.getRequestTypeId());
        if (actionOf(request, type) != RequestAction.PROVIDE_DOCUMENT) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Cette demande ne porte pas de document.");
        }
        try {
            return pdfDocumentService.previewForRequest(type.getTypeCode(), request.getEmployeeProfileId(),
                    "en".equalsIgnoreCase(lang) ? "en" : "fr");
        } catch (PdfGenerationException e) {
            throw generationFailed(requestId, e);
        }
    }

    /** One document of a request, for whoever may see it — the employee once it is accepted. */
    @Transactional(readOnly = true)
    public byte[] documentFile(Long requestId, Long documentId, Authentication auth) {
        requireReadable(requestId, auth);
        if (!documentsVisible(requestId, auth)
                || !Objects.equals(pdfDocumentService.requestOf(documentId), requestId)) {
            throw new AppException(ErrorCode.NOT_FOUND, "Document introuvable: " + documentId);
        }
        try {
            return pdfDocumentService.downloadDocument(documentId);
        } catch (PdfGenerationException e) {
            throw new AppException(ErrorCode.NOT_FOUND, "Le fichier de ce document est introuvable.");
        }
    }

    /** The employee sees the documents of an accepted request only, never a draft. */
    @Transactional(readOnly = true)
    public boolean documentsVisible(Long requestId, Authentication auth) {
        EmployeeRequest r = findRequestOrThrow(requestId);
        return r.getStatus() == RequestStatus.APPROVED || !isRequester(r, auth);
    }

    // ── Notifications (rules, recipients and texts: Administration › Notifications) ──

    private void notifyTakenInCharge(EmployeeRequest request, RequestTypeCatalog type, Authentication auth) {
        notifyRequester(request, type, "REQUEST_TAKEN_IN_CHARGE", Map.of("officer", nameOf(callerUserId(auth))));
    }

    private void notifyReplaced(EmployeeRequest request, RequestTypeCatalog type, Long replaced, Authentication auth) {
        if (replaced == null) return;
        Long officer = callerUserId(auth);
        notifyHr("REQUEST_TAKEN_OVER", request, type, officer, replaced, Map.of("officer", nameOf(officer)));
    }

    /** To the employee: opens the request in their Self-Service, /rh/requests is closed to them. */
    private void notifyRequester(EmployeeRequest request, RequestTypeCatalog type, String event, Map<String, String> vars) {
        dispatch(event, request, type, null, requesterOf(request), null,
                "/home/self-service?tab=my-requests&request=" + request.getId(), vars);
    }

    /** To HR: opens /rh/requests/{id}. Never sent to the employee the request belongs to. */
    private void notifyHr(String event, EmployeeRequest request, RequestTypeCatalog type, Long actor, Long subject,
                        Map<String, String> vars) {
        dispatch(event, request, type, actor, subject, requesterOf(request), null, vars);
    }

    /** Sent once the step is saved: a step that fails announces nothing. */
    private void dispatch(String event, EmployeeRequest request, RequestTypeCatalog type, Long actor, Long subject,
                          Long excluded, String link, Map<String, String> vars) {
        Map<String, String> all = new HashMap<>(vars);
        all.put("requestType", type.getDisplayNameFr());
        all.put("requestId", String.valueOf(request.getId()));
        String employee = resolveEmployeeName(request.getEmployeeProfileId());
        all.put("employee", employee == null ? "Un collaborateur" : employee);
        notificationRoutingService.dispatchAfterCommit(RoutingContext.builder()
                .eventCode(event)
                .paysId(request.getPaysId())
                .actorUserId(actor)
                .subjectUserId(subject)
                .excludedUserId(excluded)
                .entityType(NotificationEntityType.REQUEST)
                .entityId(request.getId())
                .link(link)
                .templateVars(all)
                .build());
    }

    private Long requesterOf(EmployeeRequest request) {
        return profileRepo.findById(request.getEmployeeProfileId()).map(EmployeeProfile::getUserId).orElse(null);
    }

    private String nameOf(Long userId) {
        String name = resolveOfficerName(userId);
        return name == null ? "Un responsable RH" : name;
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }

    // ── Who may decide ────────────────────────────────────────────────────────

    /** The request, locked: two officers deciding at the same time get one decision. */
    private EmployeeRequest lockForDecision(Long requestId, Authentication auth) {
        EmployeeRequest request = requestRepo.findByIdForUpdate(requestId).orElseThrow(() ->
                new AppException(ErrorCode.REQUEST_NOT_FOUND, "Demande introuvable: id=" + requestId));
        requireDecidable(request, auth);
        return request;
    }

    /** Review RH-017: a request of the caller's entities, and never their own. */
    private void requireDecidable(EmployeeRequest request, Authentication auth) {
        if (callerUserId(auth) == null || !inScope(paysOf(request))) {
            throw new AccessDeniedException("Demande hors de votre périmètre");
        }
        if (isRequester(request, auth)) {
            throw new AppException(ErrorCode.FORBIDDEN, "Vous ne pouvez pas traiter votre propre demande.");
        }
    }

    private static void requireAuthority(Authentication auth, String code) {
        if (!hasAuthority(auth, code)) throw new AccessDeniedException("Permission requise : " + code);
    }

    private static AppException wrongStatus(EmployeeRequest request) {
        return new AppException(ErrorCode.REQUEST_WRONG_STATUS,
                "Impossible de traiter une demande au statut " + request.getStatus());
    }

    // ── Settings of a request ─────────────────────────────────────────────────

    /**
     * What accepting this request does. The type's setting, except: values already proposed are
     * still applied if the type was changed meanwhile, and a photo request sent without a picture
     * (before 2026-12-14) is simply answered.
     */
    private static RequestAction actionOf(EmployeeRequest r, RequestTypeCatalog type) {
        if (!FieldChange.parse(r.getFieldChanges()).isEmpty()) return RequestAction.UPDATE_PROFILE;
        RequestAction action = RequestTypeRules.actionOf(type);
        if (action == RequestAction.UPDATE_PROFILE && RequestTypeRules.fieldsOf(type).contains(RequestField.PHOTO)
                && !com.daf360.rh.service.photo.PendingPhotoStore.isPendingPhoto(r.getAttachmentUrl())) {
            return RequestAction.REPLY;
        }
        return action;
    }

    /** The type's fields, plus those this request already carries. Without the photo. */
    private static List<RequestField> fieldsOf(EmployeeRequest r, RequestTypeCatalog type) {
        Set<RequestField> out = new LinkedHashSet<>(RequestTypeRules.fieldsOf(type));
        FieldChange.parse(r.getFieldChanges()).forEach(c -> RequestField.byCode(c.field()).ifPresent(out::add));
        out.remove(RequestField.PHOTO);
        return List.copyOf(out);
    }

    // ── Files and the transaction ─────────────────────────────────────────────

    private static void deleteFileOnRollback(String path) {
        if (path == null || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) return;
                try { Files.deleteIfExists(Path.of(path)); }
                catch (IOException e) { log.warn("File {} left behind by a cancelled decision: {}", path, e.getMessage()); }
            }
        });
    }

    /** Deleted only once the decision is saved: a rollback must leave the photo in place. */
    private void deletePendingPhotoOnCommit(EmployeeRequest request) {
        Long profileId = request.getEmployeeProfileId();
        String attachment = request.getAttachmentUrl();
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            pendingPhotos.delete(profileId, attachment);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { pendingPhotos.delete(profileId, attachment); }
        });
    }

    // ── Cancel ────────────────────────────────────────────────────────────────

    /**
     * Review RH-017: the owner is the CALLER (token), not the profileId the client sends — that
     * parameter let anyone cancel anyone's SUBMITTED request. It is still accepted, and ignored.
     */
    public RequestResponseDto cancelRequest(Long requestId, Authentication auth) {
        // Locked: an officer may be taking the request in charge at the same moment.
        EmployeeRequest request = requestRepo.findByIdForUpdate(requestId).orElseThrow(() ->
                new AppException(ErrorCode.REQUEST_NOT_FOUND, "Demande introuvable: id=" + requestId));

        if (!isRequester(request, auth)) {
            throw new AppException(ErrorCode.FORBIDDEN, "Vous ne pouvez annuler que vos propres demandes");
        }
        if (request.getStatus() != RequestStatus.SUBMITTED) {
            throw new AppException(ErrorCode.REQUEST_CANNOT_CANCEL);
        }

        request.setStatus(RequestStatus.CANCELLED);
        request.setUpdatedAt(OffsetDateTime.now(PARIS));
        EmployeeRequest saved = requestRepo.save(request);
        deletePendingPhotoOnCommit(request);

        auditService.logInTransaction(actorId(auth), "CANCEL_REQUEST", "EmployeeRequest", requestId,
                RequestStatus.SUBMITTED.name(), RequestStatus.CANCELLED.name());
        return toDto(saved, findTypeOrThrow(request.getRequestTypeId()));
    }

    // ── List ──────────────────────────────────────────────────────────────────

    /**
     * Review RH-017: one employee's requests (?profileId=) — the employee themself, or
     * HR_UPDATE_PROFILE when that employee is in the caller's entities. Without profileId the
     * controller already requires HR_UPDATE_PROFILE (the RH desk, scoped by country below).
     */
    @Transactional(readOnly = true)
    public void requireCanListFor(Long profileId, Authentication auth) {
        EmployeeProfile p = findProfileOrThrow(profileId);
        Long me = callerUserId(auth);
        if (me != null && me.equals(p.getUserId())) return;
        if (hasAuthority(auth, HR_DESK) && inScope(p.getPaysId())) return;
        throw new AccessDeniedException("Demandes hors de votre périmètre");
    }

    @Transactional(readOnly = true)
    public Page<RequestResponseDto> listRequests(RequestFilterDto filter, Pageable pageable, Authentication auth) {
        if (filter.getProfileId() != null && filter.getStatus() != null) {
            return requestRepo.findByEmployeeProfileIdAndStatus(
                    filter.getProfileId(), filter.getStatus(), withDefaultSort(pageable))
                    .map(r -> toDto(r, safeType(r.getRequestTypeId())));
        }
        if (filter.getProfileId() != null) {
            return requestRepo.findByEmployeeProfileId(
                    filter.getProfileId(), withDefaultSort(pageable))
                    .map(r -> toDto(r, safeType(r.getRequestTypeId())));
        }
        // Vue RH (inbox, historique) : par PAYS. Avant (2026-11-23) le pays demandé était pris
        // tel quel, et un paysId SANS statut tombait sur findAll — toutes les demandes de
        // toutes les entités. Désormais : les drapeaux de la navbar croisés avec le périmètre
        // du rôle ; rien de demandé = tout ce périmètre ; null = rôle « Tous les pays ».
        // Tous les filtres (pays, statut, ouvertes / décidées, type, recherche, urgence, dates)
        // sont des prédicats d'une même requête : la base filtre AVANT de paginer, et le total
        // comme les pages portent sur le résultat filtré — avant, l'écran rejouait recherche et
        // panneau sur la seule page chargée, et `typeId` n'était même pas appliqué ici.
        Page<EmployeeRequest> page = requestRepo.findAll(rhDeskSpec(filter, auth), withDefaultSort(pageable));
        return page.map(r -> toDto(r, safeType(r.getRequestTypeId())));
    }

    /**
     * Compteurs des cartes KPI des écrans RH, sur TOUT le résultat (pas la page) : mêmes
     * filtres que {@link #listRequests}. Par statut, et par urgence SLA pour les demandes en cours.
     */
    @Transactional(readOnly = true)
    public Map<String, Long> countRequests(RequestFilterDto filter, Authentication auth) {
        Specification<EmployeeRequest> base = rhDeskSpec(filter, auth);
        Map<String, Long> counts = new java.util.LinkedHashMap<>();
        counts.put("total", requestRepo.count(base));
        for (RequestStatus s : RequestStatus.values()) {
            counts.put(s.name(), requestRepo.count(base.and((r, q, cb) -> cb.equal(r.get("status"), s))));
        }
        for (String level : List.of("critical", "warning", "ok")) {
            counts.put(level, requestRepo.count(base.and(openIn(null)).and(urgencyIs(level))));
        }
        return counts;
    }

    /** Délai SLA d'une demande en cours, comme l'écran : dépôt + 3 jours (72 h). */
    private static final java.time.Duration SLA = java.time.Duration.ofHours(72);

    /**
     * La vue RH (inbox, historique) : par PAYS. Avant (2026-11-23) le pays demandé était pris
     * tel quel, et un paysId SANS statut tombait sur findAll — toutes les demandes de toutes
     * les entités. Désormais : les drapeaux de la navbar croisés avec le périmètre du rôle ;
     * rien de demandé = tout ce périmètre ; null = rôle « Tous les pays ».
     */
    private Specification<EmployeeRequest> rhDeskSpec(RequestFilterDto filter, Authentication auth) {
        List<Long> paysIds = tenantService.resolvePaysList(filter.getPaysIds());
        Specification<EmployeeRequest> spec = hasAuthority(auth, HR_DESK)
                ? paysIn(paysIds)
                // A second approver who is not of the RH desk: the two-approval requests only.
                : twoApprovals(paysIds, null);
        if (filter.getStatus() != null) {
            RequestStatus status = filter.getStatus();
            spec = spec.and((r, q, cb) -> cb.equal(r.get("status"), status));
        } else if (onlyOpen(filter)) {
            spec = spec.and(openIn(null));
        }
        return spec.and(panelFilters(filter));
    }

    private static Specification<EmployeeRequest> paysIn(List<Long> paysIds) {
        return (r, q, cb) -> paysIds == null ? cb.conjunction()
                : paysIds.isEmpty() ? cb.disjunction() : r.get("paysId").in(paysIds);
    }

    /** Recherche et panneau Filtres ; un champ vide ne filtre rien. */
    private Specification<EmployeeRequest> panelFilters(RequestFilterDto f) {
        String term = nameSearch.normalise(f.getSearch());
        List<Long> profileIds = term == null ? null : nameSearch.profileIds(term);
        Specification<EmployeeRequest> panel = (r, q, cb) -> {
            List<Predicate> all = new ArrayList<>();
            if (f.isDecided()) all.add(r.get("status").in(DECIDED_STATUSES));
            if (f.getStatuses() != null && !f.getStatuses().isEmpty()) all.add(r.get("status").in(f.getStatuses()));
            // Types : typeId (un seul, anciens appelants) et typeIds (choix multiple) fusionnés.
            java.util.Set<Long> types = new java.util.LinkedHashSet<>();
            if (f.getTypeIds() != null) f.getTypeIds().forEach(id -> { if (id != null) types.add(id); });
            if (f.getTypeId() != null) types.add(f.getTypeId());
            if (!types.isEmpty()) all.add(r.get("requestTypeId").in(types));
            if (profileIds != null) all.add(r.get("employeeProfileId").in(profileIds));
            if (f.getSubmittedFrom() != null)
                all.add(cb.greaterThanOrEqualTo(r.get("submissionDate"), f.getSubmittedFrom()));
            if (f.getSubmittedBefore() != null)
                all.add(cb.lessThan(r.get("submissionDate"), f.getSubmittedBefore()));
            // Annuler ne pose jamais `resolutionDate` : c'est `updatedAt` qui date l'annulation.
            var decidedAt = cb.coalesce(r.<java.time.OffsetDateTime>get("resolutionDate"),
                                        r.<java.time.OffsetDateTime>get("updatedAt"));
            if (f.getDecidedFrom() != null) all.add(cb.greaterThanOrEqualTo(decidedAt, f.getDecidedFrom()));
            if (f.getDecidedBefore() != null) all.add(cb.lessThan(decidedAt, f.getDecidedBefore()));
            return cb.and(all.toArray(new Predicate[0]));
        };
        return panel.and(urgencyIs(f.getUrgency()));
    }

    /** Fenêtre « bientôt » : les dernières 24 h avant l'échéance. */
    private static final java.time.Duration SOON = java.time.Duration.ofHours(24);

    /**
     * Urgence SLA, même règle que l'écran (échéance = dépôt + 72 h) : critical = échue,
     * warning = échéance dans les 24 h, ok = plus de 24 h restantes (déposée il y a moins de
     * 48 h). L'ancienne règle « ok = échéance au-delà de 72 h » ne pouvait jamais être vraie
     * (une demande n'est pas déposée dans le futur) : la carte et le filtre « OK » restaient à 0.
     * {@code null} ou inconnue = pas de filtre.
     */
    private static Specification<EmployeeRequest> urgencyIs(String level) {
        return (r, q, cb) -> {
            if (level == null) return cb.conjunction();
            java.time.OffsetDateTime now = java.time.OffsetDateTime.now();
            java.time.OffsetDateTime dueNow = now.minus(SLA);              // déposée avant = échue
            java.time.OffsetDateTime soonFrom = now.minus(SLA.minus(SOON)); // déposée avant = moins de 24 h restantes
            var submitted = r.<java.time.OffsetDateTime>get("submissionDate");
            return switch (level) {
                case "critical" -> cb.lessThan(submitted, dueNow);
                case "warning"  -> cb.and(cb.greaterThanOrEqualTo(submitted, dueNow), cb.lessThanOrEqualTo(submitted, soonFrom));
                case "ok"       -> cb.greaterThan(submitted, soonFrom);
                default         -> cb.conjunction();
            };
        };
    }

    private static boolean onlyOpen(RequestFilterDto filter) {
        return filter.isOpen() && filter.getStatus() == null;
    }

    /** The undecided requests of these countries; null = every country. */
    private static Specification<EmployeeRequest> openIn(List<Long> paysIds) {
        return (r, q, cb) -> {
            Predicate open = r.get("status").in(OPEN_STATUSES);
            if (paysIds == null) return open;
            return paysIds.isEmpty() ? cb.disjunction() : cb.and(open, r.get("paysId").in(paysIds));
        };
    }

    private static Specification<EmployeeRequest> twoApprovals(List<Long> paysIds, RequestStatus status) {
        return (r, q, cb) -> {
            var types = q.subquery(Long.class);
            var t = types.from(RequestTypeCatalog.class);
            types.select(t.get("id")).where(cb.equal(t.get("approvalLevel"), "L2"));
            List<Predicate> all = new ArrayList<>();
            all.add(r.get("requestTypeId").in(types));
            if (paysIds != null) all.add(paysIds.isEmpty() ? cb.disjunction() : r.get("paysId").in(paysIds));
            if (status != null) all.add(cb.equal(r.get("status"), status));
            return cb.and(all.toArray(new Predicate[0]));
        };
    }

    /**
     * The caller's ?sort= when it sent one, else the order these three filtered paths always had:
     * newest first. (The unfiltered findAll path had no fixed order and still has none.)
     */
    private static Pageable withDefaultSort(Pageable pageable) {
        return pageable.getSort().isSorted()
                ? pageable
                : PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                        Sort.by(Sort.Direction.DESC, "createdAt"));
    }

    /**
     * Review RH-019: reading one request (GET /{id}, /historique, /document) — the requester
     * themself, or HR_UPDATE_PROFILE when the request is in the caller's entities. Was open to
     * any signed-in user (reason, attachment, name, generated documents by the request's number).
     * The second approver reads the two-approval requests of their entities.
     */
    @Transactional(readOnly = true)
    public void requireReadable(Long requestId, Authentication auth) {
        EmployeeRequest r = findRequestOrThrow(requestId);
        if (isRequester(r, auth)) return;
        if (hasAuthority(auth, HR_DESK) && inScope(paysOf(r))) return;
        if (hasAuthority(auth, RequestFieldService.APPROVE_SENSITIVE) && inScope(paysOf(r))) {
            RequestTypeCatalog type = safeType(r.getRequestTypeId());
            if (type != null && RequestTypeRules.needsSecondApproval(type)) return;
        }
        throw new AccessDeniedException("Demande hors de votre périmètre");
    }

    @Transactional(readOnly = true)
    public RequestResponseDto getById(Long id, Authentication auth) {
        EmployeeRequest r = findRequestOrThrow(id);
        return toDetail(r, safeType(r.getRequestTypeId()), auth);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private EmployeeRequest findRequestOrThrow(Long id) {
        return requestRepo.findById(id).orElseThrow(() ->
                new AppException(ErrorCode.REQUEST_NOT_FOUND, "Demande introuvable: id=" + id));
    }

    private EmployeeProfile findProfileOrThrow(Long profileId) {
        return profileRepo.findById(profileId).orElseThrow(() ->
                new AppException(ErrorCode.EMPLOYEE_NOT_FOUND));
    }

    private RequestTypeCatalog findTypeOrThrow(Long typeId) {
        return typeRepo.findById(typeId).orElseThrow(() ->
                new AppException(ErrorCode.REQUEST_TYPE_NOT_FOUND));
    }

    private RequestTypeCatalog safeType(Long typeId) {
        return typeRepo.findById(typeId).orElse(null);
    }

    /** The request with its old / requested / applied values, masked for this reader. */
    private RequestResponseDto toDetail(EmployeeRequest r, RequestTypeCatalog type, Authentication auth) {
        RequestResponseDto dto = toDto(r, type);
        EmployeeProfile profile = profileRepo.findById(r.getEmployeeProfileId()).orElse(null);
        if (type == null || profile == null) return dto;
        dto.setDocumentLanguages(pdfDocumentService.requestLanguages(type.getTypeCode(), profile.getPaysId()));
        Map<String, FieldChange> stored = FieldChange.parse(r.getFieldChanges()).stream()
                .collect(Collectors.toMap(FieldChange::field, c -> c, (a, b) -> a));
        RequestFieldService.Visibility visibility = fieldService.visibility(profile, auth);
        boolean open = OPEN_STATUSES.contains(r.getStatus());
        dto.setFields(fieldsOf(r, type).stream().map(f -> {
            FieldChange c = stored.get(f.code());
            // Closed: the value of that day, not today's.
            String current = open ? f.read(profile)
                    : c == null ? null : c.applied() != null ? c.before() : c.submittedBefore();
            boolean clear = !f.sensitive() || visibility == RequestFieldService.Visibility.CLEAR;
            return new RequestFieldDto(f.code(), RequestFieldService.mask(f.code(), current, visibility),
                    c == null ? null : RequestFieldService.mask(f.code(), c.requested(), visibility),
                    c == null || !clear ? null : c.requestedRef(),
                    c == null ? null : RequestFieldService.mask(f.code(), c.applied(), visibility),
                    c == null || !clear ? null : c.appliedRef(),
                    f.maxLength(), f.sensitive(), !clear);
        }).filter(f -> open || f.requested() != null || f.applied() != null).toList());
        return dto;
    }

    /**
     * Before V167 a refusal overwrote the employee's message with its reason: on such a request
     * closure_comment is the reason, and the message is lost.
     */
    public static String employeeMessage(RequestStatus status, String closure, String decision) {
        return status == RequestStatus.REJECTED && decision == null ? null : closure;
    }

    public static String decisionComment(RequestStatus status, String closure, String decision) {
        return decision == null && status == RequestStatus.REJECTED ? closure : decision;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    RequestResponseDto toDto(EmployeeRequest r, RequestTypeCatalog type) {
        RequestResponseDto dto = new RequestResponseDto();
        dto.setId(r.getId());
        dto.setEmployeeProfileId(r.getEmployeeProfileId());
        dto.setRequestTypeId(r.getRequestTypeId());
        if (type != null) {
            dto.setTypeCode(type.getTypeCode());
            dto.setTypeDisplayNameFr(type.getDisplayNameFr());
            dto.setTypeDisplayNameEn(type.getDisplayNameEn());
            dto.setAcceptanceAction(actionOf(r, type));
            dto.setApprovalLevel(RequestTypeRules.needsSecondApproval(type) ? "L2" : "L1");
            dto.setCanGenerateDocument(PdfDocumentService.canGenerate(type.getTypeCode()));
        }
        dto.setEmployeeName(resolveEmployeeName(r.getEmployeeProfileId()));
        dto.setPaysId(r.getPaysId());
        String[] paysLabels = resolvePaysLabels(r.getPaysId());
        dto.setPaysName(paysLabels[0]);
        dto.setPaysNameEn(paysLabels[1]);
        dto.setSubmissionDate(r.getSubmissionDate());
        dto.setSubmissionChannel(r.getSubmissionChannel());
        dto.setStatus(r.getStatus());
        dto.setAssignedOfficerId(r.getAssignedOfficerId());
        dto.setAssignedOfficerName(resolveOfficerName(r.getAssignedOfficerId()));
        dto.setResolutionDate(r.getResolutionDate());
        dto.setTakenInChargeAt(r.getTakenInChargeAt());
        dto.setEmployeeMessage(employeeMessage(r.getStatus(), r.getClosureComment(), r.getDecisionComment()));
        dto.setDecisionComment(decisionComment(r.getStatus(), r.getClosureComment(), r.getDecisionComment()));
        dto.setClosureComment(dto.getDecisionComment() != null ? dto.getDecisionComment() : r.getClosureComment());
        dto.setAttachmentUrl(r.getAttachmentUrl());
        dto.setCreatedAt(r.getCreatedAt());
        dto.setApprovals(
                approvalRepo.findByEmployeeRequestIdOrderByDecisionDate(r.getId())
                        .stream().map(a -> {
                            ApprovalSummaryDto ad = new ApprovalSummaryDto();
                            ad.setId(a.getId());
                            ad.setLevel(a.getLevel());
                            ad.setApproverId(a.getApproverId());
                            ad.setDecision(a.getDecision());
                            ad.setComment(a.getComment());
                            ad.setDecisionDate(a.getDecisionDate());
                            return ad;
                        }).collect(Collectors.toList()));
        return dto;
    }

    // ── Access (review RH-017 / RH-019) ──────────────────────────────────────

    /** The RH desk: lists, processes and reads every request of its entities. */
    private static final String HR_DESK = "HR_UPDATE_PROFILE";
    private static final long MAX_PDF_BYTES = 10L * 1024 * 1024;

    private static Long callerUserId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try { return Long.valueOf(auth.getPrincipal().toString()); }
        catch (NumberFormatException e) { return null; }
    }

    private static boolean hasAuthority(Authentication auth, String code) {
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> code.equals(a.getAuthority()));
    }

    /** True when the caller is the employee who filed the request. */
    private boolean isRequester(EmployeeRequest r, Authentication auth) {
        Long me = callerUserId(auth);
        if (me == null || r.getEmployeeProfileId() == null) return false;
        return profileRepo.findById(r.getEmployeeProfileId())
                .map(p -> me.equals(p.getUserId()))
                .orElse(false);
    }

    /** The request's entity — stamped on the request, else the requester's. */
    private Long paysOf(EmployeeRequest r) {
        if (r.getPaysId() != null) return r.getPaysId();
        return r.getEmployeeProfileId() == null ? null
                : profileRepo.findById(r.getEmployeeProfileId()).map(EmployeeProfile::getPaysId).orElse(null);
    }

    private boolean inScope(Long paysId) {
        var scope = tenantService.getPaysScope();
        return scope.unfiltered() || (paysId != null && scope.paysIds().contains(paysId));
    }

    private String actorId(Authentication auth) {
        return auth != null && auth.getPrincipal() != null
                ? auth.getPrincipal().toString() : "SYSTEM";
    }

    /** Resolves the entity (pays) display names, { french, english }. Null-safe. */
    private String[] resolvePaysLabels(Long paysId) {
        if (paysId == null) return new String[2];
        try {
            return jdbc.queryForObject(
                    "SELECT french_label, english_label FROM [dbo].[pays] WHERE id = ?",
                    (rs, i) -> new String[] { rs.getString("french_label"), rs.getString("english_label") },
                    paysId);
        } catch (Exception e) {
            return new String[2];
        }
    }

    /** Resolves the assigned officer's display name from Users. Null-safe. */
    private String resolveOfficerName(Long userId) {
        if (userId == null) return null;
        try {
            return jdbc.queryForObject(
                    "SELECT COALESCE(u.fullName, u.username, u.email) FROM [dbo].[Users] u WHERE u.id = ?",
                    String.class, userId);
        } catch (Exception e) {
            return null;
        }
    }

    /** Resolves the requesting employee's display name via profile → Users. Null-safe. */
    private String resolveEmployeeName(Long profileId) {
        if (profileId == null) return null;
        try {
            return jdbc.queryForObject(
                    "SELECT COALESCE(u.fullName, u.username, u.email) " +
                    "FROM [dbo].[employee_profiles] ep " +
                    "JOIN [dbo].[Users] u ON u.id = ep.user_id " +
                    "WHERE ep.id = ?",
                    String.class, profileId);
        } catch (Exception e) {
            return null;
        }
    }
}
