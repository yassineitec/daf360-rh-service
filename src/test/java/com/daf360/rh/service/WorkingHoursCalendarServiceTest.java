package com.daf360.rh.service;

import com.daf360.rh.domain.WorkingTimeRegime;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * P&amp;L "Average FTE" denominator: the hours one full-time employee is expected to work in each
 * month -- working days (country weekend and public holidays removed) x the daily hours of the
 * regime active that day (seasonal window first, else the country's default regime).
 */
class WorkingHoursCalendarServiceTest {

    private static final Set<DayOfWeek> SAT_SUN = EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY);

    private static WorkingTimeRegime regime(long id, String hpw, int dpw, boolean isDefault,
                                            LocalDate seasonalFrom, LocalDate seasonalTo) {
        return WorkingTimeRegime.builder().id(id).paysId(179L).code("R" + id)
                .hoursPerWeek(new BigDecimal(hpw)).daysPerWeek(dpw)
                .isDefault(isDefault).isActive(true)
                .seasonalFrom(seasonalFrom).seasonalTo(seasonalTo).build();
    }

    private static final WorkingTimeRegime TN_STD = regime(1, "40", 5, true, null, null);
    private static final WorkingTimeRegime TN_SUM = regime(2, "35", 5, false,
            LocalDate.of(2026, 7, 20), LocalDate.of(2026, 8, 14));

    @Test
    void weekdaysTimesDefaultDailyHours_holidayRemoved() {
        // December 2026: 23 weekdays, 17/12 is a holiday -> 22 x 8 h.
        Map<Integer, BigDecimal> h = WorkingHoursCalendarService.expectedHoursByMonth(2026, SAT_SUN,
                Set.of(LocalDate.of(2026, 12, 17)), List.of(TN_STD));

        assertThat(h.get(12)).isEqualByComparingTo("176");
        assertThat(h.get(11)).isEqualByComparingTo("168");   // 21 weekdays, no holiday
        assertThat(h).hasSize(12);
    }

    @Test
    void holidayOnAWeekend_isNotRemovedTwice() {
        // 2026-03-21 is a Saturday.
        Map<Integer, BigDecimal> h = WorkingHoursCalendarService.expectedHoursByMonth(2026, SAT_SUN,
                Set.of(LocalDate.of(2026, 3, 20), LocalDate.of(2026, 3, 21)), List.of(TN_STD));

        assertThat(h.get(3)).isEqualByComparingTo(BigDecimal.valueOf((22 - 1) * 8));
    }

    @Test
    void seasonalRegimeWinsInsideItsWindow_switchMidMonth() {
        // July 2026: 23 weekdays; 20-31 July = 10 weekdays at 7 h, the other 13 at 8 h.
        // August 2026: 21 weekdays; 3-14 August = 10 weekdays at 7 h, 11 at 8 h.
        Map<Integer, BigDecimal> h = WorkingHoursCalendarService.expectedHoursByMonth(2026, SAT_SUN,
                Set.of(), List.of(TN_STD, TN_SUM));

        assertThat(h.get(7)).isEqualByComparingTo(BigDecimal.valueOf(13 * 8 + 10 * 7));
        assertThat(h.get(8)).isEqualByComparingTo(BigDecimal.valueOf(11 * 8 + 10 * 7));
        assertThat(h.get(6)).isEqualByComparingTo(BigDecimal.valueOf(22 * 8));
    }

    @Test
    void countryWeekendIsUsed_fridaySaturday() {
        // Egypt rests Friday and Saturday. November 2026: Fridays 6,13,20,27 and Saturdays
        // 7,14,21,28 -> 30 - 8 = 22 working days (Sundays are worked).
        Map<Integer, BigDecimal> h = WorkingHoursCalendarService.expectedHoursByMonth(2026,
                EnumSet.of(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY), Set.of(), List.of(TN_STD));

        assertThat(h.get(11)).isEqualByComparingTo(BigDecimal.valueOf(22 * 8));
    }

    @Test
    void noDefaultRegime_monthsWithoutARegimeAreLeftOut() {
        // Only the seasonal regime: every month outside July/August has days with no regime.
        Map<Integer, BigDecimal> h = WorkingHoursCalendarService.expectedHoursByMonth(2026, SAT_SUN,
                Set.of(), List.of(TN_SUM));

        assertThat(h).isEmpty();   // July and August also have days outside the window
        assertThat(WorkingHoursCalendarService.expectedHoursByMonth(2026, SAT_SUN, Set.of(), List.of()))
                .isEmpty();
    }

    @Test
    void inactiveAndNonDefaultRegimesAreIgnored() {
        WorkingTimeRegime inactiveDefault = regime(3, "20", 5, true, null, null);
        inactiveDefault.setIsActive(false);
        WorkingTimeRegime otherActive = regime(4, "30", 5, false, null, null);

        Map<Integer, BigDecimal> h = WorkingHoursCalendarService.expectedHoursByMonth(2026, SAT_SUN,
                Set.of(), List.of(inactiveDefault, otherActive, TN_STD));

        assertThat(h.get(11)).isEqualByComparingTo("168");
    }

    @Test
    void dailyHoursAreHoursPerWeekOverDaysPerWeek() {
        WorkingTimeRegime sixDays = regime(5, "45", 6, true, null, null);   // 7.5 h a day

        Map<Integer, BigDecimal> h = WorkingHoursCalendarService.expectedHoursByMonth(2026,
                EnumSet.of(DayOfWeek.SUNDAY), Set.of(), List.of(sixDays));

        // November 2026: 5 Sundays -> 25 working days x 7.5 h.
        assertThat(h.get(11)).isEqualByComparingTo("187.5");
    }
}
