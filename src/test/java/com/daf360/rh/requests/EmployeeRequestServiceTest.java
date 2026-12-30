package com.daf360.rh.requests;

import com.daf360.rh.domain.Bank;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.EmployeeRequest;
import com.daf360.rh.domain.RequestApproval;
import com.daf360.rh.domain.RequestTypeCatalog;
import com.daf360.rh.domain.enums.RequestCategory;
import com.daf360.rh.domain.enums.RequestStatus;
import com.daf360.rh.dto.pdf.GeneratedDocumentResponse;
import com.daf360.rh.dto.requests.RequestFieldDto;
import com.daf360.rh.dto.requests.RequestProcessDto;
import com.daf360.rh.dto.requests.RequestResponseDto;
import com.daf360.rh.dto.requests.RequestSubmitDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.*;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.ProfileAccess;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.*;
import com.daf360.rh.service.pdf.PdfDocumentService;
import com.daf360.rh.service.pdf.PdfGenerationException;
import com.daf360.rh.service.photo.PendingPhotoStore;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The life of a request: filed for oneself, taken in charge, refused with a reason, or accepted —
 * and accepting does the work (profile, document, answer) or leaves the request open.
 * RequestFieldService is the real one, so the values really reach the profile.
 */
@ExtendWith(MockitoExtension.class)
class EmployeeRequestServiceTest {

    private static final Long PROFILE_ID = 1L;
    private static final Long REQUEST_ID = 42L;
    private static final Long TYPE_ID    = 10L;

    private static final Authentication EMPLOYEE = user(100);
    private static final Authentication HR       = user(200, "HR_UPDATE_PROFILE");
    private static final Authentication HR_2     = user(201, "HR_UPDATE_PROFILE");
    /** First approver of bank data: must be able to read it. */
    private static final Authentication HR_BANK  = user(200, "HR_UPDATE_PROFILE", "RH_VIEW_PROFILE_SENSITIVE",
            "RH_APPROVE_SENSITIVE_REQUESTS");
    private static final Authentication SECOND   = user(300, "RH_APPROVE_SENSITIVE_REQUESTS");

    @Mock EmployeeRequestRepository    requestRepo;
    @Mock RequestApprovalRepository    approvalRepo;
    @Mock RequestTypeCatalogRepository typeRepo;
    @Mock EmployeeProfileRepository    profileRepo;
    @Mock BankRepository               bankRepo;
    @Mock PdfDocumentService           pdfService;
    @Mock NotificationService          notificationService;
    @Mock NotificationRoutingService   routingService;
    @Mock AuditService                 auditService;
    @Mock JdbcTemplate                 jdbc;
    @Mock TenantService                tenantService;
    @Mock PendingPhotoStore            pendingPhotos;
    @Mock EmployeeProfileService       profileService;

    private EmployeeRequestService service;
    private EmployeeProfile profile;
    private final List<RequestApproval> approvals = new ArrayList<>();

    private static Authentication user(long id, String... codes) {
        return new UsernamePasswordAuthenticationToken(String.valueOf(id), null,
                AuthorityUtils.createAuthorityList(codes));
    }

