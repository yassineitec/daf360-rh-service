package com.daf360.rh.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PayrollBypassPermissionTest {

    @Test
    void bypassDeadlinePermission_isInModulePayrollGroup() {
        assertThat(PermissionCatalog.PAYROLL_BYPASS_INPUT_DEADLINE).isEqualTo("PAYROLL_BYPASS_INPUT_DEADLINE");
        PermissionCatalog.PermGroup group = PermissionCatalog.GROUPS.stream()
                .filter(g -> g.label().equals("Module Payroll")).findFirst().orElseThrow();
        assertThat(group.codes()).contains("PAYROLL_BYPASS_INPUT_DEADLINE");
        assertThat(PermissionCatalog.ALL_CODES).contains("PAYROLL_BYPASS_INPUT_DEADLINE");
    }

    @Test
    void bypassDeadlinePermission_hasFrenchLabel() {
        PermissionDescriptions.Info info = PermissionDescriptions.of("PAYROLL_BYPASS_INPUT_DEADLINE");
        assertThat(info).isNotNull();
        assertThat(info.label()).isEqualTo("Saisir après la date limite de paie");
        assertThat(info.description()).startsWith("Valider ou modifier des absences");
    }
}
