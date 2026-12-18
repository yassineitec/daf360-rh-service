package com.daf360.rh.mission;

import com.daf360.rh.domain.MissionExpenseCategory;
import com.daf360.rh.domain.MissionExpenseSubcategory;
import com.daf360.rh.dto.ref.MissionExpenseTypeDto;
import com.daf360.rh.dto.ref.SaveMissionExpenseTypeRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.MissionExpenseCategoryRepository;
import com.daf360.rh.repository.MissionExpenseSubcategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Types de dépense des missions et leurs sous-dépenses (V156 / V157), gérés dans
 * Admin RH › Listes de référence › Types de dépense mission.
 *
 * Rien n'est supprimé physiquement : un type ou une sous-dépense retiré est désactivé, les
 * lignes de frais qui l'utilisent le gardent avec son libellé.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class MissionExpenseTypeService {

    static final int TYPE_CODE_MAX = 20;
    static final int SUB_CODE_MAX = 40;

    private final MissionExpenseCategoryRepository    typeRepo;
    private final MissionExpenseSubcategoryRepository subRepo;

    // ── Lecture ──────────────────────────────────────────────────────────────

    /** Types in display order, each with its sub-expenses; {@code includeInactive} adds the deactivated ones (both levels). */
    @Transactional(readOnly = true)
    public List<MissionExpenseTypeDto> list(boolean includeInactive) {
        Map<Long, List<MissionExpenseSubcategory>> subs = subRepo.findAllByOrderByCategoryIdAscSortOrderAscIdAsc().stream()
                .filter(s -> includeInactive || Boolean.TRUE.equals(s.getIsActive()))
                .collect(Collectors.groupingBy(MissionExpenseSubcategory::getCategoryId, LinkedHashMap::new, Collectors.toList()));
        var types = includeInactive
                ? typeRepo.findAllByOrderBySortOrderAscIdAsc()
                : typeRepo.findAllByIsActiveTrueOrderBySortOrderAscIdAsc();
        return types.stream().map(t -> toDto(t, subs.getOrDefault(t.getId(), List.of()))).toList();
    }

    /** Every type and sub-expense, deactivated ones included: what the expense lines are checked and labelled against. */
    @Transactional(readOnly = true)
    public Catalog catalog() {
        Map<String, MissionExpenseCategory> byCode = typeRepo.findAllByOrderBySortOrderAscIdAsc().stream()
                .collect(Collectors.toMap(MissionExpenseCategory::getCode, t -> t, (a, b) -> a, LinkedHashMap::new));
        Map<Long, MissionExpenseSubcategory> subs = subRepo.findAllByOrderByCategoryIdAscSortOrderAscIdAsc().stream()
                .collect(Collectors.toMap(MissionExpenseSubcategory::getId, s -> s, (a, b) -> a, LinkedHashMap::new));
        return new Catalog(byCode, subs);
    }

    /** Types by code and sub-expenses by id, for one request. */
    public record Catalog(Map<String, MissionExpenseCategory> types, Map<Long, MissionExpenseSubcategory> subs) {

        public MissionExpenseCategory type(String code) {
            return code == null ? null : types.get(code);
        }

        public MissionExpenseSubcategory sub(Long id) {
            return id == null ? null : subs.get(id);
        }

        /**
         * The line's type code, checked: a known type, and an ACTIVE one unless the line already
         * had it (a type deactivated in the admin leaves the lines that use it valid).
         */
        public String checkedType(String code, String current) {
            String c = code == null ? null : code.trim();
            MissionExpenseCategory known = type(c);
            if (known == null || (!Boolean.TRUE.equals(known.getIsActive()) && !c.equals(current))) {
                throw new AppException(ErrorCode.MISSION_EXPENSE_CATEGORY_INVALID, "Type de dépense inconnu ou désactivé : " + code);
            }
            return c;
        }

        /** Optional sub-expense: of that type, and active unless the line already had it. */
        public Long checkedSub(Long subId, String typeCode, Long current) {
            if (subId == null) return null;
            MissionExpenseSubcategory s = sub(subId);
            MissionExpenseCategory t = type(typeCode);
            if (s == null || t == null || !Objects.equals(s.getCategoryId(), t.getId())
                    || (!Boolean.TRUE.equals(s.getIsActive()) && !subId.equals(current))) {
                throw new AppException(ErrorCode.MISSION_EXPENSE_SUBCATEGORY_INVALID,
                        "Sous-dépense inconnue, désactivée ou d'un autre type : " + subId);
            }
            return subId;
        }
    }

    // ── Écriture (ADMIN_LISTS) ───────────────────────────────────────────────

    /**
     * Adds a type with its sub-expenses. The code comes from the French label when absent
     * (« Frais de visa » → FRAIS_DE_VISA); re-adding the code of a deactivated type reactivates it.
     */
    public MissionExpenseTypeDto create(SaveMissionExpenseTypeRequest req) {
        String labelFr = requireLabel(req.getLabelFr());
        String code = toCode(req.getCode() != null && !req.getCode().isBlank() ? req.getCode() : labelFr, TYPE_CODE_MAX);
        MissionExpenseCategory t = typeRepo.findByCode(code).orElse(null);
        if (t != null && Boolean.TRUE.equals(t.getIsActive())) {
            throw new AppException(ErrorCode.ALREADY_EXISTS, "Ce type de dépense existe déjà : " + code);
        }
        if (t == null) {
            int next = typeRepo.findAllByOrderBySortOrderAscIdAsc().stream()
                    .mapToInt(c -> c.getSortOrder() == null ? 0 : c.getSortOrder()).max().orElse(0) + 10;
            t = MissionExpenseCategory.builder().code(code).sortOrder(next).build();
        }
        t.setIsActive(true);
        apply(t, req, labelFr);
        t = typeRepo.save(t);
        return toDto(t, syncSubs(t.getId(), req.getSubcategories()));
    }

    /** Edits the labels / order of a type and replaces its sub-expense list (the code never changes). */
    public MissionExpenseTypeDto update(Long id, SaveMissionExpenseTypeRequest req) {
        MissionExpenseCategory t = typeRepo.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Type de dépense introuvable : " + id));
        apply(t, req, requireLabel(req.getLabelFr()));
        t = typeRepo.save(t);
        return toDto(t, syncSubs(t.getId(), req.getSubcategories()));
    }

    /** Deactivates the type: it leaves the choice, the lines that use it keep it and its label. */
    public void deactivate(Long id) {
        typeRepo.findById(id).ifPresent(t -> { t.setIsActive(false); typeRepo.save(t); });
    }

    private static void apply(MissionExpenseCategory t, SaveMissionExpenseTypeRequest req, String labelFr) {
        t.setLabelFr(labelFr);
        t.setLabelEn(req.getLabelEn() != null && !req.getLabelEn().isBlank() ? req.getLabelEn().trim() : labelFr);
        if (req.getSortOrder() != null) t.setSortOrder(req.getSortOrder());
    }

    /**
     * The wanted list, in order: a known id is updated (and reactivated), a new one added (or a
     * deactivated one with the same code reactivated), a known one left out deactivated.
     * Returns the active sub-expenses, in order.
     */
    private List<MissionExpenseSubcategory> syncSubs(Long typeId, List<SaveMissionExpenseTypeRequest.Sub> wanted) {
        List<MissionExpenseSubcategory> existing = subRepo.findByCategoryIdOrderBySortOrderAscIdAsc(typeId);
        Map<Long, MissionExpenseSubcategory> byId = existing.stream()
                .collect(Collectors.toMap(MissionExpenseSubcategory::getId, s -> s));
        Map<String, MissionExpenseSubcategory> byCode = existing.stream()
                .collect(Collectors.toMap(MissionExpenseSubcategory::getCode, s -> s, (a, b) -> a));
        Set<Long> kept = new HashSet<>();
        List<MissionExpenseSubcategory> out = new ArrayList<>();
        int order = 10;
        for (var w : wanted == null ? List.<SaveMissionExpenseTypeRequest.Sub>of() : wanted) {
            if (w == null || w.labelFr() == null || w.labelFr().isBlank()) continue;
            String fr = w.labelFr().trim();
            String en = w.labelEn() != null && !w.labelEn().isBlank() ? w.labelEn().trim() : fr;
            MissionExpenseSubcategory s = w.id() != null ? byId.get(w.id()) : null;
            if (w.id() != null && s == null) {
                throw new AppException(ErrorCode.MISSION_EXPENSE_SUBCATEGORY_INVALID,
                        "Sous-dépense inconnue pour ce type : " + w.id());
            }
            if (s == null) {
                String code = toCode(fr, SUB_CODE_MAX);
                MissionExpenseSubcategory same = byCode.get(code);
                if (same != null && same.getId() != null && !Boolean.TRUE.equals(same.getIsActive()) && !kept.contains(same.getId())) {
                    s = same;                              // a deactivated one re-added: reactivated
                } else if (same != null) {
                    code = uniqueCode(code, byCode.keySet());
                }
                if (s == null) {
                    s = MissionExpenseSubcategory.builder().categoryId(typeId).code(code).build();
                    byCode.put(code, s);
                }
            }
            s.setLabelFr(fr);
            s.setLabelEn(en);
            s.setSortOrder(order);
            s.setIsActive(true);
            order += 10;
            s = subRepo.save(s);
            kept.add(s.getId());
            out.add(s);
        }
        for (MissionExpenseSubcategory s : existing) {
            if (!kept.contains(s.getId()) && Boolean.TRUE.equals(s.getIsActive())) {
                s.setIsActive(false);
                subRepo.save(s);
            }
        }
        return out;
    }

    private static String uniqueCode(String base, Set<String> taken) {
        for (int i = 2; ; i++) {
            String suffix = "_" + i;
            String c = (base.length() + suffix.length() > SUB_CODE_MAX ? base.substring(0, SUB_CODE_MAX - suffix.length()) : base) + suffix;
            if (!taken.contains(c)) return c;
        }
    }

    private static String requireLabel(String label) {
        if (label == null || label.isBlank()) {
            throw new AppException(ErrorCode.MISSION_EXPENSE_CATEGORY_LABEL, "Le libellé est obligatoire");
        }
        return label.trim();
    }

    /** Upper-case ASCII code: accents dropped, other characters → « _ », at most {@code max} characters. */
    static String toCode(String raw, int max) {
        String s = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (s.isEmpty()) s = "TYPE";
        return s.length() > max ? s.substring(0, max).replaceAll("_+$", "") : s;
    }

    private static MissionExpenseTypeDto toDto(MissionExpenseCategory t, List<MissionExpenseSubcategory> subs) {
        return MissionExpenseTypeDto.builder()
                .id(t.getId()).code(t.getCode())
                .labelFr(t.getLabelFr()).labelEn(t.getLabelEn())
                .sortOrder(t.getSortOrder()).isActive(t.getIsActive())
                .subcategories(subs.stream().map(s -> MissionExpenseTypeDto.Sub.builder()
                        .id(s.getId()).code(s.getCode())
                        .labelFr(s.getLabelFr()).labelEn(s.getLabelEn())
                        .sortOrder(s.getSortOrder()).isActive(s.getIsActive())
                        .build()).toList())
                .build();
    }
}
