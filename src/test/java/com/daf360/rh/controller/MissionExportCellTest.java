package com.daf360.rh.controller;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class MissionExportCellTest {

    @Test
    void isoDayBecomesDate() {
        assertThat(MissionController.exportCell("2026-12-18")).isEqualTo(LocalDate.of(2026, 12, 18));
    }

    @Test
    void numbersBooleansAndNullStayTyped() {
        assertThat(MissionController.exportCell(200.5)).isEqualTo(200.5);
        assertThat(MissionController.exportCell(3)).isEqualTo(3);
        assertThat(MissionController.exportCell(true)).isEqualTo(true);
        assertThat(MissionController.exportCell(null)).isNull();
    }

    @Test
    void anythingElseIsText() {
        assertThat(MissionController.exportCell("2026-13-45")).isEqualTo("2026-13-45");
        assertThat(MissionController.exportCell("Munich, Allemagne")).isEqualTo("Munich, Allemagne");
    }
}
