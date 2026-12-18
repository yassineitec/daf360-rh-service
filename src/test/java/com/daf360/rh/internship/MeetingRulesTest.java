package com.daf360.rh.internship;

import com.daf360.rh.domain.InternshipMeeting;
import com.daf360.rh.domain.enums.MeetingStatus;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MeetingRulesTest {
    static final ZoneId TUNIS = ZoneId.of("Africa/Tunis");
    static OffsetDateTime utc(String s) { return OffsetDateTime.parse(s); }
    static InternshipMeeting m(long id, String start, MeetingStatus st) {
        OffsetDateTime s = utc(start);
        return InternshipMeeting.builder().id(id).startAt(s).endAt(s.plusHours(1)).status(st).reminderCount(0).build();
    }
    static Instant i(String s) { return Instant.parse(s); }

    // ── statut effectif
    @Test void plannedWhoseEndIsPast_readsDone() {
        var x = m(1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        assertThat(MeetingRules.effectiveStatus(x, i("2027-01-04T10:00:00Z"))).isEqualTo(MeetingStatus.DONE);
        assertThat(MeetingRules.effectiveStatus(x, i("2027-01-04T09:59:00Z"))).isEqualTo(MeetingStatus.PLANNED);
        x.setStatus(MeetingStatus.CANCELLED);
        assertThat(MeetingRules.effectiveStatus(x, i("2027-02-01T00:00:00Z"))).isEqualTo(MeetingStatus.CANCELLED);
    }

    // ── borne de report
    @Test void postponeLimit_isTheNextNonCancelledMeetingStart() {
        var a = m(1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        var b = m(2, "2027-01-11T09:00:00Z", MeetingStatus.CANCELLED);
        var c = m(3, "2027-01-18T09:00:00Z", MeetingStatus.PLANNED);
        assertThat(MeetingRules.postponeLimit(a, List.of(a, b, c), LocalDate.of(2027, 3, 31), TUNIS)).isEqualTo(c.getStartAt());
    }
    @Test void postponeLimit_ofTheLastMeeting_isTheDayAfterTheInternshipEndAtMidnightCountryTime() {
        var a = m(1, "2027-03-29T09:00:00Z", MeetingStatus.PLANNED);
        assertThat(MeetingRules.postponeLimit(a, List.of(a), LocalDate.of(2027, 3, 31), TUNIS).toInstant())
                .isEqualTo(i("2027-03-31T23:00:00Z"));   // 01/04 00:00 à Tunis (UTC+1)
    }

    // ── réunion de clôture
    @Test void finalId_isTheLastNonCancelledMeeting() {
        var a = m(1, "2027-01-04T09:00:00Z", MeetingStatus.DONE);
        var b = m(2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        var c = m(3, "2027-01-18T09:00:00Z", MeetingStatus.CANCELLED);
        assertThat(MeetingRules.finalId(List.of(a, b, c))).isEqualTo(2L);
        assertThat(MeetingRules.finalId(List.of(c))).isNull();
    }

    // ── relances
    @Test void firstReminder_oneHourAfterTheEnd() {
        var x = m(1, "2026-12-18T09:00:00Z", MeetingStatus.DONE);   // fin 10:00Z
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T10:59:00Z"), TUNIS)).isFalse();
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T11:00:00Z"), TUNIS)).isTrue();
    }
    @Test void nextReminders_oncePerCountryDayFromNineOClock() {
        var x = m(1, "2026-12-18T09:00:00Z", MeetingStatus.DONE);
        x.setLastReminderAt(utc("2026-12-18T11:00:00Z"));                                    // 12:00 à Tunis
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T19:00:00Z"), TUNIS)).isFalse(); // même jour
        assertThat(MeetingRules.reminderDue(x, i("2026-12-19T07:59:00Z"), TUNIS)).isFalse(); // 08:59 à Tunis
        assertThat(MeetingRules.reminderDue(x, i("2026-12-19T08:00:00Z"), TUNIS)).isTrue();  // 09:00 à Tunis
    }
    @Test void lateFirstReminder_nextOneIsTheFollowingMorning() {
        var x = m(1, "2026-12-18T20:00:00Z", MeetingStatus.DONE);
        x.setLastReminderAt(utc("2026-12-18T22:00:00Z"));                                    // 23:00 à Tunis
        assertThat(MeetingRules.reminderDue(x, i("2026-12-19T08:00:00Z"), TUNIS)).isTrue();
    }
    @Test void feedbackGivenOrCancelled_stopsReminders() {
        var x = m(1, "2026-12-18T09:00:00Z", MeetingStatus.DONE);
        x.setFeedbackAt(utc("2026-12-18T12:00:00Z"));
        assertThat(MeetingRules.reminderDue(x, i("2026-12-20T09:00:00Z"), TUNIS)).isFalse();
        var y = m(2, "2026-12-18T09:00:00Z", MeetingStatus.CANCELLED);
        assertThat(MeetingRules.reminderDue(y, i("2026-12-20T09:00:00Z"), TUNIS)).isFalse();
    }

    @Test void postponeLowerBound_isTheEndOfThePreviousNonCancelledMeeting() {
        var a = m(1, "2027-01-04T09:00:00Z", MeetingStatus.DONE);
        var b = m(2, "2027-01-11T09:00:00Z", MeetingStatus.CANCELLED);
        var c = m(3, "2027-01-18T09:00:00Z", MeetingStatus.PLANNED);
        assertThat(MeetingRules.postponeLowerBound(c, List.of(a, b, c))).isEqualTo(utc("2027-01-04T10:00:00Z"));
        assertThat(MeetingRules.postponeLowerBound(a, List.of(a, b, c))).isNull();
    }
    @Test void commentedFinalMeeting_withMissingQuestionnaire_isStillReminded() {
        var x = m(1, "2026-12-18T09:00:00Z", MeetingStatus.DONE);
        x.setFeedbackAt(utc("2026-12-18T10:30:00Z"));
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T11:00:00Z"), TUNIS, true)).isTrue();
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T11:00:00Z"), TUNIS, false)).isFalse();
        x.setStatus(MeetingStatus.CANCELLED);
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T11:00:00Z"), TUNIS, true)).isFalse();
    }
}
