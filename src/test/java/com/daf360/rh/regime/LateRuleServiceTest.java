package com.daf360.rh.regime;

import com.daf360.rh.domain.LateRule;
import com.daf360.rh.domain.WorkingTimeRegime;
import com.daf360.rh.dto.regime.LateRuleDto;
import com.daf360.rh.dto.regime.LateRuleDto.LateLevelDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.repository.LateRuleRepository;
import com.daf360.rh.repository.WorkingTimeRegimeRepository;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.AuditService;
import com.daf360.rh.service.LateRuleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LateRuleServiceTest {

    private static final Long PAYS = 179L, REGIME = 5L, OTHER = 6L;

    @Mock LateRuleRepository repo;
    @Mock WorkingTimeRegimeRepository regimeRepo;
    @Mock TenantService tenantService;
    @Mock AuditService auditService;
    @InjectMocks LateRuleService service;

    private static LateLevelDto level(int from, String name) {
        return new LateLevelDto(from, name, null, "RED", true);
    }

    private static LateRuleDto dto(LocalDate from, LocalDate to, LateLevelDto... levels) {
        return new LateRuleDto(null, REGIME, from, to, List.of(levels), null);
    }

    private static LateRule existing(long id, LocalDate from, LocalDate to) {
        return LateRule.builder().id(id).regimeId(REGIME).effectiveFrom(from).effectiveTo(to).build();
    }

    private void regime(long id, long pays, boolean active) {
        lenient().when(regimeRepo.findById(id)).thenReturn(Optional.of(WorkingTimeRegime.builder()
                .id(id).paysId(pays).labelFr("R" + id).isActive(active).build()));
    }

    @BeforeEach
    void regimes() {
        regime(REGIME, PAYS, true);
        regime(OTHER, PAYS, true);
    }

    private static LateRuleDto alsoTo(LateRuleDto d, Long... ids) {
        return new LateRuleDto(null, d.regimeId(), d.effectiveFrom(), d.effectiveTo(), d.levels(), List.of(ids));
    }

    private void saves() {
        lenient().when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void create_closesTheOpenRuleTheDayBefore_andSortsTheLevels() {
        saves();
        LateRule open = existing(1, LocalDate.of(2026, 1, 1), null);
        when(repo.findByRegimeIdInOrderByEffectiveFromDesc(List.of(REGIME))).thenReturn(List.of(open));

        LateRuleDto out = service.create(dto(LocalDate.of(2026, 7, 1), null,
                level(15, "Retard"), level(2, " Retard légal ")), null);

        assertThat(open.getEffectiveTo()).isEqualTo(LocalDate.of(2026, 6, 30));
        assertThat(out.levels()).extracting(LateLevelDto::fromMinutes).containsExactly(2, 15);
        assertThat(out.levels().get(0).labelFr()).isEqualTo("Retard légal");
        assertThat(out.levels().get(0).labelEn()).isEqualTo("Retard légal");
    }

    @Test
    void create_overlapIsRefused() {
        when(repo.findByRegimeIdInOrderByEffectiveFromDesc(List.of(REGIME)))
                .thenReturn(List.of(existing(1, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31))));

        assertThatThrownBy(() -> service.create(
                dto(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 1), level(1, "Retard")), null))
                .isInstanceOf(AppException.class).hasMessageContaining("01/03/2026");
        verify(repo, never()).save(any());
    }

    @Test
    void create_badLevelsAreRefused() {
        LocalDate d = LocalDate.of(2026, 1, 1);
        for (LateRuleDto bad : List.of(
                dto(d, null),
                dto(d, d.minusDays(1), level(1, "A")),
                dto(d, null, level(0, "A")),
                dto(d, null, level(5, "A"), level(5, "B")),
                dto(d, null, level(5, " ")),
                dto(d, null, new LateLevelDto(5, "A", null, "PINK", true)))) {
            assertThatThrownBy(() -> service.create(bad, null)).isInstanceOf(AppException.class);
        }
        verify(repo, never()).save(any());
    }

    @Test
    void applyAlsoTo_addsTheRule_orReplacesTheOneStartingThatDay() {
        saves();
        LocalDate d = LocalDate.of(2026, 7, 1);
        lenient().when(repo.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        LateRule sameDay = LateRule.builder().id(9L).regimeId(OTHER).effectiveFrom(d).build();
        when(repo.findByRegimeIdInOrderByEffectiveFromDesc(List.of(REGIME))).thenReturn(List.of());
        when(repo.findByRegimeIdInOrderByEffectiveFromDesc(List.of(OTHER))).thenReturn(List.of(sameDay));

        LateRuleDto out = service.create(alsoTo(dto(d, null, level(5, "Retard")), OTHER, REGIME), null);

        assertThat(out.regimeId()).isEqualTo(REGIME);
        assertThat(sameDay.getLevels()).extracting(l -> l.getFromMinutes()).containsExactly(5);
        verify(repo, org.mockito.Mockito.times(2)).save(any());
    }

    @Test
    void regimeOfAnotherCountry_orDeleted_isRefused() {
        saves();
        LateRuleDto d = dto(LocalDate.of(2026, 7, 1), null, level(5, "Retard"));
        regime(OTHER, 53L, true);
        assertThatThrownBy(() -> service.create(alsoTo(d, OTHER), null))
                .isInstanceOf(AppException.class).hasMessageContaining("autre pays");
        regime(REGIME, PAYS, false);
        assertThatThrownBy(() -> service.create(d, null))
                .isInstanceOf(AppException.class).hasMessageContaining("plus actif");
    }
}
