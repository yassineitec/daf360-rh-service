package com.daf360.rh.internship;

import com.daf360.rh.domain.*;
import com.daf360.rh.domain.enums.*;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.*;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.InternMeetingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InternMeetingServiceTest {
    static final long TN = 179L, EG = 53L, ME = 10L, SUP = 20L;
    static final ZoneId TUNIS = ZoneId.of("Africa/Tunis");
    static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-18T08:00:00Z");

    InternRepository internRepo = mock(InternRepository.class);
    InternshipRepository internshipRepo = mock(InternshipRepository.class);
    InternshipMeetingRepository meetingRepo = mock(InternshipMeetingRepository.class);
    InternshipMeetingPlanRepository planRepo = mock(InternshipMeetingPlanRepository.class);
    TenantService tenantService = mock(TenantService.class);
    InternAccess access = new InternAccess(tenantService);
    InternshipClock clock = mock(InternshipClock.class);
    InternshipHistoryRepository historyRepo = mock(InternshipHistoryRepository.class);
    InternHistoryWriter history = new InternHistoryWriter(historyRepo);
    MeetingSync sync = mock(MeetingSync.class);
    MeetingNotifier notifier = mock(MeetingNotifier.class);
    MeetingMapper mapper = mock(MeetingMapper.class);
    InternMeetingService service = new InternMeetingService(internRepo, internshipRepo, meetingRepo, planRepo, access, clock,
            history, sync, notifier, mapper, new ObjectMapper());

    /** In-memory internship_meetings. */
    List<InternshipMeeting> db = new ArrayList<>();
    long nextId = 100;
    Intern intern;
    Internship stage;

    @BeforeEach void setUp() {
        as("RH_MANAGE_INTERN_MEETINGS");
        when(tenantService.allows(TN)).thenReturn(true);
        when(tenantService.allows(EG)).thenReturn(false);
        when(clock.zone(any())).thenReturn(TUNIS);
        when(clock.now()).thenReturn(NOW);
        when(clock.today(any())).thenReturn(LocalDate.of(2026, 12, 18));

        intern = Intern.builder().id(5L).paysId(TN).firstName("Sami").lastName("Ben Ali").archived(false).build();
        stage = Internship.builder().id(50L).internId(5L).reference("ST-TN-2026-001").startDate(LocalDate.of(2027, 1, 4))
                .endDate(LocalDate.of(2027, 3, 31)).closed(false).supervisorUserId(SUP).typeValueId(30L).departmentId(4L).build();
        when(internshipRepo.findInternIdById(50L)).thenReturn(Optional.of(5L));
        when(internRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(intern));
        when(internRepo.findById(5L)).thenReturn(Optional.of(intern));
        when(internshipRepo.findByIdForUpdate(50L)).thenReturn(Optional.of(stage));
        when(internshipRepo.findById(50L)).thenReturn(Optional.of(stage));

        when(meetingRepo.save(any())).thenAnswer(inv -> {
            InternshipMeeting m = inv.getArgument(0);
            if (m.getId() == null) m.setId(nextId++);
            if (db.stream().noneMatch(x -> x == m)) db.add(m);
            return m;
        });
        when(meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(50L)).thenAnswer(inv -> db.stream()
                .sorted(Comparator.comparing(InternshipMeeting::getStartAt).thenComparing(InternshipMeeting::getId)).toList());
        when(meetingRepo.maxSeq(50L)).thenAnswer(inv -> db.stream().mapToInt(InternshipMeeting::getSeq).max().orElse(0));
        when(meetingRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> byId(inv.getArgument(0)));
        when(meetingRepo.findById(anyLong())).thenAnswer(inv -> byId(inv.getArgument(0)));
        when(meetingRepo.findInternshipIdById(anyLong())).thenAnswer(inv -> byId(inv.getArgument(0)).map(InternshipMeeting::getInternshipId));
        when(planRepo.save(any())).thenAnswer(inv -> { InternshipMeetingPlan p = inv.getArgument(0); p.setId(900L); return p; });
    }

    @AfterEach void tearDown() { SecurityContextHolder.clearContext(); }

    Optional<InternshipMeeting> byId(Long id) { return db.stream().filter(m -> m.getId().equals(id)).findFirst(); }

    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }

    static OffsetDateTime t(String s) { return OffsetDateTime.parse(s); }

    InternshipMeeting existing(long id, int seq, String start, MeetingStatus st) {
        OffsetDateTime s = t(start);
        InternshipMeeting m = InternshipMeeting.builder().id(id).internshipId(50L).seq(seq).startAt(s).endAt(s.plusHours(1))
                .status(st).isFinal(false).organizerUserId(ME).syncStatus(MeetingSyncStatus.OK).reminderCount(0).createdBy(ME).build();
        if (st == MeetingStatus.POSTPONED) m.setPostponedFrom(s.minusDays(1));
        db.add(m);
        return m;
    }

    void now(String instant) { when(clock.now()).thenReturn(t(instant)); }

    List<InternshipHistory> events() {
        ArgumentCaptor<InternshipHistory> c = ArgumentCaptor.forClass(InternshipHistory.class);
        verify(historyRepo, atLeast(0)).save(c.capture());
        return c.getAllValues();
    }

    @SuppressWarnings("unchecked")
    List<Long> pushed() {
        ArgumentCaptor<Collection<Long>> c = ArgumentCaptor.forClass(Collection.class);
        verify(sync, atLeast(0)).pushAfterCommit(c.capture());
        return c.getAllValues().stream().flatMap(Collection::stream).distinct().toList();
    }

    @SuppressWarnings("unchecked")
    List<MeetingSync.GraphRef> cancelledRefs() {
        ArgumentCaptor<List<MeetingSync.GraphRef>> c = ArgumentCaptor.forClass(List.class);
        verify(sync, atLeast(0)).cancelAfterCommit(c.capture(), any());
        return c.getAllValues().stream().flatMap(List::stream).toList();
    }

    static void fails(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(code);
    }
    static void fails(ThrowingCallable call, ErrorCode code, String fragment) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).hasMessageContaining(fragment)
                .extracting("errorCode").isEqualTo(code);
    }

    void nothingSaved() {
        verify(meetingRepo, never()).save(any());
        verify(planRepo, never()).save(any());
    }

    // ── 1. planification ──
    @Test void plan_weekly_createsOneMeetingPerWeekUntilTheEnd() {
        service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2027-01-04T09:00:00Z"), 60, null), ME);

        assertThat(db).hasSize(13);
        assertThat(db).extracting(InternshipMeeting::getSeq).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13);
        assertThat(db.get(0).getStartAt().toInstant()).isEqualTo(Instant.parse("2027-01-04T09:00:00Z"));
        assertThat(db.get(12).getStartAt().atZoneSameInstant(TUNIS).toLocalDate()).isEqualTo(LocalDate.of(2027, 3, 29));
        assertThat(db).allMatch(m -> m.getStatus() == MeetingStatus.PLANNED && m.getSyncStatus() == MeetingSyncStatus.PENDING
                && m.getOrganizerUserId() == ME && m.durationMinutes() == 60 && m.getPlanId() == 900L);
        assertThat(db).filteredOn(InternshipMeeting::getIsFinal).extracting(InternshipMeeting::getSeq).containsExactly(13);

        ArgumentCaptor<InternshipMeetingPlan> plan = ArgumentCaptor.forClass(InternshipMeetingPlan.class);
        verify(planRepo).save(plan.capture());
        assertThat(plan.getValue().getMeetingsCreated()).isEqualTo(13);
        assertThat(plan.getValue().getMeetingsReplaced()).isZero();
        assertThat(plan.getValue().getTimeZone()).isEqualTo("Africa/Tunis");
        assertThat(plan.getValue().getUntilDate()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(plan.getValue().getCustomStarts()).isNull();

        assertThat(events()).extracting(InternshipHistory::getEvent).containsExactly(InternshipEvent.MEETINGS_PLANNED);
        @SuppressWarnings("unchecked") ArgumentCaptor<List<InternshipMeeting>> created = ArgumentCaptor.forClass(List.class);
        verify(notifier).planned(eq(intern), eq(stage), created.capture(), eq(ME));
        assertThat(created.getValue()).hasSize(13);
        assertThat(pushed()).containsExactlyInAnyOrderElementsOf(db.stream().map(InternshipMeeting::getId).toList());
    }

    @Test void plan_custom_storesTheInstantsAsJson() {
        service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.CUSTOM, null, 30,
                List.of(t("2027-02-10T09:00:00Z"), t("2027-01-20T15:00:00Z"))), ME);
        assertThat(db).extracting(InternshipMeeting::getSeq).containsExactly(1, 2);
        assertThat(db.get(0).getStartAt().toInstant()).isEqualTo(Instant.parse("2027-01-20T15:00:00Z"));
        ArgumentCaptor<InternshipMeetingPlan> plan = ArgumentCaptor.forClass(InternshipMeetingPlan.class);
        verify(planRepo).save(plan.capture());
        assertThat(plan.getValue().getCustomStarts()).startsWith("[\"2027-01-20T16:00+01:00\"");
    }

    // ── 2. droits, périmètre, états ──
    @Test void plan_withoutTheRight_is403() {
        as("RH_MANAGE_INTERNS");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2027-01-04T09:00:00Z"), 60, null), ME),
                ErrorCode.FORBIDDEN);
        nothingSaved();
    }

    @Test void plan_outOfScope_is404() {
        intern.setPaysId(EG);
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2027-01-04T09:00:00Z"), 60, null), ME),
                ErrorCode.INTERNSHIP_NOT_FOUND);
        nothingSaved();
    }

    @Test void plan_archived_is409() {
        intern.setArchived(true);
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2027-01-04T09:00:00Z"), 60, null), ME),
                ErrorCode.INTERN_ARCHIVED);
        nothingSaved();
    }

    @Test void plan_cancelledOrClosedInternship_is422() {
        stage.setManualStatus(InternshipManualStatus.CANCELLED);
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2027-01-04T09:00:00Z"), 60, null), ME),
                ErrorCode.INTERNSHIP_INVALID_TRANSITION, "annulé");
        stage.setManualStatus(null);
        stage.setClosed(true);
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2027-01-04T09:00:00Z"), 60, null), ME),
                ErrorCode.INTERNSHIP_INVALID_TRANSITION, "clôturé");
        nothingSaved();
    }

    // ── 3. contrôles ──
    @Test void plan_controls_400() {
        OffsetDateTime first = t("2027-01-04T09:00:00Z");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, first, 10, null), ME),
                ErrorCode.INTERN_MEETING_INVALID, "Durée");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, first, 500, null), ME),
                ErrorCode.INTERN_MEETING_INVALID, "Durée");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2026-12-17T09:00:00Z"), 60, null), ME),
                ErrorCode.INTERN_MEETING_INVALID, "dans le passé");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2027-01-03T09:00:00Z"), 60, null), ME),
                ErrorCode.INTERN_MEETING_INVALID, "précède le début du stage");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.CUSTOM, null, 60,
                List.of(t("2027-02-01T09:00:00Z"), t("2027-04-01T09:00:00Z"))), ME), ErrorCode.INTERN_MEETING_INVALID, "dépasse la fin");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, null, 60, null), ME),
                ErrorCode.INTERN_MEETING_INVALID, "première réunion");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(null, first, 60, null), ME),
                ErrorCode.INTERN_MEETING_INVALID, "Fréquence");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.CUSTOM, null, 60, List.of()), ME),
                ErrorCode.INTERN_MEETING_INVALID, "Dates libres");
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.WEEKLY, t("2027-04-05T09:00:00Z"), 60, null), ME),
                ErrorCode.INTERN_MEETING_INVALID, "Aucune réunion");
        nothingSaved();
        verifyNoInteractions(sync, notifier);
    }

    // ── 4–5. replanification ──
    @Test void replan_replacesUpcomingMeetings_keepsHeldOnes_continuesNumbering() {
        InternshipMeeting held = existing(1, 1, "2026-12-10T09:00:00Z", MeetingStatus.DONE);
        InternshipMeeting m2 = existing(2, 2, "2026-12-20T09:00:00Z", MeetingStatus.PLANNED);
        m2.setGraphEventId("ev2"); m2.setGraphOrganizerEmail("rh@arx.ing");
        InternshipMeeting m3 = existing(3, 3, "2027-01-15T09:00:00Z", MeetingStatus.POSTPONED);
        m3.setGraphEventId("ev3"); m3.setGraphOrganizerEmail("rh@arx.ing");

        service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.BIWEEKLY, t("2027-01-11T09:00:00Z"), 60, null), ME);

        assertThat(held.getStatus()).isEqualTo(MeetingStatus.DONE);
        assertThat(m2.getStatus()).isEqualTo(MeetingStatus.CANCELLED);
        assertThat(m3.getStatus()).isEqualTo(MeetingStatus.CANCELLED);
        assertThat(m2.getCancelReason()).startsWith("Replanification");
        assertThat(m2.getCancelledBy()).isEqualTo(ME);
        List<InternshipMeeting> fresh = db.stream().filter(m -> m.getId() >= 100).toList();
        assertThat(fresh).extracting(InternshipMeeting::getSeq).containsExactly(4, 5, 6, 7, 8, 9);
        ArgumentCaptor<InternshipMeetingPlan> plan = ArgumentCaptor.forClass(InternshipMeetingPlan.class);
        verify(planRepo).save(plan.capture());
        assertThat(plan.getValue().getMeetingsReplaced()).isEqualTo(2);
        assertThat(cancelledRefs()).containsExactly(new MeetingSync.GraphRef("rh@arx.ing", "ev2"), new MeetingSync.GraphRef("rh@arx.ing", "ev3"));
        assertThat(db).filteredOn(InternshipMeeting::getIsFinal).extracting(InternshipMeeting::getSeq).containsExactly(9);
    }

    @Test void replan_keepsTheMeetingInProgress() {
        InternshipMeeting running = existing(1, 1, "2026-12-18T07:30:00Z", MeetingStatus.PLANNED);
        fails(() -> service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.CUSTOM, null, 60, List.of(t("2026-12-18T07:45:00Z"))), ME),
                ErrorCode.INTERN_MEETING_INVALID, "dans le passé");
        assertThat(running.getStatus()).isEqualTo(MeetingStatus.PLANNED);

        service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.CUSTOM, null, 60, List.of(t("2027-01-05T10:00:00Z"))), ME);
        assertThat(running.getStatus()).isEqualTo(MeetingStatus.PLANNED);
        assertThat(db).filteredOn(m -> m.getId() >= 100).extracting(InternshipMeeting::getSeq).containsExactly(2);
    }

    // ── 6. ajout ──
    @Test void add_afterTheFinal_movesTheFinalAndRetitlesTheOldOne() {
        existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        InternshipMeeting old = existing(2, 2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        old.setIsFinal(true); old.setGraphEventId("ev2"); old.setGraphOrganizerEmail("rh@arx.ing");

        service.add(50L, new AddMeetingRequest(t("2027-03-30T09:00:00Z"), 45), ME);

        InternshipMeeting added = db.stream().filter(m -> m.getId() >= 100).findFirst().orElseThrow();
        assertThat(added.getSeq()).isEqualTo(3);
        assertThat(added.getPlanId()).isNull();
        assertThat(added.durationMinutes()).isEqualTo(45);
        assertThat(added.getIsFinal()).isTrue();
        assertThat(old.getIsFinal()).isFalse();
        assertThat(pushed()).containsExactlyInAnyOrder(added.getId(), 2L);
        assertThat(events()).extracting(InternshipHistory::getEvent).containsExactly(InternshipEvent.MEETING_ADDED);
        verify(notifier).planned(intern, stage, List.of(added), ME);
    }

    @Test void add_sameInstantAsAnExistingMeeting_is400() {
        existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        fails(() -> service.add(50L, new AddMeetingRequest(t("2027-01-04T10:00:00+01:00"), 60), ME),
                ErrorCode.INTERN_MEETING_INVALID, "existe déjà");
    }

    // ── 7. annulation ──
    @Test void cancel_upcoming_isCancelledThenTeamsCancelledAfterCommit() {
        InternshipMeeting m1 = existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        m1.setGraphEventId("ev1"); m1.setGraphOrganizerEmail("rh@arx.ing");
        InternshipMeeting m2 = existing(2, 2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        m2.setIsFinal(true);

        assertThat(service.cancel(1L, "Absent", ME)).isEqualTo(50L);

        assertThat(m1.getStatus()).isEqualTo(MeetingStatus.CANCELLED);
        assertThat(m1.getCancelReason()).isEqualTo("Absent");
        assertThat(m1.getCancelledAt()).isEqualTo(NOW);
        assertThat(m2.getIsFinal()).isTrue();
        assertThat(cancelledRefs()).containsExactly(new MeetingSync.GraphRef("rh@arx.ing", "ev1"));
        assertThat(events()).extracting(InternshipHistory::getEvent).containsExactly(InternshipEvent.MEETING_CANCELLED);
    }

    @Test void cancel_started_is422() {
        existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        now("2027-01-04T09:30:00Z");
        fails(() -> service.cancel(1L, null, ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "pas encore commencée");
    }

    @Test void cancel_theFinal_whenThePreviousHasStarted_is422() {
        existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        InternshipMeeting m2 = existing(2, 2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        m2.setIsFinal(true);
        now("2027-01-04T09:30:00Z");
        fails(() -> service.cancel(2L, null, ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Ajoutez d'abord une autre réunion");
        assertThat(m2.getStatus()).isEqualTo(MeetingStatus.PLANNED);
    }

    @Test void cancel_theFinal_whenThePreviousIsUpcoming_previousBecomesFinal() {
        InternshipMeeting m1 = existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        InternshipMeeting m2 = existing(2, 2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        m2.setIsFinal(true);
        service.cancel(2L, null, ME);
        assertThat(m2.getStatus()).isEqualTo(MeetingStatus.CANCELLED);
        assertThat(m2.getIsFinal()).isFalse();
        assertThat(m1.getIsFinal()).isTrue();
        assertThat(pushed()).containsExactly(1L);
    }

    @Test void cancel_unknownMeeting_is404() {
        fails(() -> service.cancel(999L, null, ME), ErrorCode.INTERN_MEETING_NOT_FOUND);
    }

    // ── 8. resynchronisation ──
    @Test void resync_cancelledMeeting_is422() {
        existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.CANCELLED);
        fails(() -> service.resync(1L, ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
        verify(sync, never()).pushAfterCommit(any());
    }

    @Test void resync_pushesAfterCommit() {
        existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        assertThat(service.resync(1L, ME)).isEqualTo(50L);
        verify(sync).pushAfterCommit(List.of(1L));
    }

    // ── 9. lecture ──
    @Test void list_readsWithAnyReadCode_andMapsWithTheCountryZone() {
        as("RH_VIEW_INTERNS");
        InternshipMeeting m1 = existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        service.list(50L);
        verify(mapper).toDtos(List.of(m1), LocalDate.of(2027, 3, 31), TUNIS, NOW.toInstant());
    }

    @Test void list_withoutReadCode_is403_outOfScope_is404() {
        as("SOMETHING_ELSE");
        fails(() -> service.list(50L), ErrorCode.FORBIDDEN);
        as("RH_VIEW_INTERNS");
        intern.setPaysId(EG);
        fails(() -> service.list(50L), ErrorCode.INTERNSHIP_NOT_FOUND);
    }

    // ── 10. effets du stage ──
    @Test void cancelFuture_cancelsOnlyUpcomingMeetings() {
        InternshipMeeting held = existing(1, 1, "2026-12-10T09:00:00Z", MeetingStatus.DONE);
        InternshipMeeting next = existing(2, 2, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        next.setIsFinal(true);
        service.cancelFuture(stage, ME, "stage annulé");
        assertThat(held.getStatus()).isEqualTo(MeetingStatus.DONE);
        assertThat(next.getStatus()).isEqualTo(MeetingStatus.CANCELLED);
        assertThat(next.getCancelReason()).isEqualTo("stage annulé");
        assertThat(held.getIsFinal()).isTrue();
        assertThat(events()).extracting(InternshipHistory::getEvent).containsExactly(InternshipEvent.MEETING_CANCELLED);
    }

    @Test void cancelFuture_nothingUpcoming_writesNothing() {
        existing(1, 1, "2026-12-10T09:00:00Z", MeetingStatus.DONE);
        service.cancelFuture(stage, ME, "stage clôturé");
        assertThat(events()).isEmpty();
        verify(sync, never()).cancelAfterCommit(any(), any());
    }

    @Test void supervisorChanged_pushesUpcomingMeetings() {
        existing(1, 1, "2026-12-10T09:00:00Z", MeetingStatus.DONE);
        existing(2, 2, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        existing(3, 3, "2027-01-11T09:00:00Z", MeetingStatus.CANCELLED);
        service.supervisorChanged(50L);
        verify(sync).pushAfterCommit(List.of(2L));
    }
}
