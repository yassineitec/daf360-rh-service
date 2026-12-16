package com.daf360.rh.mission;

import com.daf360.rh.repository.MissionExpenseLineRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** SQL Server refuses more than 2 100 parameters per statement: every lookup is chunked by 1 000. */
class MissionLookupsTest {

    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    MissionExpenseLineRepository lineRepo = mock(MissionExpenseLineRepository.class);
    MissionLookups lookups = new MissionLookups(jdbc, lineRepo);

    static List<Long> ids(int n) { return LongStream.rangeClosed(1, n).boxed().toList(); }

    @Test
    void users_andPays_areQueriedByChunksOf1000() {
        lookups.users(ids(2500));
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, times(3)).query(contains("FROM Users"), any(RowCallbackHandler.class), args.capture());
        assertThat(args.getAllValues()).extracting(a -> a.length).containsExactly(1000, 1000, 500);

        lookups.paysNames(ids(1001));
        verify(jdbc, times(2)).query(contains("FROM pays"), any(RowCallbackHandler.class), any(Object[].class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void expenseTotals_areAggregatedInSql_byChunks() {
        MissionExpenseLineRepository.MissionTotal t = mock(MissionExpenseLineRepository.MissionTotal.class);
        when(t.getMissionId()).thenReturn(7L);
        when(t.getTotal()).thenReturn(new BigDecimal("12.50"));
        when(lineRepo.sumAmountByMissionIds(anyCollection())).thenReturn(List.of()).thenReturn(List.of(t)).thenReturn(List.of());

        Map<Long, BigDecimal> totals = lookups.expenseTotals(ids(2001));

        ArgumentCaptor<Collection<Long>> chunk = ArgumentCaptor.forClass(Collection.class);
        verify(lineRepo, times(3)).sumAmountByMissionIds(chunk.capture());
        assertThat(chunk.getAllValues()).extracting(Collection::size).containsExactly(1000, 1000, 1);
        assertThat(totals).containsOnly(Map.entry(7L, new BigDecimal("12.50")));
    }

    @Test
    void emptyInput_noQuery() {
        assertThat(lookups.users(List.of())).isEmpty();
        assertThat(lookups.expenseTotals(List.of())).isEmpty();
        verifyNoInteractions(jdbc, lineRepo);
    }
}
