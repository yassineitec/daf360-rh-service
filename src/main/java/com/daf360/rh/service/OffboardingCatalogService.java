package com.daf360.rh.service;

import com.daf360.rh.domain.OffboardingTaskCatalog;
import com.daf360.rh.dto.offboarding.OffboardingTaskCatalogDto;
import com.daf360.rh.dto.offboarding.SaveCatalogTaskDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.OffboardingTaskCatalogRepository;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.stream.Collectors;

@Service
@Transactional
@RequiredArgsConstructor
public class OffboardingCatalogService {

    private final OffboardingTaskCatalogRepository repo;
    private final TenantService tenantService;

    /** Optional so a hand-built service (tests) still works; the app always has it. */
    @Autowired(required = false)
    private AuditService auditService;

    private static final com.fasterxml.jackson.databind.ObjectMapper ACTIVITY_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    @Transactional(readOnly = true)
    public List<OffboardingTaskCatalogDto> list(Long paysId, String contractType) {
        requireInScope(paysId);
        List<OffboardingTaskCatalog> tasks = (contractType != null && !contractType.isBlank())
            ? repo.findByPaysIdAndContractTypeOrderByOrderIndexAsc(paysId, contractType)
            : repo.findByPaysIdOrderByContractTypeAscOrderIndexAsc(paysId);
        return tasks.stream().map(this::toDto).collect(Collectors.toList());
    }

    public OffboardingTaskCatalogDto create(SaveCatalogTaskDto dto) {
        requireInScope(dto.getPaysId());
        if (repo.existsByPaysIdAndContractTypeAndTaskCode(
                dto.getPaysId(), dto.getContractType(), dto.getTaskCode())) {
            throw new AppException(ErrorCode.ALREADY_EXISTS,
                "Un tâche avec le code '" + dto.getTaskCode() +
                "' existe déjà pour ce type de contrat.");
        }
        OffboardingTaskCatalog task = OffboardingTaskCatalog.builder()
            .paysId(dto.getPaysId())
            .contractType(dto.getContractType())
            .taskCode(dto.getTaskCode().toUpperCase().replace(" ", "_"))
            .taskLabel(dto.getTaskLabel())
            .ownerRole(dto.getOwnerRole())
            .isMandatory(dto.isMandatory())
            .isBlocking(dto.isBlocking())
            .slaWorkingDays(dto.getSlaWorkingDays())
            .orderIndex(dto.getOrderIndex())
            .isActive(true)
            .createdAt(OffsetDateTime.now())
            .build();
        OffboardingTaskCatalog saved = repo.save(task);
        logActivity("CREATE_CATALOG_TASK", saved.getId(), java.util.Map.of(), snapshot(saved));
        return toDto(saved);
    }

    public OffboardingTaskCatalogDto update(Long id, SaveCatalogTaskDto dto) {
        OffboardingTaskCatalog task = findOrThrow(id);
        requireInScope(task.getPaysId());
        java.util.Map<String, String> before = snapshot(task);
        if (repo.existsByPaysIdAndContractTypeAndTaskCodeAndIdNot(
                dto.getPaysId(), dto.getContractType(), dto.getTaskCode(), id)) {
            throw new AppException(ErrorCode.ALREADY_EXISTS,
                "Un autre tâche avec le code '" + dto.getTaskCode() +
                "' existe déjà pour ce type de contrat.");
        }
        task.setTaskLabel(dto.getTaskLabel());
        task.setOwnerRole(dto.getOwnerRole());
        task.setIsMandatory(dto.isMandatory());
        task.setIsBlocking(dto.isBlocking());
        task.setSlaWorkingDays(dto.getSlaWorkingDays());
        task.setOrderIndex(dto.getOrderIndex());
        OffboardingTaskCatalog saved = repo.save(task);
        logActivity("UPDATE_CATALOG_TASK", id, before, snapshot(saved));
        return toDto(saved);
    }

    public OffboardingTaskCatalogDto toggleActive(Long id) {
        OffboardingTaskCatalog task = findOrThrow(id);
        requireInScope(task.getPaysId());
        java.util.Map<String, String> before = snapshot(task);
        task.setIsActive(!Boolean.TRUE.equals(task.getIsActive()));
        OffboardingTaskCatalog saved = repo.save(task);
        logActivity(Boolean.TRUE.equals(saved.getIsActive()) ? "ACTIVATE_CATALOG_TASK" : "DEACTIVATE_CATALOG_TASK",
                id, before, snapshot(saved));
        return toDto(saved);
    }

