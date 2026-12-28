package com.daf360.rh.service;

import com.daf360.rh.domain.LateRule;
import com.daf360.rh.domain.LateRuleLevel;
import com.daf360.rh.domain.WorkingTimeRegime;
import com.daf360.rh.dto.regime.LateRuleDto;
import com.daf360.rh.dto.regime.LateRuleDto.LateLevelDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.LateRuleRepository;
import com.daf360.rh.repository.WorkingTimeRegimeRepository;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Lateness levels per working-time regime and period (V173, V174): « Retard légal » from 1 minute, « Retard »
 * from 15… Edited in the Régimes admin screen, read by the pointage's « Historique total ».
 *
 * A day of a regime belongs to at most one rule. A day no rule covers uses
 * {@link #DEFAULT_LEVELS}, so a regime nobody configured still reads like before.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class LateRuleService {

    public static final List<LateLevelDto> DEFAULT_LEVELS = List.of(
            new LateLevelDto(1,  "Retard légal", "Tolerated delay", "AMBER", false),
            new LateLevelDto(15, "Retard",       "Late",            "RED",   true));

    private static final Set<String> COLORS = Set.of("AMBER", "ORANGE", "RED", "PURPLE", "BLUE", "GREY");
    private static final int MAX_LEVELS = 8;

    private final LateRuleRepository repo;
    private final WorkingTimeRegimeRepository regimeRepo;
    private final TenantService tenantService;
    private final AuditService auditService;

    /** The rules of the country's active regimes, newest first. */
    @Transactional(readOnly = true)
    public List<LateRuleDto> list(Long paysId) {
        assertInScope(paysId);
        return rulesOf(regimeRepo.findByPaysIdAndIsActiveTrue(paysId).stream().map(WorkingTimeRegime::getId).toList());
    }

    /** The rules of these regimes, whatever the caller's scope — for the internal endpoints. */
    @Transactional(readOnly = true)
    public List<LateRuleDto> rulesOf(Collection<Long> regimeIds) {
        if (regimeIds.isEmpty()) return List.of();
        return repo.findByRegimeIdInOrderByEffectiveFromDesc(regimeIds).stream().map(LateRuleService::toDto).toList();
    }

    /**
     * Adds a rule. A rule without an end date that started earlier ends the day before the
     * new one; any other overlap is refused. All or nothing, copies to other regimes included.
     */
    public LateRuleDto create(LateRuleDto dto, Authentication auth) {
        validate(dto);
        WorkingTimeRegime regime = regimeOrThrow(dto.regimeId());
        LateRule saved = add(regime, dto, rulesOfOne(regime.getId()), auth);
        copyToOthers(regime, dto, auth);
        return toDto(saved);
    }

    /** Replaces the dates and levels of a rule; its regime never changes. */
    public LateRuleDto update(Long id, LateRuleDto dto, Authentication auth) {
        LateRule rule = findOrThrow(id);
        validate(dto);
        WorkingTimeRegime regime = regimeOrThrow(rule.getRegimeId());
        LateRule saved = replace(rule, regime, dto, auth);
        copyToOthers(regime, dto, auth);
        return toDto(saved);
    }

    /** Removes a rule: its days fall back to the built-in values. */
    public void delete(Long id, Authentication auth) {
        LateRule rule = findOrThrow(id);
        regimeOrThrow(rule.getRegimeId());
        auditService.log(actorId(auth), "DELETE_LATE_RULE", "LateRule", id, toDto(rule).toString(), null);
        repo.delete(rule);
    }

    private LateRule add(WorkingTimeRegime regime, LateRuleDto dto, List<LateRule> others, Authentication auth) {
        for (LateRule r : others) {
            if (r.getEffectiveTo() == null && r.getEffectiveFrom().isBefore(dto.effectiveFrom())) {
                r.setEffectiveTo(dto.effectiveFrom().minusDays(1));
                r.setUpdatedAt(OffsetDateTime.now());
                r.setUpdatedBy(actorLong(auth));
            }
        }
        assertNoOverlap(regime, dto, others, null);
        LateRule rule = LateRule.builder()
                .regimeId(regime.getId())
                .effectiveFrom(dto.effectiveFrom())
                .effectiveTo(dto.effectiveTo())
                .createdBy(actorLong(auth))
                .createdAt(OffsetDateTime.now())
                .build();
        addLevels(rule, dto.levels());
        LateRule saved = repo.save(rule);
        auditService.log(actorId(auth), "CREATE_LATE_RULE", "LateRule", saved.getId(), null, toDto(saved).toString());
        return saved;
    }

    private LateRule replace(LateRule rule, WorkingTimeRegime regime, LateRuleDto dto, Authentication auth) {
        assertNoOverlap(regime, dto, rulesOfOne(regime.getId()), rule.getId());
        String before = toDto(rule).toString();
        rule.setEffectiveFrom(dto.effectiveFrom());
        rule.setEffectiveTo(dto.effectiveTo());
        rule.setUpdatedAt(OffsetDateTime.now());
        rule.setUpdatedBy(actorLong(auth));
        // Old levels out first: Hibernate inserts before it deletes, and two levels of a rule
        // may not start at the same minute (UX_late_rule_levels_from).
        rule.getLevels().clear();
        repo.saveAndFlush(rule);
        addLevels(rule, dto.levels());
        LateRule saved = repo.save(rule);
        auditService.log(actorId(auth), "UPDATE_LATE_RULE", "LateRule", rule.getId(), before, toDto(saved).toString());
        return saved;
    }

    /** Same dates and levels for the other regimes asked; a rule starting that day is replaced. */
    private void copyToOthers(WorkingTimeRegime source, LateRuleDto dto, Authentication auth) {
        if (dto.applyAlsoTo() == null) return;
        for (Long id : new LinkedHashSet<>(dto.applyAlsoTo())) {
            if (id == null || id.equals(source.getId())) continue;
            WorkingTimeRegime other = regimeOrThrow(id);
            if (!source.getPaysId().equals(other.getPaysId()))
                throw invalid("Le régime « " + other.getLabelFr() + " » est d'un autre pays.");
            List<LateRule> rules = rulesOfOne(id);
            LateRule sameStart = rules.stream()
                    .filter(r -> r.getEffectiveFrom().equals(dto.effectiveFrom())).findFirst().orElse(null);
            if (sameStart != null) replace(sameStart, other, dto, auth);
            else add(other, dto, rules, auth);
        }
    }

    private List<LateRule> rulesOfOne(Long regimeId) {
        return repo.findByRegimeIdInOrderByEffectiveFromDesc(List.of(regimeId));
    }

    // ── Checks ────────────────────────────────────────────────────────────────

    private static void validate(LateRuleDto dto) {
        if (dto.effectiveFrom() == null) throw invalid("La date de début est obligatoire.");
        if (dto.effectiveTo() != null && dto.effectiveTo().isBefore(dto.effectiveFrom()))
            throw invalid("La date de fin précède la date de début.");
        if (dto.levels() == null || dto.levels().isEmpty())
            throw invalid("Ajoutez au moins un niveau de retard.");
        if (dto.levels().size() > MAX_LEVELS)
            throw invalid(MAX_LEVELS + " niveaux au maximum.");
        Set<Integer> starts = new HashSet<>();
        for (LateLevelDto l : dto.levels()) {
            if (l.labelFr() == null || l.labelFr().isBlank()) throw invalid("Chaque niveau doit avoir un nom.");
            if (l.labelFr().trim().length() > 60 || (l.labelEn() != null && l.labelEn().trim().length() > 60))
                throw invalid("Le nom d'un niveau ne dépasse pas 60 caractères.");
            if (l.fromMinutes() == null || l.fromMinutes() < 1 || l.fromMinutes() > 1439)
                throw invalid("Un niveau commence entre 1 et 1439 minutes de retard.");
            if (!starts.add(l.fromMinutes()))
                throw invalid("Deux niveaux commencent à la même minute (" + l.fromMinutes() + ").");
            if (l.color() == null || !COLORS.contains(l.color())) throw invalid("Couleur inconnue : " + l.color());
        }
    }

    private static void assertNoOverlap(WorkingTimeRegime regime, LateRuleDto dto, List<LateRule> others, Long selfId) {
        LocalDate to = dto.effectiveTo() != null ? dto.effectiveTo() : LocalDate.MAX;
        for (LateRule r : others) {
            if (r.getId() != null && r.getId().equals(selfId)) continue;
            LocalDate rTo = r.getEffectiveTo() != null ? r.getEffectiveTo() : LocalDate.MAX;
            if (!r.getEffectiveFrom().isAfter(to) && !rTo.isBefore(dto.effectiveFrom())) {
                throw invalid("Une autre règle du régime « " + regime.getLabelFr()
                        + " » couvre déjà une partie de cette période (à partir du "
                        + String.format("%02d/%02d/%d", r.getEffectiveFrom().getDayOfMonth(),
                                r.getEffectiveFrom().getMonthValue(), r.getEffectiveFrom().getYear()) + ").");
            }
        }
    }

    private void assertInScope(Long paysId) {
        PaysScopeContext.Scope scope = tenantService.getPaysScope();
        if (scope == null || scope.unfiltered() || paysId == null) return;
        if (!scope.paysIds().contains(paysId))
            throw new AppException(ErrorCode.FORBIDDEN, "Cette entité n'est pas dans votre périmètre.");
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static void addLevels(LateRule rule, List<LateLevelDto> levels) {
        levels.stream().sorted(Comparator.comparing(LateLevelDto::fromMinutes)).forEach(l ->
                rule.getLevels().add(LateRuleLevel.builder()
                        .rule(rule)
                        .fromMinutes(l.fromMinutes())
                        .labelFr(l.labelFr().trim())
                        .labelEn(l.labelEn() == null || l.labelEn().isBlank() ? l.labelFr().trim() : l.labelEn().trim())
                        .color(l.color())
                        .countsAsLate(Boolean.TRUE.equals(l.countsAsLate()))
                        .build()));
    }

    private static LateRuleDto toDto(LateRule r) {
        return new LateRuleDto(r.getId(), r.getRegimeId(), r.getEffectiveFrom(), r.getEffectiveTo(),
                r.getLevels().stream()
                        .sorted(Comparator.comparing(LateRuleLevel::getFromMinutes))
                        .map(l -> new LateLevelDto(l.getFromMinutes(), l.getLabelFr(), l.getLabelEn(),
                                l.getColor(), l.getCountsAsLate()))
                        .toList(), null);
    }

    /** The regime, in the caller's scope and still active: the rules of a deleted one are history. */
    private WorkingTimeRegime regimeOrThrow(Long id) {
        if (id == null) throw invalid("Le régime est obligatoire.");
        WorkingTimeRegime r = regimeRepo.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.REGIME_NOT_FOUND, "Régime introuvable : " + id));
        assertInScope(r.getPaysId());
        if (!Boolean.TRUE.equals(r.getIsActive()))
            throw invalid("Le régime « " + r.getLabelFr() + " » n'est plus actif.");
        return r;
    }

    private LateRule findOrThrow(Long id) {
        return repo.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Règle de retard introuvable : " + id));
    }

    private static AppException invalid(String message) {
        return new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, message);
    }

    private static String actorId(Authentication auth) {
        return auth != null && auth.getPrincipal() != null ? auth.getPrincipal().toString() : "SYSTEM";
    }

    private static Long actorLong(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try { return Long.valueOf(auth.getPrincipal().toString()); } catch (NumberFormatException e) { return null; }
    }
}
