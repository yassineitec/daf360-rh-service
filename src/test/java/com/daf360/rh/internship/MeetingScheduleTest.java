package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static com.daf360.rh.domain.enums.MeetingFrequency.*;
import static org.assertj.core.api.Assertions.*;

class MeetingScheduleTest {
    static final ZoneId TUNIS = ZoneId.of("Africa/Tunis"), PARIS = ZoneId.of("Europe/Paris");
    static ZonedDateTime at(ZoneId z, int y, int m, int d, int h) { return ZonedDateTime.of(y, m, d, h, 0, 0, 0, z); }
    static List<LocalDate> days(List<ZonedDateTime> l) { return l.stream().map(ZonedDateTime::toLocalDate).toList(); }

    @Test void weekly_everySevenDaysUntilTheEndDayIncluded() {
        var r = MeetingSchedule.generate(WEEKLY, at(TUNIS, 2027, 1, 4, 10), LocalDate.of(2027, 2, 1), List.of());
        assertThat(days(r)).containsExactly(LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 11), LocalDate.of(2027, 1, 18),
                LocalDate.of(2027, 1, 25), LocalDate.of(2027, 2, 1));
        assertThat(r).allMatch(z -> z.getHour() == 10);
    }
    @Test void biweekly_everyFourteenDays() {
        var r = MeetingSchedule.generate(BIWEEKLY, at(TUNIS, 2027, 1, 4, 10), LocalDate.of(2027, 2, 1), List.of());
        assertThat(days(r)).containsExactly(LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 18), LocalDate.of(2027, 2, 1));
    }
    @Test void monthly_sameDayOrLastDayOfTheMonth_alwaysFromTheFirstDate() {
        var r = MeetingSchedule.generate(MONTHLY, at(TUNIS, 2027, 1, 31, 14), LocalDate.of(2027, 5, 31), List.of());
        assertThat(days(r)).containsExactly(LocalDate.of(2027, 1, 31), LocalDate.of(2027, 2, 28), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 30), LocalDate.of(2027, 5, 31));
    }
    @Test void weekly_keepsTheWallClockHourAcrossDaylightSaving() {
        var r = MeetingSchedule.generate(WEEKLY, at(PARIS, 2027, 3, 22, 10), LocalDate.of(2027, 3, 29), List.of());
        assertThat(r).hasSize(2);
        assertThat(r.get(1).getHour()).isEqualTo(10);
        assertThat(r.get(0).getOffset()).isEqualTo(ZoneOffset.ofHours(1));
        assertThat(r.get(1).getOffset()).isEqualTo(ZoneOffset.ofHours(2));
    }
    @Test void custom_isSortedAndDeduplicatedByInstant() {
        var a = at(TUNIS, 2027, 2, 10, 9); var b = at(TUNIS, 2027, 1, 20, 15);
        var r = MeetingSchedule.generate(CUSTOM, null, LocalDate.of(2027, 6, 30), List.of(a, b, a));
        assertThat(r).containsExactly(b, a);
    }
    @Test void firstAfterTheEnd_givesNothing() {
        assertThat(MeetingSchedule.generate(WEEKLY, at(TUNIS, 2027, 7, 1, 10), LocalDate.of(2027, 6, 30), List.of())).isEmpty();
    }
    @Test void moreThanSixtyMeetings_isRefused() {
        assertThatThrownBy(() -> MeetingSchedule.generate(WEEKLY, at(TUNIS, 2027, 1, 4, 10), LocalDate.of(2028, 12, 31), List.of()))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_MEETING_INVALID);
    }
}
