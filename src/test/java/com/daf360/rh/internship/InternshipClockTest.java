package com.daf360.rh.internship;

import com.daf360.rh.service.PaysTimezoneService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class InternshipClockTest {
    PaysTimezoneService timezones = mock(PaysTimezoneService.class);
    InternshipClock clock = new InternshipClock(timezones);

    @BeforeEach void setUp() {
        when(timezones.zoneFor(179L)).thenReturn(ZoneId.of("Africa/Tunis"));
        when(timezones.zoneFor(53L)).thenReturn(ZoneId.of("Africa/Cairo"));
        when(timezones.zoneFor(999L)).thenReturn(null);
        clock.setClock(Clock.fixed(Instant.parse("2026-12-31T22:30:00Z"), ZoneOffset.UTC));
    }

    @Test void today_followsTheCountryZone() {
        assertThat(clock.today(179L)).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(clock.today(53L)).isEqualTo(LocalDate.of(2027, 1, 1));
    }

    @Test void today_withoutZone_isUtc() {
        assertThat(clock.today(999L)).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(clock.today(null)).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test void todayTable_oneRowPerCountry() {
        assertThat(clock.todayTable(List.of(179L, 53L))).isEqualTo(
                "(VALUES (CAST(179 AS bigint), CAST('2026-12-31' AS date)), (CAST(53 AS bigint), CAST('2027-01-01' AS date))) AS d(pays_id, today)");
    }

    @Test void todayTable_empty_isAPlaceholderRow() {
        assertThat(clock.todayTable(List.of())).isEqualTo(
                "(VALUES (CAST(-1 AS bigint), CAST('2026-12-31' AS date))) AS d(pays_id, today)");
        assertThat(clock.todayTable(null)).isEqualTo(
                "(VALUES (CAST(-1 AS bigint), CAST('2026-12-31' AS date))) AS d(pays_id, today)");
    }

    @Test void zone_isTheCountryZoneOrUtc() {
        assertThat(clock.zone(179L)).isEqualTo(ZoneId.of("Africa/Tunis"));
        assertThat(clock.zone(999L)).isEqualTo(ZoneOffset.UTC);
        assertThat(clock.zone(null)).isEqualTo(ZoneOffset.UTC);
    }

    @Test void now_isTheInjectedInstantInUtc() {
        assertThat(clock.now()).isEqualTo(OffsetDateTime.parse("2026-12-31T22:30:00Z"));
    }
}
