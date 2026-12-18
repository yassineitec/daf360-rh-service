package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.dto.mission.MissionDto;
import com.daf360.rh.repository.MissionChangeRepository;
import com.daf360.rh.repository.MissionExpenseLineRepository;
import com.daf360.rh.repository.MissionStatusHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MissionMapperTest {

    MissionLookups lookups = mock(MissionLookups.class);
    MissionExpenseLineRepository lineRepo = mock(MissionExpenseLineRepository.class);
    MissionChangeRepository changeRepo = mock(MissionChangeRepository.class);
    MissionStatusHistoryRepository historyRepo = mock(MissionStatusHistoryRepository.class);
    MissionMapper mapper = new MissionMapper(lookups, lineRepo, new MissionExpenseTypeService(mock(com.daf360.rh.repository.MissionExpenseCategoryRepository.class), mock(com.daf360.rh.repository.MissionExpenseSubcategoryRepository.class)), changeRepo, historyRepo);

    static Mission mission(long id, MissionExpenseStatus expenses) {
        return Mission.builder().id(id).paysId(179L).employeeUserId(20L).createdBy(10L).title("Audit").city("Sfax")
                .scope(MissionScope.NATIONAL).status(MissionStatus.VALIDATED)
                .startDate(LocalDate.of(2026, 12, 20)).endDate(LocalDate.of(2026, 12, 22))
                .expenseStatus(expenses).expenseCurrency("EUR").decidedBy(30L).decisionReason("Client absent")
                .financeNotes("ok").build();
    }

    @BeforeEach
    void setUp() {
        when(lookups.users(any())).thenReturn(Map.of(20L, new MissionLookups.UserRow(20L, "Employé", "Ingénieur", 179L)));
        when(lookups.paysNames(any())).thenReturn(Map.of(179L, "Tunisie"));
        when(lookups.expenseTotals(any())).thenReturn(Map.of(1L, new BigDecimal("40")));
    }

    @Test
    void list_totalsComeFromTheAggregate_linesAreNotRead() {
        List<MissionDto> rows = mapper.toDtos(List.of(mission(1L, MissionExpenseStatus.DRAFT), mission(2L, null),
                mission(3L, MissionExpenseStatus.DRAFT)));

        assertThat(rows).extracting(MissionDto::getExpenseTotal)
                .containsExactly(new BigDecimal("40"), null, BigDecimal.ZERO);
        assertThat(rows.get(0).getEmployeeName()).isEqualTo("Employé");
        assertThat(rows.get(0).getEmployeePaysName()).isEqualTo("Tunisie");
        verify(lookups, times(1)).expenseTotals(any());
        verifyNoInteractions(lineRepo);
    }

    @Test
    void employeeView_readsNoExpenses_andHidesThem() {
        MissionDto d = mapper.toEmployeeDto(mission(1L, MissionExpenseStatus.FINANCE_VALIDATED));

        assertThat(d.getTitle()).isEqualTo("Audit");
        assertThat(d.getExpenseStatus()).isNull();
        assertThat(d.getExpenseCurrency()).isNull();
        assertThat(d.getExpenseTotal()).isNull();
        assertThat(d.getFinanceNotes()).isNull();
        assertThat(d.getDecisionReason()).isNull();
        verify(lookups, never()).expenseTotals(any());
        verifyNoInteractions(lineRepo, historyRepo, changeRepo);
    }
}