    @BeforeEach
    void setUp() {
        var fields = new RequestFieldService(profileRepo, bankRepo, auditService,
                new ProfileAccess(profileRepo, tenantService));
        service = new EmployeeRequestService(requestRepo, approvalRepo, typeRepo, profileRepo, pdfService,
                notificationService, routingService, auditService, jdbc, new com.daf360.rh.service.EmployeeNameSearch(jdbc),
                tenantService, pendingPhotos,
                profileService, fields);
        profile = new EmployeeProfile();
        profile.setId(PROFILE_ID);
        profile.setPaysId(1L);
        profile.setUserId(100L);
        profile.setPersonalPhone("20 111 111");
        profile.setIban("TN5900000000000000001111");

        lenient().when(tenantService.getPaysScope()).thenReturn(new PaysScopeContext.Scope(true, Set.of()));
        lenient().when(jdbc.queryForObject(contains("french_label"), org.mockito.ArgumentMatchers.<RowMapper<String[]>>any(), any(Object[].class)))
                .thenReturn(new String[2]);
        lenient().when(profileRepo.findById(PROFILE_ID)).thenReturn(Optional.of(profile));
        lenient().when(requestRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(approvalRepo.save(any())).thenAnswer(i -> { approvals.add(i.getArgument(0)); return i.getArgument(0); });
        lenient().when(approvalRepo.findByEmployeeRequestIdOrderByDecisionDate(any())).thenReturn(approvals);
    }

    private RequestTypeCatalog type(String code, RequestCategory category, String level) {
        RequestTypeCatalog t = RequestTypeCatalog.builder().id(TYPE_ID).paysId(1L).typeCode(code)
                .displayNameFr(code).displayNameEn(code).category(category).approvalLevel(level).build();
        lenient().when(typeRepo.findById(TYPE_ID)).thenReturn(Optional.of(t));
        return t;
    }

    private void phoneType() { type("CHANGEMENT_TELEPHONE", RequestCategory.PERSONAL_DATA_CHANGE, "L1"); }
    private void bankType()  { type("MISE_A_JOUR_BANCAIRE", RequestCategory.BANK_DETAILS, "L2"); }

    private EmployeeRequest request(RequestStatus status, FieldChange... changes) {
        EmployeeRequest r = EmployeeRequest.builder().id(REQUEST_ID).employeeProfileId(PROFILE_ID)
                .requestTypeId(TYPE_ID).paysId(1L).status(status).submissionDate(OffsetDateTime.now())
                .closureComment("message du salarié").fieldChanges(FieldChange.write(List.of(changes))).build();
        lenient().when(requestRepo.findByIdForUpdate(REQUEST_ID)).thenReturn(Optional.of(r));
        lenient().when(requestRepo.findById(REQUEST_ID)).thenReturn(Optional.of(r));
        return r;
    }

    private static FieldChange asked(String field, String current, String requested) {
        return new FieldChange(field, current, requested, null, null, null, null);
    }

    private static RequestProcessDto accept(String comment) { return decision("APPROVED", comment); }

    private static RequestProcessDto accept(Map<String, String> changes) {
        RequestProcessDto d = decision("APPROVED", null);
        d.setChanges(changes);
        return d;
    }

    private static RequestProcessDto decision(String decision, String comment) {
        RequestProcessDto d = new RequestProcessDto();
        d.setOfficerId(999L);   // what an older client sends: must be ignored
        d.setDecision(decision);
        d.setComment(comment);
        return d;
    }

    private static void refused(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(AppException.class)
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(code);
    }

    /** Refused, and nothing recorded: no approval, no closing. */
    private void staysOpen(EmployeeRequest r) {
        assertThat(approvals).isEmpty();
        assertThat(r.getResolutionDate()).isNull();
        verify(requestRepo, never()).save(any());
        verifyNoInteractions(routingService);
    }

    // ── Submit ────────────────────────────────────────────────────────────────

    private RequestSubmitDto submission(Map<String, String> changes) {
        RequestSubmitDto d = new RequestSubmitDto();
        d.setTypeId(TYPE_ID);
        d.setChanges(changes);
        return d;
    }

    @Test
    void submit_keepsCurrentAndRequestedValue() {
        phoneType();
        RequestResponseDto out = service.submitRequest(PROFILE_ID, submission(Map.of("personalPhone", "20 222 222")), EMPLOYEE);

        assertThat(out.getStatus()).isEqualTo(RequestStatus.SUBMITTED);
        assertThat(out.getFields()).extracting(RequestFieldDto::current, RequestFieldDto::requested)
                .containsExactly(tuple("20 111 111", "20 222 222"));
        assertThat(profile.getPersonalPhone()).isEqualTo("20 111 111");
        verify(auditService).logInTransaction(eq("100"), eq("SUBMIT_REQUEST"), any(), any(), any(), any());
    }

    @Test
    void submit_messageOnly_stillAccepted() {
        phoneType();
        assertThat(service.submitRequest(PROFILE_ID, submission(null), EMPLOYEE).getStatus()).isEqualTo(RequestStatus.SUBMITTED);
    }

    @Test
    void submit_forSomeoneElse_forbidden() {
        refused(() -> service.submitRequest(PROFILE_ID, submission(null), HR), ErrorCode.FORBIDDEN);
        verify(requestRepo, never()).save(any());
    }

    @Test
    void submit_fieldOutsideTheType_refused() {
        phoneType();
        refused(() -> service.submitRequest(PROFILE_ID, submission(Map.of("iban", "TN59")), EMPLOYEE), ErrorCode.BUSINESS_RULE_VIOLATION);
        refused(() -> service.submitRequest(PROFILE_ID, submission(Map.of("salaireNetRh", "9999")), EMPLOYEE), ErrorCode.BUSINESS_RULE_VIOLATION);
    }

    @Test
    void submit_sameValueOrInvalid_refused() {
        phoneType();
        refused(() -> service.submitRequest(PROFILE_ID, submission(Map.of("personalPhone", "20 111 111")), EMPLOYEE), ErrorCode.BUSINESS_RULE_VIOLATION);
        refused(() -> service.submitRequest(PROFILE_ID, submission(Map.of("personalPhone", "bonjour")), EMPLOYEE), ErrorCode.BUSINESS_RULE_VIOLATION);
    }

    @Test
    void submit_duplicate_refused() {
        phoneType();
        when(requestRepo.existsByEmployeeProfileIdAndRequestTypeIdAndStatusIn(anyLong(), anyLong(), anyList())).thenReturn(true);
        refused(() -> service.submitRequest(PROFILE_ID, submission(null), EMPLOYEE), ErrorCode.REQUEST_DUPLICATE);
    }

    // ── Take in charge ────────────────────────────────────────────────────────

    @Test
    void takeCharge_assignsTheCaller_thenBlocksCancel() {
        phoneType();
        EmployeeRequest r = request(RequestStatus.SUBMITTED);
        service.takeCharge(REQUEST_ID, HR);

        assertThat(r.getStatus()).isEqualTo(RequestStatus.IN_REVIEW);
        assertThat(r.getAssignedOfficerId()).isEqualTo(200L);
        assertThat(r.getTakenInChargeAt()).isNotNull();
        verify(auditService).logInTransaction("200", "TAKE_CHARGE_REQUEST", "EmployeeRequest", REQUEST_ID, "SUBMITTED", "IN_REVIEW");
        refused(() -> service.cancelRequest(REQUEST_ID, EMPLOYEE), ErrorCode.REQUEST_CANNOT_CANCEL);
    }

    @Test
    void takeCharge_byAColleague_isLogged_andTwiceIsNot() {
        phoneType();
        EmployeeRequest r = request(RequestStatus.SUBMITTED);
        service.takeCharge(REQUEST_ID, HR);
        service.takeCharge(REQUEST_ID, HR_2);
        service.takeCharge(REQUEST_ID, HR_2);

        assertThat(r.getAssignedOfficerId()).isEqualTo(201L);
        verify(auditService, times(1)).logInTransaction("201", "TAKE_OVER_REQUEST", "EmployeeRequest", REQUEST_ID, "200", "201");
    }

    @Test
    void takeCharge_ownRequest_orNotHr_refused() {
        phoneType();
        request(RequestStatus.SUBMITTED);
        refused(() -> service.takeCharge(REQUEST_ID, user(100, "HR_UPDATE_PROFILE")), ErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> service.takeCharge(REQUEST_ID, SECOND)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void outsideTheCallersCountries_refused() {
        phoneType();
        request(RequestStatus.SUBMITTED);
        when(tenantService.getPaysScope()).thenReturn(new PaysScopeContext.Scope(false, Set.of(2L)));
        assertThatThrownBy(() -> service.processRequest(REQUEST_ID, accept("ok"), null, HR)).isInstanceOf(AccessDeniedException.class);
    }

    // ── Refuse ────────────────────────────────────────────────────────────────

    @Test
    void refuse_needsAReason_closes_andKeepsTheEmployeesMessage() {
        phoneType();
        EmployeeRequest r = request(RequestStatus.SUBMITTED, asked("personalPhone", "20 111 111", "20 222 222"));
        refused(() -> service.processRequest(REQUEST_ID, decision("REJECTED", "  "), null, HR), ErrorCode.BUSINESS_RULE_VIOLATION);
        staysOpen(r);

        RequestResponseDto out = service.processRequest(REQUEST_ID, decision("REJECTED", "Justificatif manquant"), null, HR);
        assertThat(out.getStatus()).isEqualTo(RequestStatus.REJECTED);
        assertThat(out.getEmployeeMessage()).isEqualTo("message du salarié");
        assertThat(out.getDecisionComment()).isEqualTo("Justificatif manquant");
        assertThat(profile.getPersonalPhone()).isEqualTo("20 111 111");
        assertThat(approvals).extracting(RequestApproval::getApproverId).containsExactly(200L);   // token, not 999
        verify(routingService).dispatchAfterCommit(argThat(c -> "REQUEST_REJECTED".equals(c.getEventCode())
                && "Justificatif manquant".equals(c.getTemplateVars().get("comment"))));
    }

    // ── Accept: profile fields ────────────────────────────────────────────────

    @Test
    void accept_writesTheRequestedValue_andClosesWithItsHistory() {
        phoneType();
        EmployeeRequest r = request(RequestStatus.SUBMITTED, asked("personalPhone", "20 111 111", "20 222 222"));
        RequestResponseDto out = service.processRequest(REQUEST_ID, accept((String) null), null, HR);

        assertThat(out.getStatus()).isEqualTo(RequestStatus.APPROVED);
        assertThat(r.getAssignedOfficerId()).isEqualTo(200L);   // assigned without « Prendre en charge »
        assertThat(profile.getPersonalPhone()).isEqualTo("20 222 222");
        ArgumentCaptor<String> before = ArgumentCaptor.forClass(String.class), after = ArgumentCaptor.forClass(String.class);
        verify(auditService).logInTransaction(eq("200"), eq("UPDATE_PROFILE"), eq("EmployeeProfile"), eq(PROFILE_ID),
                before.capture(), after.capture());
        assertThat(before.getValue()).contains("20 111 111");
        assertThat(after.getValue()).contains("20 222 222").contains("Demande #42");
        verify(auditService).logInTransaction("200", "PROCESS_REQUEST_APPROVED", "EmployeeRequest", REQUEST_ID, "IN_REVIEW", "APPROVED");
    }

    @Test
    void accept_correctedByHr_keepsBothValues() {
        phoneType();
        request(RequestStatus.IN_REVIEW, asked("personalPhone", "20 111 111", "20 222 22"));
        RequestResponseDto out = service.processRequest(REQUEST_ID, accept(Map.of("personalPhone", "20 222 222")), null, HR);

        assertThat(profile.getPersonalPhone()).isEqualTo("20 222 222");
        assertThat(out.getFields()).extracting(RequestFieldDto::current, RequestFieldDto::requested, RequestFieldDto::applied)
                .containsExactly(tuple("20 111 111", "20 222 22", "20 222 222"));
    }

    @Test
    void accept_oldRequestWithoutValue_needsOneTyped() {
        phoneType();
        EmployeeRequest r = request(RequestStatus.SUBMITTED);
        refused(() -> service.processRequest(REQUEST_ID, accept("ok"), null, HR), ErrorCode.BUSINESS_RULE_VIOLATION);
        staysOpen(r);

        service.processRequest(REQUEST_ID, accept(Map.of("personalPhone", "20 333 333")), null, HR);
        assertThat(profile.getPersonalPhone()).isEqualTo("20 333 333");
    }

    @Test
    void accept_twice_wrongStatus() {
        phoneType();
        request(RequestStatus.APPROVED);
        refused(() -> service.processRequest(REQUEST_ID, accept("ok"), null, HR), ErrorCode.REQUEST_WRONG_STATUS);
    }

    // ── Accept: bank details, two people ──────────────────────────────────────

    @Test
    void bank_firstApprovalWritesNothing_secondPersonApplies() {
        bankType();
        Bank bank = Bank.builder().id(7L).paysId(1L).labelFr("BIAT").isActive(true).build();
        when(bankRepo.findById(7L)).thenReturn(Optional.of(bank));
        EmployeeRequest r = request(RequestStatus.SUBMITTED, asked("iban", "TN5900000000000000001111", "TN5900000000000000002222"));

        service.processRequest(REQUEST_ID, accept(Map.of("iban", "TN5900000000000000002222", "bank", "7")), null, HR_BANK);
        assertThat(r.getStatus()).isEqualTo(RequestStatus.PENDING_L2);
        assertThat(profile.getIban()).endsWith("1111");
        assertThat(profile.getBank()).isNull();

        // Same person, even with the right: refused. A new value at this step: refused.
        refused(() -> service.processRequest(REQUEST_ID, accept((String) null), null, HR_BANK), ErrorCode.REQUEST_FOUR_EYES);
        refused(() -> service.processRequest(REQUEST_ID, accept(Map.of("iban", "TN5900000000000000009999")), null, SECOND), ErrorCode.BUSINESS_RULE_VIOLATION);
        assertThatThrownBy(() -> service.processRequest(REQUEST_ID, accept((String) null), null, HR_2)).isInstanceOf(AccessDeniedException.class);

        service.processRequest(REQUEST_ID, accept((String) null), null, SECOND);
        assertThat(r.getStatus()).isEqualTo(RequestStatus.APPROVED);
        assertThat(profile.getIban()).endsWith("2222");
        assertThat(profile.getBank()).isSameAs(bank);
        assertThat(approvals).extracting(RequestApproval::getLevel).containsExactly("L1", "L2");
    }

    @Test
    void bank_isMaskedForWhoCannotReadIt_andCannotBeAcceptedByThem() {
        bankType();
        request(RequestStatus.SUBMITTED, asked("iban", "TN5900000000000000001111", "TN5900000000000000002222"));

        assertThat(iban(service.getById(REQUEST_ID, HR))).extracting(RequestFieldDto::current, RequestFieldDto::requested)
                .containsExactly("•••", "•••");
        assertThat(iban(service.getById(REQUEST_ID, EMPLOYEE)).requested()).startsWith("TN59").endsWith("2222").contains("••••");
        assertThat(iban(service.getById(REQUEST_ID, SECOND)).requested()).isEqualTo("TN5900000000000000002222");
        refused(() -> service.processRequest(REQUEST_ID, accept((String) null), null, HR), ErrorCode.FORBIDDEN);
    }

    private static RequestFieldDto iban(RequestResponseDto d) {
        return d.getFields().stream().filter(f -> "iban".equals(f.field())).findFirst().orElseThrow();
    }

    @Test
    void bank_ofAnotherCountry_refused() {
        bankType();
        when(bankRepo.findById(8L)).thenReturn(Optional.of(Bank.builder().id(8L).paysId(2L).labelFr("CIB").isActive(true).build()));
        request(RequestStatus.SUBMITTED);
        refused(() -> service.processRequest(REQUEST_ID, accept(Map.of("bank", "8")), null, HR_BANK), ErrorCode.BUSINESS_RULE_VIOLATION);
    }

    // ── Accept: documents ─────────────────────────────────────────────────────

    private static GeneratedDocumentResponse doc() { return GeneratedDocumentResponse.builder().id(5L).build(); }

    private static MockMultipartFile file(String content) {
        return new MockMultipartFile("file", "x.pdf", "application/pdf", content.getBytes());
    }

    @Test
    void document_isGeneratedThenClosed() {
        type("ATTESTATION_TRAVAIL", RequestCategory.DOCUMENT, "L1");
        request(RequestStatus.SUBMITTED);
        when(pdfService.generateForRequest("ATTESTATION_TRAVAIL", PROFILE_ID, REQUEST_ID, 200L, "fr")).thenReturn(doc());
        assertThat(service.processRequest(REQUEST_ID, accept("ok"), null, HR).getStatus()).isEqualTo(RequestStatus.APPROVED);
    }

    @Test
    void document_generationFails_requestStaysOpen() {
        type("ATTESTATION_TRAVAIL", RequestCategory.DOCUMENT, "L1");
        EmployeeRequest r = request(RequestStatus.SUBMITTED);
        when(pdfService.generateForRequest(any(), any(), any(), any(), any())).thenThrow(new PdfGenerationException("down"));
        refused(() -> service.processRequest(REQUEST_ID, accept("ok"), null, HR), ErrorCode.DOCUMENT_GENERATION_FAILED);
        staysOpen(r);
    }

    @Test
    void document_notGenerated_needsAPdf() {
        type("BULLETIN_PAIE", RequestCategory.DOCUMENT, "L1");
        EmployeeRequest r = request(RequestStatus.SUBMITTED);
        refused(() -> service.processRequest(REQUEST_ID, accept("ok"), null, HR), ErrorCode.BUSINESS_RULE_VIOLATION);
        refused(() -> service.processRequest(REQUEST_ID, accept("ok"), file("<html>"), HR), ErrorCode.BUSINESS_RULE_VIOLATION);
        staysOpen(r);

        when(pdfService.saveUploadedForRequest(eq("BULLETIN_PAIE"), eq(PROFILE_ID), eq(REQUEST_ID), eq(200L), any())).thenReturn(doc());
        assertThat(service.processRequest(REQUEST_ID, accept("ok"), file("%PDF-1.7"), HR).getStatus()).isEqualTo(RequestStatus.APPROVED);
    }

    @Test
    void document_isHiddenFromTheEmployeeUntilAccepted() {
        type("ATTESTATION_TRAVAIL", RequestCategory.DOCUMENT, "L1");
        EmployeeRequest r = request(RequestStatus.IN_REVIEW);
        lenient().when(pdfService.requestOf(5L)).thenReturn(REQUEST_ID);
        lenient().when(pdfService.requestOf(6L)).thenReturn(77L);
        refused(() -> service.documentFile(REQUEST_ID, 5L, EMPLOYEE), ErrorCode.NOT_FOUND);

        r.setStatus(RequestStatus.APPROVED);
        when(pdfService.downloadDocument(5L)).thenReturn(new byte[]{1});
        assertThat(service.documentFile(REQUEST_ID, 5L, EMPLOYEE)).hasSize(1);
        refused(() -> service.documentFile(REQUEST_ID, 6L, EMPLOYEE), ErrorCode.NOT_FOUND);   // another request's document
    }

    // ── Accept: answer, photo ─────────────────────────────────────────────────

    @Test
    void reply_needsAnAnswer() {
        type("DEMANDE_FORMATION", RequestCategory.CAREER, "L1");
        request(RequestStatus.SUBMITTED);
        refused(() -> service.processRequest(REQUEST_ID, accept((String) null), null, HR), ErrorCode.BUSINESS_RULE_VIOLATION);
        assertThat(service.processRequest(REQUEST_ID, accept("Inscrit en mars"), null, HR).getDecisionComment()).isEqualTo("Inscrit en mars");
    }

    @Test
    void photo_becomesTheProfilePhoto() {
        type("CHANGEMENT_PHOTO", RequestCategory.PERSONAL_DATA_CHANGE, "L1");
        request(RequestStatus.SUBMITTED).setAttachmentUrl("pending-photo:x.png");
        when(pendingPhotos.read(PROFILE_ID, "pending-photo:x.png"))
                .thenReturn(Optional.of(new PendingPhotoStore.Photo(new byte[]{1}, "image/png", ".png")));
        service.processRequest(REQUEST_ID, accept((String) null), null, HR);
        verify(profileService).applyApprovedPhoto(eq(PROFILE_ID), any(), eq(".png"), eq("200"));
    }

    // ── Cancel ────────────────────────────────────────────────────────────────

    @Test
    void cancel_ownSubmittedRequest() {
        phoneType();
        request(RequestStatus.SUBMITTED);
        refused(() -> service.cancelRequest(REQUEST_ID, HR), ErrorCode.FORBIDDEN);
        assertThat(service.cancelRequest(REQUEST_ID, EMPLOYEE).getStatus()).isEqualTo(RequestStatus.CANCELLED);
    }

    // ── A refusal older than V167 ─────────────────────────────────────────────

    @Test
    void oldRefusal_closureCommentIsTheReason() {
        phoneType();
        request(RequestStatus.REJECTED);
        RequestResponseDto out = service.getById(REQUEST_ID, HR);
        assertThat(out.getDecisionComment()).isEqualTo("message du salarié");
        assertThat(out.getEmployeeMessage()).isNull();
    }

    // ── Notifications ─────────────────────────────────────────────────────────

    /** Everything sent so far, in order; every one goes out after the commit. */
    private List<RoutingContext> sent() {
        ArgumentCaptor<RoutingContext> c = ArgumentCaptor.forClass(RoutingContext.class);
        verify(routingService, atLeast(0)).dispatchAfterCommit(c.capture());
        verifyNoMoreInteractions(routingService);
        return c.getAllValues();
    }

    private static final String MY_REQUEST = "/home/self-service?tab=my-requests&request=" + REQUEST_ID;

    @Test
    void submit_tellsTheDesk_notTheAuthor() {
        phoneType();
        service.submitRequest(PROFILE_ID, submission(Map.of("personalPhone", "20 222 222")), EMPLOYEE);

        assertThat(sent()).singleElement().satisfies(c -> {
            assertThat(c.getEventCode()).isEqualTo("REQUEST_SUBMITTED");
            assertThat(c.getPaysId()).isEqualTo(1L);
            assertThat(c.getActorUserId()).isEqualTo(100L);
            assertThat(c.getEntityType()).isEqualTo(NotificationEntityType.REQUEST);
            assertThat(c.getLink()).isNull();
        });
    }

    @Test
    void takeCharge_tellsTheEmployee_takingOverTellsTheColleague() {
        phoneType();
        request(RequestStatus.SUBMITTED, asked("personalPhone", "20 111 111", "20 222 222"));
        service.takeCharge(REQUEST_ID, HR);
        service.takeCharge(REQUEST_ID, HR);     // nothing new: nobody told twice
        service.takeCharge(REQUEST_ID, HR_2);

        assertThat(sent()).extracting(RoutingContext::getEventCode, RoutingContext::getSubjectUserId, RoutingContext::getLink)
                .containsExactly(tuple("REQUEST_TAKEN_IN_CHARGE", 100L, MY_REQUEST),
                                 tuple("REQUEST_TAKEN_OVER", 200L, null));
    }

    @Test
    void decision_tellsTheEmployeeOnce_withTheAnswer() {
        phoneType();
        request(RequestStatus.SUBMITTED, asked("personalPhone", "20 111 111", "20 222 222"));
        service.processRequest(REQUEST_ID, accept("C'est fait"), null, HR);

        assertThat(sent()).singleElement().satisfies(c -> {
            assertThat(c.getEventCode()).isEqualTo("REQUEST_APPROVED");
            assertThat(c.getSubjectUserId()).isEqualTo(100L);
            assertThat(c.getLink()).isEqualTo(MY_REQUEST);
            assertThat(c.getTemplateVars()).containsEntry("answer", "Réponse : C'est fait");
        });
    }

    @Test
    void bankFirstApproval_tellsTheSecondApprovers_andTheEmployee() {
        bankType();
        request(RequestStatus.SUBMITTED, asked("iban", "TN5900000000000000001111", "TN5900000000000000002222"));
        service.processRequest(REQUEST_ID, accept((String) null), null, HR_BANK);

        assertThat(sent()).extracting(RoutingContext::getEventCode, RoutingContext::getActorUserId,
                        RoutingContext::getSubjectUserId, RoutingContext::getExcludedUserId)
                .containsExactly(tuple("REQUEST_TAKEN_IN_CHARGE", null, 100L, null),
                                 tuple("REQUEST_SECOND_APPROVAL", 200L, null, 100L));
    }

    @Test
    void thirdBankRequestInAMonth_isReported() {
        bankType();
        when(requestRepo.countBankDetailRequestsSince(eq(PROFILE_ID), any())).thenReturn(2L, 3L);
        service.submitRequest(PROFILE_ID, submission(Map.of("iban", "TN5900000000000000002222")), EMPLOYEE);
        service.submitRequest(PROFILE_ID, submission(Map.of("iban", "TN5900000000000000003333")), EMPLOYEE);

        assertThat(sent()).extracting(RoutingContext::getEventCode)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_SUBMITTED", "REQUEST_BANK_FREQUENCY");
    }
}
