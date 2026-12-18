package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class InternSequenceServiceTest {
    static final long TN = 179L;
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    InternSequenceService seq = new InternSequenceService(jdbc);

    void code(long paysId, String iso) {
        when(jdbc.queryForList(InternSequenceService.CODE_SQL, String.class, paysId)).thenReturn(iso == null ? List.of() : List.of(iso));
    }
    void value(String kind, long paysId, int year, Integer v) {
        when(jdbc.queryForObject(eq(InternSequenceService.NEXT_SQL), eq(Integer.class),
                eq(kind), eq(paysId), eq(year), eq(kind), eq(paysId), eq(year), eq(kind), eq(paysId), eq(year))).thenReturn(v);
    }

    @Test void intern_carriesCountryCodeYearAndThreeDigits() {
        code(TN, "TN"); value("INTERN", TN, 2026, 1);
        assertThat(seq.next(InternSequenceService.Kind.INTERN, TN, 2026)).isEqualTo("STG-TN-2026-001");
    }
    @Test void internship_usesStPrefix() {
        code(TN, "TN"); value("INTERNSHIP", TN, 2027, 12);
        assertThat(seq.next(InternSequenceService.Kind.INTERNSHIP, TN, 2027)).isEqualTo("ST-TN-2027-012");
    }
    @Test void beyond999_isNotTruncated() {
        assertThat(InternSequenceService.format(InternSequenceService.Kind.INTERN, "EG", 2026, 1234)).isEqualTo("STG-EG-2026-1234");
    }
    @Test void countryWithoutTwoLetterCode_isRefusedBeforeConsumingANumber() {
        code(TN, null);
        assertThatThrownBy(() -> seq.next(InternSequenceService.Kind.INTERN, TN, 2026))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_PAYS_CODE_MISSING);
        code(TN, "TUN");
        assertThatThrownBy(() -> seq.next(InternSequenceService.Kind.INTERN, TN, 2026))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_PAYS_CODE_MISSING);
        verify(jdbc, never()).queryForObject(eq(InternSequenceService.NEXT_SQL), eq(Integer.class), any(Object[].class));
    }
    @Test void noValue_isAnInternalError() {
        code(TN, "TN");
        assertThatThrownBy(() -> seq.next(InternSequenceService.Kind.INTERN, TN, 2026))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERNAL_ERROR);
    }
    @Test void sql_isKeyedByCountryAndLocksTheRow() {
        assertThat(InternSequenceService.NEXT_SQL).contains("WITH (UPDLOCK, HOLDLOCK)").contains("pays_id = ?")
                .contains("OUTPUT inserted.last_value");
        assertThat(InternSequenceService.CODE_SQL).contains("iso_code");
    }
}
