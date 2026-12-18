package com.daf360.rh.internship;

import com.daf360.rh.domain.enums.InternshipManualStatus;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static com.daf360.rh.domain.enums.InternshipStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class InternshipStatusCalculatorTest {
    static final LocalDate START = LocalDate.of(2026, 7, 1), END = LocalDate.of(2026, 8, 31);
    static LocalDate d(int m, int day) { return LocalDate.of(2026, m, day); }

    @Test void beforeStart_isPreparation() { assertThat(InternshipStatusCalculator.of(null, false, START, END, null, d(6, 30))).isEqualTo(PREPARATION); }
    @Test void onStartDay_isInProgress()  { assertThat(InternshipStatusCalculator.of(null, false, START, END, null, START)).isEqualTo(IN_PROGRESS); }
    @Test void onEndDay_isInProgress()    { assertThat(InternshipStatusCalculator.of(null, false, START, END, null, END)).isEqualTo(IN_PROGRESS); }
    @Test void afterEnd_isCompleted()     { assertThat(InternshipStatusCalculator.of(null, false, START, END, null, d(9, 1))).isEqualTo(COMPLETED); }
    @Test void closed_isCompletedEvenBeforeEnd() { assertThat(InternshipStatusCalculator.of(null, true, START, END, null, d(7, 15))).isEqualTo(COMPLETED); }
    @Test void closed_isCompletedEvenBeforeStart() { assertThat(InternshipStatusCalculator.of(null, true, START, END, null, d(6, 1))).isEqualTo(COMPLETED); }
    @Test void actualEnd_replacesPlannedEnd() {
        assertThat(InternshipStatusCalculator.of(null, false, START, END, d(7, 20), d(7, 21))).isEqualTo(COMPLETED);
        assertThat(InternshipStatusCalculator.of(null, false, START, END, d(9, 15), d(9, 10))).isEqualTo(IN_PROGRESS);
    }
    @Test void suspended_winsOverDates()  { assertThat(InternshipStatusCalculator.of(InternshipManualStatus.SUSPENDED, false, START, END, null, d(12, 1))).isEqualTo(SUSPENDED); }
    @Test void cancelled_winsOverEverything() { assertThat(InternshipStatusCalculator.of(InternshipManualStatus.CANCELLED, true, START, END, null, d(7, 2))).isEqualTo(CANCELLED); }

    @Test void sqlCase_followsTheSameOrder() {
        String sql = InternshipStatusCalculator.sqlCase("t", "d.today");
        assertThat(sql).startsWith("CASE WHEN t.manual_status = 'CANCELLED' THEN 'CANCELLED'");
        assertThat(sql.indexOf("'SUSPENDED'")).isLessThan(sql.indexOf("'COMPLETED'"));
        assertThat(sql.indexOf("'COMPLETED'")).isLessThan(sql.indexOf("'PREPARATION'"));
        assertThat(sql).contains("t.closed = 1 OR d.today > COALESCE(t.actual_end_date, t.end_date)")
                       .endsWith("ELSE 'IN_PROGRESS' END");
    }
}
