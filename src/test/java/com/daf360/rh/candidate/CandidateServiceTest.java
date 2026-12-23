package com.daf360.rh.candidate;

import com.daf360.rh.domain.Candidate;
import com.daf360.rh.domain.CandidateInterview;
import com.daf360.rh.domain.enums.CandidateStatus;
import com.daf360.rh.domain.enums.InterviewResult;
import com.daf360.rh.domain.enums.InterviewStatus;
import com.daf360.rh.dto.candidate.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.mapper.CandidateMapper;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.repository.CandidateInterviewRepository;
import com.daf360.rh.repository.CandidateRepository;
import com.daf360.rh.repository.ItProvisioningRepository;
import com.daf360.rh.service.AuditService;
import com.daf360.rh.service.CandidateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CandidateServiceTest {

    @Mock CandidateRepository      candidateRepo;
    @Mock ItProvisioningRepository itProvRepo;
    @Mock CandidateMapper          mapper;
    @Mock AuditService             auditService;
    @Mock JdbcTemplate             jdbc;
    @Mock NotificationRoutingService notificationRoutingService;
    @Mock CandidateInterviewRepository interviewRepo;
    @Mock com.daf360.rh.service.DemandFillService demandFillService;
    @Mock com.daf360.rh.service.sharepoint.CandidateCvMirror cvMirror;   // V166
    @Mock com.daf360.rh.service.CandidateCvHandover cvHandover;           // V166

    @InjectMocks CandidateService service;

    private static final Long ACTOR_ID = 42L;
    private static final Long PAYS_ID  = 1L;

    // ── Fixtures ──────────────────────────────────────────────────────────────

    private Candidate pendingCandidate(Long id) {
        return Candidate.builder()
                .id(id)
                .firstName("Alice")
                .lastName("Martin")
                .emailPersonal("alice.martin@example.com")
                .paysId(PAYS_ID)
                .status(CandidateStatus.PENDING)
                .createdBy(ACTOR_ID)
                .createdAt(OffsetDateTime.now())
                .updatedAt(OffsetDateTime.now())
                .build();
    }

    private CandidateResponse stubResponse(Candidate c) {
        CandidateResponse r = new CandidateResponse();
        r.setId(c.getId());
        r.setStatus(c.getStatus());
        r.setEmailPersonal(c.getEmailPersonal());
        return r;
    }

    @BeforeEach
    void stubItProvRepo() {
        // By default no provisioning exists for any candidate. lenient: the guard-clause tests
        // throw before ever reaching this lookup, and strict stubs fail them for it.
        lenient().when(itProvRepo.findByCandidateId(anyLong())).thenReturn(Optional.empty());
    }

    // ── createCandidate ───────────────────────────────────────────────────────

    @Test
    void createCandidate_success() {
        CreateCandidateRequest req = new CreateCandidateRequest();
        req.setFirstName("Alice");
        req.setLastName("Martin");
        req.setEmailPersonal("alice.martin@example.com");
        req.setPaysId(PAYS_ID);

        Candidate entity = pendingCandidate(null);
        Candidate saved  = pendingCandidate(1L);

        when(candidateRepo.existsByEmailPersonalIgnoreCaseAndStatusIn(eq(req.getEmailPersonal()), anyCollection()))
                .thenReturn(false);
        when(mapper.toEntity(req)).thenReturn(entity);
        when(candidateRepo.save(entity)).thenReturn(saved);
        when(mapper.toResponse(saved)).thenReturn(stubResponse(saved));

        CandidateResponse result = service.createCandidate(req, ACTOR_ID);

        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getStatus()).isEqualTo(CandidateStatus.PENDING);
        verify(candidateRepo).save(entity);
        verify(auditService).log(eq(ACTOR_ID.toString()), eq("CREATE"), eq("CANDIDATE"),
                eq(1L), isNull(), anyString());
    }

    @Test
    void createCandidate_duplicateEmail_throwsConflict() {
        CreateCandidateRequest req = new CreateCandidateRequest();
        req.setEmailPersonal("duplicate@example.com");
        req.setPaysId(PAYS_ID);

        when(candidateRepo.existsByEmailPersonalIgnoreCaseAndStatusIn(eq("duplicate@example.com"), anyCollection()))
                .thenReturn(true);

        assertThatThrownBy(() -> service.createCandidate(req, ACTOR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.CANDIDATE_EMAIL_DUPLICATE));

        verify(candidateRepo, never()).save(any());
    }

    /** V137: an e-mail whose earlier candidatures are all over (archived, rejected) applies again. */
    @Test
    @SuppressWarnings("unchecked")
    void createCandidate_emailOfAnArchivedCandidature_isAccepted() {
        CreateCandidateRequest req = new CreateCandidateRequest();
        req.setFirstName("Alice");
        req.setLastName("Martin");
        req.setEmailPersonal("alice.martin@example.com");
        req.setPaysId(PAYS_ID);

        Candidate entity = pendingCandidate(null);
        Candidate saved  = pendingCandidate(2L);
        org.mockito.ArgumentCaptor<java.util.Collection<CandidateStatus>> statuses =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        when(candidateRepo.existsByEmailPersonalIgnoreCaseAndStatusIn(eq("alice.martin@example.com"), statuses.capture()))
                .thenReturn(false);
        when(mapper.toEntity(req)).thenReturn(entity);
        when(candidateRepo.save(entity)).thenReturn(saved);
        when(mapper.toResponse(saved)).thenReturn(stubResponse(saved));

        assertThat(service.createCandidate(req, ACTOR_ID).getId()).isEqualTo(2L);
        // Only a candidature still in progress blocks the e-mail.
        assertThat(statuses.getValue())
                .doesNotContain(CandidateStatus.ARCHIVED, CandidateStatus.REJECTED, CandidateStatus.HIRED)
                .contains(CandidateStatus.PENDING, CandidateStatus.OFFER_SENT, CandidateStatus.HR_IN_PROGRESS);
    }

    // ── acceptCandidate ───────────────────────────────────────────────────────

    /** One held interview, validated PASS — what the acceptance gate requires. */
    private void stubPassedInterview(Long candidateId) {
        when(interviewRepo.findByCandidateIdOrderBySequenceNumber(candidateId)).thenReturn(List.of(
                CandidateInterview.builder()
                        .candidateId(candidateId)
                        .status(InterviewStatus.DONE)
                        .result(InterviewResult.PASS)
                        .build()));
    }

    @Test
    void acceptCandidate_validated_opensNoItFileYet() {
        Candidate candidate = pendingCandidate(10L);
        when(candidateRepo.findById(10L)).thenReturn(Optional.of(candidate));
        when(candidateRepo.save(candidate)).thenReturn(candidate);
        when(mapper.toResponse(candidate)).thenReturn(stubResponse(candidate));
        stubPassedInterview(10L);

        service.acceptCandidate(10L, ACTOR_ID);

        assertThat(candidate.getStatus()).isEqualTo(CandidateStatus.ACCEPTED);
        assertThat(candidate.getAcceptedBy()).isEqualTo(ACTOR_ID);
        assertThat(candidate.getAcceptedAt()).isNotNull();

        // The candidature only moves on to the offer: IT and HR are told once the salary is
        // agreed (HiringHandoffService), not here.
        verify(itProvRepo, never()).save(any());
        verify(notificationRoutingService, never()).resolveAndDispatch(any());

        verify(auditService).log(eq(ACTOR_ID.toString()), eq("ACCEPT"), eq("CANDIDATE"),
                eq(10L), anyString(), anyString());
    }

    @Test
    void acceptCandidate_notPending_throwsStatusInvalid() {
        Candidate candidate = pendingCandidate(10L);
        candidate.setStatus(CandidateStatus.ACCEPTED);

        when(candidateRepo.findById(10L)).thenReturn(Optional.of(candidate));

        assertThatThrownBy(() -> service.acceptCandidate(10L, ACTOR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.CANDIDATE_STATUS_INVALID));

        verify(candidateRepo, never()).save(any());
        verify(itProvRepo,    never()).save(any());
    }

    @Test
    void acceptCandidate_notFound_throwsNotFound() {
        when(candidateRepo.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.acceptCandidate(99L, ACTOR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.CANDIDATE_NOT_FOUND));
    }

    // ── rejectCandidate ───────────────────────────────────────────────────────

    @Test
    void rejectCandidate_pendingCandidate_setsStatusAndReason() {
        Candidate candidate = pendingCandidate(10L);
        when(candidateRepo.findById(10L)).thenReturn(Optional.of(candidate));
        when(candidateRepo.save(candidate)).thenReturn(candidate);
        when(mapper.toResponse(candidate)).thenReturn(stubResponse(candidate));

        RejectCandidateRequest req = new RejectCandidateRequest();
        req.setRejectionReason("Profil ne correspond pas au poste");

        service.rejectCandidate(10L, req, ACTOR_ID);

        assertThat(candidate.getStatus()).isEqualTo(CandidateStatus.REJECTED);
        assertThat(candidate.getRejectionReason()).isEqualTo("Profil ne correspond pas au poste");

        verify(auditService).log(eq(ACTOR_ID.toString()), eq("REJECT"), eq("CANDIDATE"),
                eq(10L), anyString(), contains("REJECTED"));
    }

    @Test
    void rejectCandidate_notPending_throwsStatusInvalid() {
        Candidate candidate = pendingCandidate(10L);
        candidate.setStatus(CandidateStatus.REJECTED);

        when(candidateRepo.findById(10L)).thenReturn(Optional.of(candidate));

        RejectCandidateRequest req = new RejectCandidateRequest();
        req.setRejectionReason("Déjà rejeté");

        assertThatThrownBy(() -> service.rejectCandidate(10L, req, ACTOR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.CANDIDATE_STATUS_INVALID));

        verify(candidateRepo, never()).save(any());
    }
}
