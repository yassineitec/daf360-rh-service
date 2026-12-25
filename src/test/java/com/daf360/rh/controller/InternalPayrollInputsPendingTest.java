package com.daf360.rh.controller;

import com.daf360.rh.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Date;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** GET /api/hr/internal/payroll-inputs/pending — the closing checklist's « pending RH requests » (spec §2). */
class InternalPayrollInputsPendingTest {

    private static final LocalDate FROM = LocalDate.of(2026, 10, 21);
    private static final LocalDate TO = LocalDate.of(2026, 11, 20);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AppProperties props = new AppProperties();
    private InternalPayrollInputsController controller;

    @BeforeEach
    void setUp() {
        props.setInternalApiKey("k");
        controller = new InternalPayrollInputsController(null, null, null, jdbc, props);
        when(jdbc.queryForObject(contains("FROM   [dbo].[absences]"), eq(Integer.class), any(Object[].class))).thenReturn(3);
        when(jdbc.queryForObject(contains("FROM   [dbo].[autorisations]"), eq(Integer.class), any(Object[].class))).thenReturn(2);
        when(jdbc.queryForObject(contains("absence_modification_requests"), eq(Integer.class), any(Object[].class))).thenReturn(1);
    }

    @Test
    void returnsTheThreeCounts() {
        var r = controller.pending(178L, FROM, TO, "k");
        assertThat(r.paysId()).isEqualTo(178L);
        assertThat(r.absences()).isEqualTo(3);
        assertThat(r.autorisations()).isEqualTo(2);
        assertThat(r.modifications()).isEqualTo(1);
    }

    @Test
    void queriesArePendingOnly_andFilteredOnPays() {
        controller.pending(178L, FROM, TO, "k");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, times(3)).queryForObject(sql.capture(), eq(Integer.class), args.capture());
        String absences = sql.getAllValues().get(0);
        assertThat(absences).contains("etat_demande = 'EN_ATTENTE'").contains("pays_id = ?")
                .contains("date_debut <= ?").contains("date_fin >= ?");
        assertThat(args.getAllValues().get(0)).containsExactly(178L, Date.valueOf(TO), Date.valueOf(FROM));
        String autorisations = sql.getAllValues().get(1);
        assertThat(autorisations).contains("etat_demande = 'EN_ATTENTE'").contains("pays_id = ?")
                .contains("date_autorisation BETWEEN ? AND ?");
        assertThat(args.getAllValues().get(1)).containsExactly(178L, Date.valueOf(FROM), Date.valueOf(TO));
        String mods = sql.getAllValues().get(2);
        assertThat(mods).contains("'PENDING_MANAGER'").contains("'PENDING_HR'").contains("m.pays_id = ?");
        assertThat(args.getAllValues().get(2)[0]).isEqualTo(178L);
    }

    @Test
    void nullCount_isZero() {
        when(jdbc.queryForObject(contains("FROM   [dbo].[absences]"), eq(Integer.class), any(Object[].class))).thenReturn(null);
        assertThat(controller.pending(178L, FROM, TO, "k").absences()).isZero();
    }

    @Test
    void wrongOrMissingKey_is403() {
        assertThatThrownBy(() -> controller.pending(178L, FROM, TO, "bad"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        assertThatThrownBy(() -> controller.pending(178L, FROM, TO, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        verifyNoInteractions(jdbc);
    }

    @Test
    void invalidRange_is400() {
        assertThatThrownBy(() -> controller.pending(178L, TO, FROM, "k"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThatThrownBy(() -> controller.pending(178L, FROM, FROM.plusDays(401), "k"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }
}
