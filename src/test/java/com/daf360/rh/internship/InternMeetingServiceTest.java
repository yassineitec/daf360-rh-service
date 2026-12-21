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
    org.springframework.jdbc.core.JdbcTemplate jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
    com.daf360.rh.service.InternQuestionnaireService questionnaires = mock(com.daf360.rh.service.InternQuestionnaireService.class);
    InternMeetingService service = new InternMeetingService(internRepo, internshipRepo, meetingRepo, planRepo, access, clock,
            history, sync, notifier, mapper, new ObjectMapper(), questionnaires, jdbc);

    /** In-memory internship_meetings. */
    List<InternshipMeeting> db = new ArrayList<>();
    Map<Long, MeetingSync.GraphRef> dbGraph = new HashMap<>();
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
        // Colonnes Teams « en base » : par défaut celles de l'entité en mémoire ; dbGraph simule une écriture de MeetingSync
        // arrivée APRÈS le chargement de l'entité.
        when(jdbc.query(eq(InternMeetingService.GRAPH_REF_SQL), any(org.springframework.jdbc.core.RowMapper.class), anyLong()))
                .thenAnswer(inv -> {
                    Long id = inv.getArgument(2);
                    MeetingSync.GraphRef r = dbGraph.containsKey(id) ? dbGraph.get(id)
                            : byId(id).map(m -> new MeetingSync.GraphRef(m.getGraphOrganizerEmail(), m.getGraphEventId())).orElse(null);
                    return r == null ? List.of() : List.of(r);
                });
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
        verify(mapper).toDtos(List.of(m1), LocalDate.of(2027, 3, 31), TUNIS, NOW.toInstant(), false, Map.of());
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
        service.supervisorChanged(intern, stage, ME);
        verify(sync).pushAfterCommit(List.of(2L));
        verify(notifier).planned(intern, stage, List.of(byId(2L).orElseThrow()), ME);   // M4 : prévient le nouvel encadrant
    }

    // ══ Task 5 : encadrant ══

    InternshipMeeting m1, m2;

    void twoMeetings() {
        SecurityContextHolder.clearContext();   // l'encadrant n'a aucune permission
        m1 = existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        m2 = existing(2, 2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        m2.setIsFinal(true);
    }

    @Test void myMeetings_onlyForTheSupervisor() {
        twoMeetings();
        service.myMeetings(50L, SUP);
        verify(mapper).toDtos(List.of(m1, m2), LocalDate.of(2027, 3, 31), TUNIS, NOW.toInstant(), false, Map.of());
        fails(() -> service.myMeetings(50L, 21L), ErrorCode.INTERNSHIP_NOT_FOUND);
    }

    @Test void postpone_beforeTheNextMeeting_isAccepted() {
        twoMeetings();
        OffsetDateTime old = m1.getStartAt();
        assertThat(service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), " Déplacement "), SUP)).isEqualTo(50L);
        assertThat(m1.getStatus()).isEqualTo(MeetingStatus.POSTPONED);
        assertThat(m1.getPostponedFrom()).isEqualTo(old);
        assertThat(m1.getStartAt()).isEqualTo(t("2027-01-06T14:00:00Z"));
        assertThat(m1.getEndAt()).isEqualTo(t("2027-01-06T15:00:00Z"));
        assertThat(m1.getPostponedBy()).isEqualTo(SUP);
        assertThat(m1.getPostponeReason()).isEqualTo("Déplacement");
        assertThat(events()).extracting(InternshipHistory::getEvent).containsExactly(InternshipEvent.MEETING_POSTPONED);
        verify(notifier).postponed(intern, stage, m1, old, SUP);
        verify(sync).pushAfterCommit(List.of(1L));
    }

    @Test void postponeByHr_sameRules_supervisorNotified() {
        twoMeetings();
        as("RH_MANAGE_INTERN_MEETINGS");
        OffsetDateTime old = m1.getStartAt();
        assertThat(service.postponeByHr(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "Indisponible"), ME)).isEqualTo(50L);
        assertThat(m1.getStatus()).isEqualTo(MeetingStatus.POSTPONED);
        assertThat(m1.getEndAt()).isEqualTo(t("2027-01-06T15:00:00Z"));
        assertThat(m1.getPostponedBy()).isEqualTo(ME);
        verify(notifier).postponedByHr(intern, stage, m1, old, ME);
        verify(notifier, never()).postponed(any(), any(), any(), any(), any());
        verify(sync).pushAfterCommit(List.of(1L));
        fails(() -> service.postponeByHr(2L, new PostponeRequest(t("2027-04-01T08:00:00Z"), "x"), ME),
                ErrorCode.INTERN_MEETING_INVALID, "fin du stage");
    }

    @Test void postponeByHr_withoutTheMeetingsRight_isRefused() {
        twoMeetings();
        as("RH_VIEW_INTERNS");
        assertThatThrownBy(() -> service.postponeByHr(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x"), ME))
                .isInstanceOf(RuntimeException.class);
        assertThat(m1.getStatus()).isEqualTo(MeetingStatus.PLANNED);
    }

    @Test void postpone_atOrAfterTheNextMeeting_is400() {
        twoMeetings();
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-11T09:00:00Z"), "x"), SUP),
                ErrorCode.INTERN_MEETING_INVALID, "11/01/2027 à 10:00");
        assertThat(m1.getStatus()).isEqualTo(MeetingStatus.PLANNED);
        verifyNoInteractions(sync, notifier);
    }

    @Test void postpone_lastMeeting_beyondTheInternshipEnd_is400() {
        twoMeetings();
        fails(() -> service.postpone(2L, new PostponeRequest(t("2027-04-01T08:00:00Z"), "x"), SUP),
                ErrorCode.INTERN_MEETING_INVALID, "fin du stage");
        service.postpone(2L, new PostponeRequest(t("2027-03-31T20:00:00Z"), "x"), SUP);
        assertThat(m2.getStartAt()).isEqualTo(t("2027-03-31T20:00:00Z"));
    }

    @Test void postpone_invalidRequests() {
        twoMeetings();
        fails(() -> service.postpone(1L, new PostponeRequest(t("2026-12-18T07:00:00Z"), "x"), SUP),
                ErrorCode.INTERN_MEETING_INVALID, "futur");
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "  "), SUP),
                ErrorCode.INTERN_MEETING_INVALID, "Motif");
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x".repeat(1001)), SUP),
                ErrorCode.INTERN_MEETING_INVALID, "Motif");
        fails(() -> service.postpone(1L, new PostponeRequest(null, "x"), SUP), ErrorCode.INTERN_MEETING_INVALID);
        fails(() -> service.postpone(1L, null, SUP), ErrorCode.INTERN_MEETING_INVALID);
        fails(() -> service.postpone(1L, new PostponeRequest(m1.getStartAt(), "x"), SUP), ErrorCode.INTERN_MEETING_INVALID, "identique");
        verify(meetingRepo, never()).save(any());
    }

    @Test void postpone_startedMeeting_is422() {
        twoMeetings();
        now("2027-01-04T09:30:00Z");
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x"), SUP), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
    }

    @Test void postpone_cancelledMeeting_is422() {
        twoMeetings();
        m1.setStatus(MeetingStatus.CANCELLED);
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x"), SUP), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
    }

    @Test void postpone_cancelledInternship_is422() {
        twoMeetings();
        stage.setManualStatus(InternshipManualStatus.CANCELLED);
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x"), SUP), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
    }

    @Test void postpone_byAnotherUser_is404() {
        twoMeetings();
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x"), 21L), ErrorCode.INTERN_MEETING_NOT_FOUND);
        fails(() -> service.postpone(999L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x"), SUP), ErrorCode.INTERN_MEETING_NOT_FOUND);
    }

    @Test void postpone_archivedDossier_is409() {
        twoMeetings();
        intern.setArchived(true);
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x"), SUP), ErrorCode.INTERN_ARCHIVED);
    }

    @Test void feedback_beforeTheEnd_is422() {
        twoMeetings();
        now("2027-01-04T09:30:00Z");
        fails(() -> service.feedback(1L, new FeedbackRequest("RAS", null), SUP), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "pas encore terminée");
    }

    @Test void feedback_afterTheEnd_isStored_andStopsReminders() {
        twoMeetings();
        now("2027-01-04T10:01:00Z");
        assertThat(service.feedback(1L, new FeedbackRequest(" RAS ", null), SUP)).isEqualTo(50L);
        assertThat(m1.getFeedbackText()).isEqualTo("RAS");
        assertThat(m1.getFeedbackBy()).isEqualTo(SUP);
        assertThat(m1.getFeedbackAt()).isEqualTo(t("2027-01-04T10:01:00Z"));
        assertThat(m1.getStatus()).isEqualTo(MeetingStatus.DONE);
        assertThat(MeetingRules.reminderDue(m1, Instant.parse("2027-01-05T09:00:00Z"), TUNIS)).isFalse();
        verify(questionnaires, never()).saveSupervisorAnswers(any(), any(), any(), any());
        assertThat(events()).extracting(InternshipHistory::getEvent).containsExactly(InternshipEvent.MEETING_FEEDBACK);
        verify(notifier).feedbackGiven(intern, stage, m1, SUP);
    }

    @Test void feedback_onTheFinalMeeting_requiresTheQuestionnaire() {
        twoMeetings();
        now("2027-01-11T10:01:00Z");
        List<AnswerRequest> answers = List.of(new AnswerRequest(40L, null, 4));
        doThrow(new AppException(ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE, "Réponses obligatoires manquantes"))
                .when(questionnaires).saveSupervisorAnswers(stage, m2, answers, SUP);
        fails(() -> service.feedback(2L, new FeedbackRequest("Bilan", answers), SUP), ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE);
        assertThat(m2.getFeedbackAt()).isNull();
        verify(notifier, never()).feedbackGiven(any(), any(), any(), any());

        doNothing().when(questionnaires).saveSupervisorAnswers(stage, m2, answers, SUP);
        service.feedback(2L, new FeedbackRequest("Bilan", answers), SUP);
        assertThat(m2.getFeedbackAt()).isNotNull();
        verify(questionnaires, times(2)).saveSupervisorAnswers(stage, m2, answers, SUP);
    }

    @Test void feedback_invalid() {
        twoMeetings();
        now("2027-01-04T10:01:00Z");
        fails(() -> service.feedback(1L, new FeedbackRequest("  ", null), SUP), ErrorCode.INTERN_MEETING_INVALID);
        fails(() -> service.feedback(1L, null, SUP), ErrorCode.INTERN_MEETING_INVALID);
        fails(() -> service.feedback(1L, new FeedbackRequest("x".repeat(4001), null), SUP), ErrorCode.INTERN_MEETING_INVALID);
        service.feedback(1L, new FeedbackRequest("RAS", null), SUP);
        fails(() -> service.feedback(1L, new FeedbackRequest("encore", null), SUP), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "déjà donné");
        m2.setStatus(MeetingStatus.CANCELLED);
        now("2027-01-11T10:01:00Z");
        fails(() -> service.feedback(2L, new FeedbackRequest("RAS", null), SUP), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "annulée");
    }

    @Test void feedback_archivedDossier_is409_otherUser_is404() {
        twoMeetings();
        now("2027-01-04T10:01:00Z");
        fails(() -> service.feedback(1L, new FeedbackRequest("RAS", null), 21L), ErrorCode.INTERN_MEETING_NOT_FOUND);
        intern.setArchived(true);
        fails(() -> service.feedback(1L, new FeedbackRequest("RAS", null), SUP), ErrorCode.INTERN_ARCHIVED);
    }

    @Test void myQuestionnaire_onlyForTheFinalMeeting() {
        twoMeetings();
        QuestionnaireDto q = new QuestionnaireDto(4L, "PFE", QuestionAudience.SUPERVISOR, List.of());
        when(questionnaires.applicable(QuestionAudience.SUPERVISOR, 30L, 4L)).thenReturn(q);
        assertThat(service.myQuestionnaire(2L, SUP)).isEqualTo(q);
        assertThat(service.myQuestionnaire(1L, SUP)).isEqualTo(QuestionnaireDto.none(QuestionAudience.SUPERVISOR));
        fails(() -> service.myQuestionnaire(2L, 21L), ErrorCode.INTERN_MEETING_NOT_FOUND);
    }

    // ══ Task 6 : relances ══

    static InternMeetingService.ReminderCandidate rc(long id) { return new InternMeetingService.ReminderCandidate(id, 50L, 5L, false); }

    InternshipMeeting ended() {
        return existing(1, 1, "2026-12-18T09:00:00Z", MeetingStatus.DONE);   // fin 10:00Z
    }

    @Test void remind_due_recordsTheAttemptAndNotifiesTheSupervisor() {
        InternshipMeeting m = ended();
        now("2026-12-18T11:00:00Z");
        assertThat(service.remind(rc(1L))).isTrue();
        assertThat(m.getLastReminderAt()).isEqualTo(t("2026-12-18T11:00:00Z"));
        assertThat(m.getReminderCount()).isEqualTo(1);
        verify(meetingRepo).save(m);
        verify(notifier).reminder(intern, stage, m);
    }

    @Test void remind_notDueYet_doesNothing() {
        ended();
        now("2026-12-18T10:30:00Z");
        assertThat(service.remind(rc(1L))).isFalse();
        verify(meetingRepo, never()).save(any());
        verifyNoInteractions(notifier);
    }

    @Test void remind_secondDayAtNine() {
        InternshipMeeting m = ended();
        m.setLastReminderAt(t("2026-12-18T11:00:00Z"));
        m.setReminderCount(1);
        now("2026-12-19T07:59:00Z");
        assertThat(service.remind(rc(1L))).isFalse();
        now("2026-12-19T08:00:00Z");
        assertThat(service.remind(rc(1L))).isTrue();
        assertThat(m.getReminderCount()).isEqualTo(2);
    }

    @Test void remind_stops() {
        InternshipMeeting m = ended();
        now("2026-12-19T08:00:00Z");
        m.setFeedbackAt(t("2026-12-18T12:00:00Z"));
        assertThat(service.remind(rc(1L))).isFalse();
        m.setFeedbackAt(null);
        m.setStatus(MeetingStatus.CANCELLED);
        assertThat(service.remind(rc(1L))).isFalse();
        m.setStatus(MeetingStatus.DONE);
        stage.setManualStatus(InternshipManualStatus.CANCELLED);
        assertThat(service.remind(rc(1L))).isFalse();
        stage.setManualStatus(null);
        intern.setArchived(true);
        assertThat(service.remind(rc(1L))).isFalse();
        assertThat(service.remind(rc(999L))).isFalse();
        verify(meetingRepo, never()).save(any());
        verifyNoInteractions(notifier);
    }

    @Test void remind_closedInternship_isStillReminded() {
        ended();
        stage.setClosed(true);
        now("2026-12-18T11:00:00Z");
        assertThat(service.remind(rc(1L))).isTrue();
    }

    @Test void markDone_passesNow() {
        when(meetingRepo.markDone(NOW)).thenReturn(3);
        assertThat(service.markDone()).isEqualTo(3);
    }

    @Test void reminderCandidates_cutoffIsOneHourAgo() {
        service.reminderCandidates();
        verify(jdbc).query(eq(InternMeetingService.REMINDER_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq(t("2026-12-18T07:00:00Z")));
        assertThat(InternMeetingService.REMINDER_SQL).contains("u.isActive = 1").contains("i.archived = 0")
                .contains("m.feedback_at IS NULL").contains("m.is_final = 1").contains("a.audience = 'SUPERVISOR'");
    }

    // ══ Task 7 : calendrier du shell ══

    @Test @SuppressWarnings("unchecked") void calendar_widensTheWindowByOneDayOnEachSide() {
        SecurityContextHolder.clearContext();   // aucune permission requise
        service.calendar(SUP, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 31));
        verify(jdbc).query(eq(InternMeetingService.CALENDAR_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq(SUP), eq(SUP), eq(t("2027-02-02T00:00:00Z")), eq(t("2026-12-31T00:00:00Z")));
        assertThat(InternMeetingService.CALENDAR_SQL).contains("m.status <> 'CANCELLED'").contains("i.archived = 0")
                .contains("s.supervisor_user_id = ? OR m.organizer_user_id = ?");
    }

    @Test void calendar_invalidWindows_are400() {
        fails(() -> service.calendar(SUP, LocalDate.of(2027, 1, 31), LocalDate.of(2027, 1, 1)), ErrorCode.INTERN_MEETING_INVALID);
        fails(() -> service.calendar(SUP, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 5)), ErrorCode.INTERN_MEETING_INVALID, "62");
        fails(() -> service.calendar(SUP, null, LocalDate.of(2027, 1, 1)), ErrorCode.INTERN_MEETING_INVALID);
        fails(() -> service.calendar(SUP, LocalDate.of(2027, 1, 1), null), ErrorCode.INTERN_MEETING_INVALID);
        verifyNoInteractions(jdbc);
    }

    // ══ Revue : corrections ══

    // I1 — un report ne réordonne pas les réunions
    @Test void postpone_beforeTheEndOfThePreviousMeeting_is400() {
        twoMeetings();
        fails(() -> service.postpone(2L, new PostponeRequest(t("2027-01-04T09:30:00Z"), "x"), SUP),
                ErrorCode.INTERN_MEETING_INVALID, "suivre la fin de la réunion précédente (le 04/01/2027 à 11:00)");
        fails(() -> service.postpone(2L, new PostponeRequest(t("2027-01-04T10:00:00Z"), "x"), SUP),
                ErrorCode.INTERN_MEETING_INVALID, "réunion précédente");
        service.postpone(2L, new PostponeRequest(t("2027-01-04T10:01:00Z"), "x"), SUP);
        assertThat(m2.getStartAt()).isEqualTo(t("2027-01-04T10:01:00Z"));
    }

    @Test void postpone_beforeTheInternshipStart_is400() {
        twoMeetings();
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-03T09:00:00Z"), "x"), SUP),
                ErrorCode.INTERN_MEETING_INVALID, "précède le début du stage");
    }

    @Test void postpone_cancelledPreviousMeeting_isIgnoredForTheLowerBound() {
        twoMeetings();
        m1.setStatus(MeetingStatus.CANCELLED);
        service.postpone(2L, new PostponeRequest(t("2027-01-04T09:30:00Z"), "x"), SUP);
        assertThat(m2.getStatus()).isEqualTo(MeetingStatus.POSTPONED);
    }

    // I2 — période modifiée
    @Test void periodChanged_cancelsUpcomingMeetingsOutsideTheNewPeriod_andMovesTheFinal() {
        InternshipMeeting held = existing(1, 1, "2026-12-10T09:00:00Z", MeetingStatus.DONE);   // passée : jamais touchée
        InternshipMeeting a = existing(2, 2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        InternshipMeeting b = existing(3, 3, "2027-03-15T09:00:00Z", MeetingStatus.PLANNED);
        b.setIsFinal(true); b.setGraphEventId("ev3"); b.setGraphOrganizerEmail("rh@arx.ing");
        stage.setActualEndDate(LocalDate.of(2027, 2, 28));
        service.periodChanged(intern, stage, ME);
        assertThat(held.getStatus()).isEqualTo(MeetingStatus.DONE);
        assertThat(a.getStatus()).isEqualTo(MeetingStatus.PLANNED);
        assertThat(b.getStatus()).isEqualTo(MeetingStatus.CANCELLED);
        assertThat(b.getCancelReason()).isEqualTo("Hors de la nouvelle période du stage");
        assertThat(a.getIsFinal()).isTrue();
        assertThat(cancelledRefs()).containsExactly(new MeetingSync.GraphRef("rh@arx.ing", "ev3"));
        assertThat(pushed()).containsExactly(2L);
        assertThat(events()).extracting(InternshipHistory::getEvent).containsExactly(InternshipEvent.MEETING_CANCELLED);
        assertThat(events().get(0).getDetails()).contains("hors de la nouvelle période").contains("04/01/2027 – 28/02/2027");
    }

    @Test void periodChanged_laterStart_cancelsEarlierMeetings_nothingOutside_writesNothing() {
        InternshipMeeting a = existing(2, 2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        service.periodChanged(intern, stage, ME);
        assertThat(events()).isEmpty();
        verifyNoInteractions(sync);
        stage.setStartDate(LocalDate.of(2027, 1, 12));
        service.periodChanged(intern, stage, ME);
        assertThat(a.getStatus()).isEqualTo(MeetingStatus.CANCELLED);
    }

    // M1 — questionnaire jamais perdu
    @Test void feedback_onACommentedFinalMeeting_acceptsTheMissingQuestionnaireAlone() {
        twoMeetings();
        now("2027-01-11T10:01:00Z");
        m2.setFeedbackText("déjà"); m2.setFeedbackBy(SUP); m2.setFeedbackAt(t("2027-01-11T10:00:30Z")); m2.setStatus(MeetingStatus.DONE);
        List<AnswerRequest> answers = List.of(new AnswerRequest(40L, null, 4));
        when(questionnaires.supervisorAnswersMissing(stage)).thenReturn(true);
        assertThat(service.feedback(2L, new FeedbackRequest(null, answers), SUP)).isEqualTo(50L);
        verify(questionnaires).saveSupervisorAnswers(stage, m2, answers, SUP);
        assertThat(m2.getFeedbackText()).isEqualTo("déjà");
        assertThat(events()).extracting(InternshipHistory::getEvent).containsExactly(InternshipEvent.MEETING_FEEDBACK);
        when(questionnaires.supervisorAnswersMissing(stage)).thenReturn(false);
        fails(() -> service.feedback(2L, new FeedbackRequest("x", answers), SUP), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "déjà donné");
    }

    @Test void remind_commentedFinalMeeting_withMissingQuestionnaire_keepsReminding() {
        InternshipMeeting m = ended();
        m.setIsFinal(true);
        m.setFeedbackAt(t("2026-12-18T10:30:00Z"));
        now("2026-12-18T11:00:00Z");
        when(questionnaires.supervisorAnswersMissing(stage)).thenReturn(true);
        assertThat(service.remind(new InternMeetingService.ReminderCandidate(1L, 50L, 5L, true))).isTrue();
        verify(notifier).reminder(intern, stage, m);
        when(questionnaires.supervisorAnswersMissing(stage)).thenReturn(false);
        now("2026-12-19T09:00:00Z");
        assertThat(service.remind(new InternMeetingService.ReminderCandidate(1L, 50L, 5L, true))).isFalse();
    }

    @Test void list_flagsTheFinalMeetingWhoseQuestionnaireIsMissing() {
        as("RH_VIEW_INTERNS");
        InternshipMeeting fin = existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.DONE);
        fin.setIsFinal(true); fin.setFeedbackAt(t("2027-01-04T11:00:00Z"));
        when(questionnaires.supervisorAnswersMissing(stage)).thenReturn(true);
        service.list(50L);
        verify(mapper).toDtos(List.of(fin), LocalDate.of(2027, 3, 31), TUNIS, NOW.toInstant(), true, Map.of());
    }

    // M6 — pas de verrou pour un autre que l'encadrant
    @Test void postpone_byAnotherUser_takesNoLock() {
        twoMeetings();
        fails(() -> service.postpone(1L, new PostponeRequest(t("2027-01-06T14:00:00Z"), "x"), 21L), ErrorCode.INTERN_MEETING_NOT_FOUND);
        verify(internRepo, never()).findByIdForUpdate(any());
        verify(internshipRepo, never()).findByIdForUpdate(any());
        verify(meetingRepo, never()).findByIdForUpdate(any());
    }

    // M7 — resynchronisation d'une réunion terminée refusée
    @Test void resync_endedMeeting_is422() {
        existing(1, 1, "2026-12-17T09:00:00Z", MeetingStatus.DONE);
        fails(() -> service.resync(1L, ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "terminée");
        verify(sync, never()).pushAfterCommit(any());
    }

    // Badge « retours attendus »
    @Test void pendingFeedbackCounts_batchedForAllInternships() {
        Internship other = Internship.builder().id(51L).internId(6L).build();
        doAnswer(inv -> {
            org.springframework.jdbc.core.RowCallbackHandler h = inv.getArgument(1);
            java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
            when(rs.getLong("internship_id")).thenReturn(50L);
            when(rs.getInt("n")).thenReturn(2);
            h.processRow(rs);
            return null;
        }).when(jdbc).query(contains("feedback_at IS NULL"), any(org.springframework.jdbc.core.RowCallbackHandler.class), eq(NOW));
        when(jdbc.queryForList(contains("is_final = 1"), eq(Long.class))).thenReturn(List.of(51L));
        when(questionnaires.missingSupervisorAnswers(List.of(other))).thenReturn(Set.of(51L));
        Map<Long, Integer> out = service.pendingFeedbackCounts(List.of(stage, other));
        assertThat(out).containsExactlyInAnyOrderEntriesOf(Map.of(50L, 2, 51L, 1));
        verify(jdbc).query(contains("internship_id IN (50,51)"), any(org.springframework.jdbc.core.RowCallbackHandler.class), eq(NOW));
        assertThat(service.pendingFeedbackCounts(List.of())).isEmpty();
    }

    // ══ E2E : identifiants Teams perdus ══

    @Test void cancel_usesTheCurrentEventIdFromTheDatabase_notTheStaleEntity() {
        // Entité chargée AVANT que MeetingSync écrive l'identifiant de l'événement (poussée asynchrone).
        InternshipMeeting stale = existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        existing(2, 2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED).setIsFinal(true);
        assertThat(stale.getGraphEventId()).isNull();
        dbGraph.put(1L, new MeetingSync.GraphRef("rh@arx.ing", "ev9"));
        service.cancel(1L, null, ME);
        assertThat(cancelledRefs()).containsExactly(new MeetingSync.GraphRef("rh@arx.ing", "ev9"));
        verify(jdbc).query(eq(InternMeetingService.GRAPH_REF_SQL), any(org.springframework.jdbc.core.RowMapper.class), eq(1L));
        assertThat(InternMeetingService.GRAPH_REF_SQL).contains("WITH (UPDLOCK, ROWLOCK)");
    }

    @Test void replan_cancelsTheEventsKnownToTheDatabase() {
        existing(1, 1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        dbGraph.put(1L, new MeetingSync.GraphRef("rh@arx.ing", "ev9"));
        service.plan(50L, new PlanMeetingsRequest(MeetingFrequency.MONTHLY, t("2027-01-05T09:00:00Z"), 60, null), ME);
        assertThat(cancelledRefs()).containsExactly(new MeetingSync.GraphRef("rh@arx.ing", "ev9"));
    }

    @Test void teamsColumns_areNeverWrittenByJpa() throws Exception {
        // Une entité périmée sauvée (replanification, clôture recalculée, annulation, relance) ne peut plus écraser
        // ce que MeetingSync a écrit : Hibernate exclut ces colonnes de ses INSERT et UPDATE.
        for (String f : List.of("graphEventId", "graphOrganizerEmail", "joinUrl", "syncStatus", "syncError")) {
            jakarta.persistence.Column c = InternshipMeeting.class.getDeclaredField(f).getAnnotation(jakarta.persistence.Column.class);
            assertThat(c.updatable()).as(f + " updatable").isFalse();
            assertThat(c.insertable()).as(f + " insertable").isFalse();
        }
        for (String f : List.of("status", "isFinal", "startAt", "feedbackText", "lastReminderAt")) {
            assertThat(InternshipMeeting.class.getDeclaredField(f).getAnnotation(jakarta.persistence.Column.class).updatable())
                    .as(f).isTrue();
        }
    }
}
