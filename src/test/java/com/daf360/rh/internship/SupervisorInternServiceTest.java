package com.daf360.rh.internship;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.InternshipHistory;
import com.daf360.rh.domain.enums.InternshipEvent;
import com.daf360.rh.domain.enums.InternshipStatus;
import com.daf360.rh.dto.internship.MyInternDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.InternDocumentRepository;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipHistoryRepository;
import com.daf360.rh.repository.InternshipRepository;
import com.daf360.rh.service.SupervisorInternService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.RecordComponent;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SupervisorInternServiceTest {
    static final long TN = 179L, SUP = 20L, OTHER = 21L;

    InternshipRepository internshipRepo = mock(InternshipRepository.class);
    InternRepository internRepo = mock(InternRepository.class);
    InternshipHistoryRepository historyRepo = mock(InternshipHistoryRepository.class);
    InternHistoryWriter history = new InternHistoryWriter(historyRepo);
    InternLookups lookups = mock(InternLookups.class);
    InternshipClock clock = mock(InternshipClock.class);
    InternMapper mapper = new InternMapper(internRepo, internshipRepo, mock(InternDocumentRepository.class), historyRepo,
            lookups, clock, mock(InternshipCurrency.class));
    com.daf360.rh.service.InternMeetingService meetings = mock(com.daf360.rh.service.InternMeetingService.class);
    SupervisorInternService service = new SupervisorInternService(internshipRepo, internRepo, history, mapper, meetings);

    Intern intern, archivedIntern;
    Internship mine, archivedOne;

    @BeforeEach void setUp() {
        when(clock.today(any())).thenReturn(LocalDate.of(2026, 12, 18));
        intern = Intern.builder().id(5L).paysId(TN).firstName("Sami").lastName("Ben Ali").matricule("STG-2026-0001")
                .schoolLabel("ENIT").specialty("Info").studyLevelValueId(2L).archived(false).build();
        archivedIntern = Intern.builder().id(7L).paysId(TN).firstName("Old").lastName("One").archived(true).build();
        mine = Internship.builder().id(50L).internId(5L).reference("ST-2026-0001").typeValueId(30L).departmentId(4L)
                .supervisorUserId(SUP).startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2027, 1, 31))
                .hrAppraisal("secret RH").closed(false).build();
        archivedOne = Internship.builder().id(70L).internId(7L).reference("ST-2025-0001").typeValueId(30L).departmentId(4L)
                .supervisorUserId(SUP).startDate(LocalDate.of(2025, 7, 1)).endDate(LocalDate.of(2025, 8, 31)).closed(false).build();
        when(internRepo.findAllById(any())).thenReturn(List.of(intern, archivedIntern));
        when(internRepo.findById(5L)).thenReturn(Optional.of(intern));
        when(internRepo.findById(7L)).thenReturn(Optional.of(archivedIntern));
        when(internshipRepo.findById(50L)).thenReturn(Optional.of(mine));
        when(internshipRepo.findByIdForUpdate(50L)).thenReturn(Optional.of(mine));
        when(internshipRepo.findByIdForUpdate(70L)).thenReturn(Optional.of(archivedOne));
        when(internshipRepo.findInternIdById(50L)).thenReturn(Optional.of(5L));
        when(internshipRepo.findInternIdById(70L)).thenReturn(Optional.of(7L));
        when(internRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(intern));
        when(internRepo.findByIdForUpdate(7L)).thenReturn(Optional.of(archivedIntern));
        when(internshipRepo.findBySupervisorUserIdOrderByStartDateDescIdDesc(SUP)).thenReturn(List.of(mine, archivedOne));
        when(lookups.listLabels(any())).thenReturn(Map.of(30L, "PFE", 2L, "Licence 2"));
        when(lookups.departmentLabels(any())).thenReturn(Map.of(4L, "IT"));
    }

    static void fails(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(code);
    }

    @Test void list_onlyTheSupervisorsInternships_noPermissionNeeded() {
        List<MyInternDto> list = service.list(SUP);
        verify(internshipRepo).findBySupervisorUserIdOrderByStartDateDescIdDesc(SUP);
        assertThat(list).extracting(MyInternDto::reference).containsExactly("ST-2026-0001", "ST-2025-0001");
        MyInternDto first = list.get(0);
        assertThat(first.internName()).isEqualTo("Sami Ben Ali");
        assertThat(first.schoolName()).isEqualTo("ENIT");
        assertThat(first.typeLabel()).isEqualTo("PFE");
        assertThat(first.studyLevelLabel()).isEqualTo("Licence 2");
        assertThat(first.departmentLabel()).isEqualTo("IT");
        assertThat(first.status()).isEqualTo(InternshipStatus.IN_PROGRESS);
    }

    @Test void dto_neverCarriesTheHrAppraisal() {
        assertThat(Arrays.stream(MyInternDto.class.getRecordComponents()).map(RecordComponent::getName))
                .noneMatch(n -> n.toLowerCase().contains("hr"));
    }

    @Test void appraisalEditable_onlyWhenNotArchived() {
        List<MyInternDto> list = service.list(SUP);
        assertThat(list.get(0).appraisalEditable()).isTrue();
        assertThat(list.get(1).archived()).isTrue();
        assertThat(list.get(1).appraisalEditable()).isFalse();
    }

    @Test void detail_ofSomeoneElsesInternship_is404() {
        fails(() -> service.detail(50L, OTHER), ErrorCode.INTERNSHIP_NOT_FOUND);
        when(internshipRepo.findById(99L)).thenReturn(Optional.empty());
        fails(() -> service.detail(99L, SUP), ErrorCode.INTERNSHIP_NOT_FOUND);
        assertThat(service.detail(50L, SUP).internshipId()).isEqualTo(50L);
    }

    @Test void saveAppraisal_bySupervisor() {
        MyInternDto dto = service.saveAppraisal(50L, "  Très impliqué  ", SUP);
        assertThat(mine.getSupervisorAppraisal()).isEqualTo("Très impliqué");
        assertThat(mine.getSupervisorAppraisalBy()).isEqualTo(SUP);
        assertThat(mine.getSupervisorAppraisalAt()).isNotNull();
        assertThat(mine.getHrAppraisal()).isEqualTo("secret RH");
        assertThat(dto.supervisorAppraisal()).isEqualTo("Très impliqué");
        ArgumentCaptor<InternshipHistory> c = ArgumentCaptor.forClass(InternshipHistory.class);
        verify(historyRepo).save(c.capture());
        assertThat(c.getValue().getEvent()).isEqualTo(InternshipEvent.SUPERVISOR_APPRAISAL);
        assertThat(c.getValue().getDetails()).isEqualTo("Appréciation encadrant saisie");
        assertThat(c.getValue().getInternId()).isEqualTo(5L);
        assertThat(c.getValue().getActorUserId()).isEqualTo(SUP);
        verify(internshipRepo).save(mine);
    }

    @Test void saveAppraisal_byNonSupervisor_is404() {
        fails(() -> service.saveAppraisal(50L, "x", OTHER), ErrorCode.INTERNSHIP_NOT_FOUND);
        verify(internshipRepo, never()).save(any());
    }

    @Test void saveAppraisal_archived_isReadOnly() {
        fails(() -> service.saveAppraisal(70L, "x", SUP), ErrorCode.INTERN_ARCHIVED);
    }

    @Test void saveAppraisal_tooLong_isInvalid() {
        fails(() -> service.saveAppraisal(50L, "x".repeat(5000), SUP), ErrorCode.INTERN_INVALID);
    }

    @Test void saveAppraisal_locksInternThenInternship() {
        service.saveAppraisal(50L, "ok", SUP);
        org.mockito.InOrder order = inOrder(internRepo, internshipRepo);
        order.verify(internRepo).findByIdForUpdate(5L);
        order.verify(internshipRepo).findByIdForUpdate(50L);
        verify(internshipRepo, never()).findById(any());
        verify(internRepo, never()).findById(any());
    }

    @Test void saveAppraisal_cancelledInternship_isRefused() {
        mine.setManualStatus(com.daf360.rh.domain.enums.InternshipManualStatus.CANCELLED);
        assertThatThrownBy(() -> service.saveAppraisal(50L, "x", SUP)).isInstanceOf(AppException.class)
                .hasMessageContaining("Stage annulé").extracting("errorCode").isEqualTo(ErrorCode.INTERNSHIP_INVALID_TRANSITION);
        verify(internshipRepo, never()).save(any());
        assertThat(service.list(SUP).get(0).appraisalEditable()).isFalse();
    }

    @Test void list_carriesThePendingFeedbackCount_fromOneBatchedCall() {
        when(internshipRepo.findBySupervisorUserIdOrderByStartDateDescIdDesc(SUP)).thenReturn(List.of(mine, archivedOne));
        when(meetings.pendingFeedbackCounts(List.of(mine, archivedOne))).thenReturn(java.util.Map.of(50L, 3));
        List<MyInternDto> list = service.list(SUP);
        assertThat(list).extracting(MyInternDto::pendingFeedbackCount).containsExactly(3, 0);
        verify(meetings, times(1)).pendingFeedbackCounts(any());
    }
}