    public void delete(Long id) {
        OffboardingTaskCatalog task = findOrThrow(id);
        requireInScope(task.getPaysId());
        java.util.Map<String, String> before = snapshot(task);
        task.setIsActive(false);
        OffboardingTaskCatalog saved = repo.save(task);
        logActivity("DELETE_CATALOG_TASK", id, before, snapshot(saved));
    }

    /** The task as the « Activité » panel compares it. */
    private static java.util.Map<String, String> snapshot(OffboardingTaskCatalog t) {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("taskLabel", t.getTaskLabel());
        m.put("taskCode", t.getTaskCode());
        m.put("contractType", t.getContractType());
        m.put("ownerRole", t.getOwnerRole());
        m.put("isMandatory", String.valueOf(Boolean.TRUE.equals(t.getIsMandatory())));
        m.put("isBlocking", String.valueOf(Boolean.TRUE.equals(t.getIsBlocking())));
        m.put("slaWorkingDays", t.getSlaWorkingDays() != null ? String.valueOf(t.getSlaWorkingDays()) : null);
        m.put("orderIndex", t.getOrderIndex() != null ? String.valueOf(t.getOrderIndex()) : null);
        m.put("isActive", String.valueOf(Boolean.TRUE.equals(t.getIsActive())));
        return m;
    }

    /**
     * One action-log line, values as JSON {field: value} of what changed (every filled field for
     * a creation); the label always rides along so a line names its task. Never fails the write.
     */
    private void logActivity(String action, Long id, java.util.Map<String, String> before,
                             java.util.Map<String, String> after) {
        if (auditService == null) return;
        try {
            java.util.Map<String, String> b = new java.util.LinkedHashMap<>();
            java.util.Map<String, String> a = new java.util.LinkedHashMap<>();
            java.util.Set<String> keys = new java.util.LinkedHashSet<>(after.keySet());
            keys.addAll(before.keySet());
            for (String k : keys) {
                if (java.util.Objects.equals(before.get(k), after.get(k))) continue;
                if (before.get(k) != null) b.put(k, before.get(k));
                a.put(k, after.get(k));
            }
            if (!a.containsKey("taskLabel")) a.put("taskLabel", after.get("taskLabel"));
            if (!b.isEmpty() && !b.containsKey("taskLabel")) b.put("taskLabel", after.get("taskLabel"));
            var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
            auditService.log(auth != null ? auth.getName() : "SYSTEM", action, "OffboardingTaskCatalog", id,
                    b.isEmpty() ? null : ACTIVITY_JSON.writeValueAsString(b), ACTIVITY_JSON.writeValueAsString(a));
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(OffboardingCatalogService.class)
                    .warn("Catalog task {} activity not logged: {}", id, e.getMessage());
        }
    }

    /**
     * Review RH-050: the catalogue of an entity is read and written only by a holder whose
     * role covers it — the paysId of the request and the task opened by its id were not
     * checked (403 otherwise).
     */
    public void requireInScope(Long paysId) {
        if (tenantService.getPaysScope().unfiltered()) return;
        if (!tenantService.allows(paysId)) {
            throw new org.springframework.security.access.AccessDeniedException(
                "Entité hors de votre périmètre");
        }
    }

    private OffboardingTaskCatalog findOrThrow(Long id) {
        return repo.findById(id).orElseThrow(() ->
            new AppException(ErrorCode.NOT_FOUND, "Tâche catalogue introuvable: id=" + id));
    }

    private OffboardingTaskCatalogDto toDto(OffboardingTaskCatalog t) {
        return OffboardingTaskCatalogDto.builder()
            .id(t.getId())
            .paysId(t.getPaysId())
            .contractType(t.getContractType())
            .taskCode(t.getTaskCode())
            .taskLabel(t.getTaskLabel())
            .ownerRole(t.getOwnerRole())
            .isMandatory(t.getIsMandatory())
            .isBlocking(t.getIsBlocking())
            .slaWorkingDays(t.getSlaWorkingDays())
            .orderIndex(t.getOrderIndex())
            .isActive(t.getIsActive())
            .createdAt(t.getCreatedAt())
            .build();
    }
}
