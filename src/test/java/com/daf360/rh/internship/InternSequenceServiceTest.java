package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class InternSequenceServiceTest {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    InternSequenceService seq = new InternSequenceService(jdbc);

    @Test void intern_isFormattedStgYearFourDigits() {
        when(jdbc.queryForObject(eq(InternSequenceService.NEXT_SQL), eq(Integer.class),
                eq("INTERN"), eq(2026), eq("INTERN"), eq(2026), eq("INTERN"), eq(2026))).thenReturn(7);
        assertThat(seq.next(InternSequenceService.Kind.INTERN, 2026)).isEqualTo("STG-2026-0007");
    }

    @Test void internship_usesStPrefix() {
        when(jdbc.queryForObject(eq(InternSequenceService.NEXT_SQL), eq(Integer.class),
                eq("INTERNSHIP"), eq(2027), eq("INTERNSHIP"), eq(2027), eq("INTERNSHIP"), eq(2027))).thenReturn(1);
        assertThat(seq.next(InternSequenceService.Kind.INTERNSHIP, 2027)).isEqualTo("ST-2027-0001");
    }

    @Test void beyond9999_isNotTruncated() {
        assertThat(InternSequenceService.format(InternSequenceService.Kind.INTERN, 2026, 12345)).isEqualTo("STG-2026-12345");
    }

    @Test void noValue_isAnInternalError() {
        assertThatThrownBy(() -> seq.next(InternSequenceService.Kind.INTERN, 2026))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERNAL_ERROR);
    }

    @Test void sql_locksTheRowUntilCommit() {
        assertThat(InternSequenceService.NEXT_SQL).contains("WITH (UPDLOCK, HOLDLOCK)").contains("OUTPUT inserted.last_value");
    }
}
