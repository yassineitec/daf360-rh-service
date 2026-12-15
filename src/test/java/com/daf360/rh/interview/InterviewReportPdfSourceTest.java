package com.daf360.rh.interview;

import com.daf360.rh.domain.Candidate;
import com.daf360.rh.domain.CandidateInterview;
import com.daf360.rh.domain.CandidateInterviewInterviewer;
import com.daf360.rh.domain.CandidateInterviewReport;
import com.daf360.rh.domain.InterviewType;
import com.daf360.rh.domain.enums.InterviewOpinion;
import com.daf360.rh.domain.enums.InterviewStatus;
import com.daf360.rh.dto.interview.InterviewAnswerDto;
import com.daf360.rh.dto.interview.InterviewReportPdfSource;
import com.daf360.rh.dto.interview.UserPickerDto;
import com.daf360.rh.exception.ResourceNotFoundException;
import com.daf360.rh.notification.InterviewNotifier;
import com.daf360.rh.repository.CandidateInterviewInterviewerRepository;
import com.daf360.rh.repository.CandidateInterviewReportRepository;
import com.daf360.rh.repository.CandidateInterviewRepository;
import com.daf360.rh.repository.CandidateRepository;
import com.daf360.rh.repository.InterviewTypeRepository;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.CandidateInterviewService;
import com.daf360.rh.service.InterviewAccess;
import com.daf360.rh.service.InterviewQuestionnaireService;
import com.daf360.rh.service.PaysTimezoneService;
import com.daf360.rh.service.calendar.GraphCalendarService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InterviewReportPdfSourceTest {

    @Mock CandidateInterviewRepository interviewRepo;
    @Mock CandidateInterviewInterviewerRepository panelRepo;
    @Mock InterviewTypeRepository typeRepo;
    @Mock CandidateRepository candidateRepo;
    @Mock TenantService tenantService;
    @Mock JdbcTemplate jdbcTemplate;
    @Mock GraphCalendarService graphCalendarService;
    @Mock CandidateInterviewReportRepository reportRepo;
    @Mock InterviewAccess access;
    @Mock InterviewNotifier notifier;
    @Mock PaysTimezoneService paysTimezoneService;
    @Mock InterviewQuestionnaireService questionnaire;
    @InjectMocks CandidateInterviewService service;

    static final long CAND = 7L, IV = 70L, R1 = 701L, R2 = 702L, AUTHOR1 = 11L, AUTHOR2 = 12L;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        Candidate c = new Candidate();
        c.setId(CAND);
        c.setPaysId(179L);
        c.setFirstName("Candidat");
        c.setLastName("Test");
        c.setAppliedPosition("Ingénieur structure");
        when(candidateRepo.findById(CAND)).thenReturn(Optional.of(c));
        when(tenantService.getEffectivePaysId()).thenReturn(179L);

        CandidateInterview iv = CandidateInterview.builder().id(IV).candidateId(CAND).interviewTypeId(3L)
                .scheduledAt(OffsetDateTime.of(2026, 12, 10, 9, 30, 0, 0, ZoneOffset.UTC))
                .location("Tunis").status(InterviewStatus.DONE).sequenceNumber(1).createdBy(1L).build();
        when(interviewRepo.findById(IV)).thenReturn(Optional.of(iv));

        CandidateInterviewReport r1 = CandidateInterviewReport.builder().id(R1).interviewId(IV).authorUserId(AUTHOR1)
                .summary("Bon profil").opinion(InterviewOpinion.FAVORABLE)
                .submittedAt(OffsetDateTime.of(2026, 12, 10, 11, 0, 0, 0, ZoneOffset.UTC)).build();
        CandidateInterviewReport r2 = CandidateInterviewReport.builder().id(R2).interviewId(IV).authorUserId(AUTHOR2)
                .summary("À revoir").opinion(InterviewOpinion.RESERVED)
                .submittedAt(OffsetDateTime.of(2026, 12, 10, 12, 0, 0, 0, ZoneOffset.UTC)).build();
        when(reportRepo.findByInterviewIdInOrderBySubmittedAtAsc(List.of(IV))).thenReturn(List.of(r1, r2));

        when(typeRepo.findById(3L)).thenReturn(Optional.of(
                InterviewType.builder().id(3L).paysId(179L).name("Entretien RH").build()));
        when(panelRepo.findByInterviewIdOrderByIdAsc(IV)).thenReturn(List.of(
                CandidateInterviewInterviewer.builder().interviewId(IV).userId(AUTHOR1).build(),
                CandidateInterviewInterviewer.builder().interviewId(IV).userId(AUTHOR2).build()));
        when(jdbcTemplate.query(contains("fullName"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(new UserPickerDto(AUTHOR1, "Évaluateur A"), new UserPickerDto(AUTHOR2, "Évaluateur B")));
        when(questionnaire.answersByReport(List.of(R2))).thenReturn(Map.of(R2, List.of(
                new InterviewAnswerDto(1L, "Communication", null, "RATING", 1, 5, 0, null, new BigDecimal("4"), List.of()))));
    }

    @Test
    void author_getsHisPv_withRankPanelAndAnswers() {
        when(access.canReadAllReports()).thenReturn(false);
        when(access.currentUserId()).thenReturn(AUTHOR2);

        InterviewReportPdfSource s = service.reportPdfSource(CAND, IV, R2);

        assertThat(s.reportRank()).isEqualTo(2);
        assertThat(s.candidateName()).isEqualTo("Candidat Test");
        assertThat(s.appliedPosition()).isEqualTo("Ingénieur structure");
        assertThat(s.interviewTypeName()).isEqualTo("Entretien RH");
        assertThat(s.evaluatorNames()).containsExactly("Évaluateur A", "Évaluateur B");
        assertThat(s.authorName()).isEqualTo("Évaluateur B");
        assertThat(s.opinion()).isEqualTo("RESERVED");
        assertThat(s.summary()).isEqualTo("À revoir");
        assertThat(s.scheduledAt()).isEqualTo(LocalDateTime.of(2026, 12, 10, 9, 30));
        assertThat(s.location()).isEqualTo("Tunis");
        assertThat(s.visio()).isFalse();
        assertThat(s.answers()).hasSize(1);
        assertThat(s.result()).isNull();
        assertThat(s.validatedOn()).isNull();
    }

    @Test
    void hrReader_getsAnyPv() {
        when(access.canReadAllReports()).thenReturn(true);
        assertThat(service.reportPdfSource(CAND, IV, R2).authorName()).isEqualTo("Évaluateur B");
    }

    @Test
    void otherPanelMember_isRefused() {
        when(access.canReadAllReports()).thenReturn(false);
        when(access.currentUserId()).thenReturn(AUTHOR1);
        assertThatThrownBy(() -> service.reportPdfSource(CAND, IV, R2)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void reportOfAnotherInterview_isNotFound() {
        when(access.canReadAllReports()).thenReturn(true);
        assertThatThrownBy(() -> service.reportPdfSource(CAND, IV, 999L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void interviewOfAnotherCandidate_isNotFound() {
        when(access.canReadAllReports()).thenReturn(true);
        assertThatThrownBy(() -> service.reportPdfSource(8L, IV, R1)).isInstanceOf(ResourceNotFoundException.class);
    }
}
