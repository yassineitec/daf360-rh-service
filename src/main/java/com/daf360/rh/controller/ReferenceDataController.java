package com.daf360.rh.controller;

import com.daf360.rh.dto.ref.CreateRefDataRequest;
import com.daf360.rh.dto.ref.MissionExpenseTypeDto;
import com.daf360.rh.dto.ref.SaveMissionExpenseTypeRequest;
import com.daf360.rh.dto.ref.PaysSchedulingDto;
import com.daf360.rh.dto.ref.PaysTimezoneDto;
import com.daf360.rh.dto.ref.UpdatePaysSchedulingRequest;
import com.daf360.rh.service.PaysSchedulingService;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import com.daf360.rh.dto.ref.RefDataItemDto;
import com.daf360.rh.dto.ref.TimezoneOptionDto;
import com.daf360.rh.dto.ref.UpdateGradeNoticePeriodRequest;
import com.daf360.rh.dto.ref.UpdatePaysTimezoneRequest;
import com.daf360.rh.service.PaysTimezoneService;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantContext;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.ReferenceDataService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/hr/ref")
@RequiredArgsConstructor
public class ReferenceDataController {

    private final ReferenceDataService refService;
    private final PaysSchedulingService paysSchedulingService;
    private final PaysTimezoneService  paysTimezoneService;
    private final TenantService        tenantService;
    /** One resolver for holidays across the whole app — see myHolidays. */
    private final com.daf360.rh.service.WorkingDayCalculator workingDays;
    private final JdbcTemplate         jdbc;
    private final com.daf360.rh.mission.MissionExpenseTypeService missionExpenseTypes;

    /**
     * The entities whose dimension lists this caller may read, as
     * {@link ReferenceDataService} wants them: a collection, or {@code null} for no filter.
     *
     * <p>These endpoints used to hand {@code paysId} straight from the query string to the
     * service, and the service returned EVERYTHING when it was absent. So the country
     * scoping was whatever the client chose to ask for, and any caller that simply omitted
     * the parameter — the create-candidate wizard did — saw every entity's grades,
     * disciplines and departments. That is not a filter, it is a suggestion.
     *
     * <p>{@code getPaysScope()}, not {@code getEffectivePaysId()}: a V74 role in LIST mode
     * covers several entities, and the single-id form keeps only one of them.
     *
     * <p>A requested {@code paysId} outside the scope is IGNORED rather than refused, and
     * the caller gets its own scope instead. These lists are structural reference data that
     * anyone in the company may read within their perimeter, so an out-of-perimeter ask is
     * a mis-wired screen, not an attack — and answering it with a 403 error page or an empty
     * dropdown hides the mistake rather than degrading past it.
     */
    private Collection<Long> readableP(Long requestedPaysId) {
        PaysScopeContext.Scope scope = tenantService.getPaysScope();
        // Global admin: honour an explicit pick (the ref-data admin screen manages one
        // entity at a time), otherwise no filter at all — today's behaviour for them.
        if (scope.all()) {
            return requestedPaysId != null ? List.of(requestedPaysId) : null;
        }
        // Unresolved scope — a token with no pays claim, an internal call. Deliberately
        // permissive, exactly as TenantService documents: emptying every dropdown for an
        // incomplete token is a louder failure than showing structural reference data.
        if (scope.paysIds().isEmpty()) {
            return requestedPaysId != null ? List.of(requestedPaysId) : null;
        }
        if (requestedPaysId != null && scope.paysIds().contains(requestedPaysId)) {
            return List.of(requestedPaysId);
        }
        return scope.paysIds();
    }

    // ── Grades ────────────────────────────────────────────────────────────────

    @GetMapping("/grades")
    @PreAuthorize("isAuthenticated()")
    public List<RefDataItemDto> getGrades(@RequestParam(required = false) Long paysId) {
        return refService.getGrades(readableP(paysId));
    }

    @PostMapping("/grades")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<RefDataItemDto> createGrade(@RequestBody CreateRefDataRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(refService.createGrade(req));
    }

    /**
     * PUT /api/hr/ref/grades/{id}/notice-period — the grade's DEFAULT préavis (V64).
     *
     * Not the employee's: the agreed figure is frozen on their contract. This only moves
     * the number a future negotiation starts from, so it never rewrites history.
     * A null/absent body clears the default.
     */
    @PutMapping("/grades/{id}/notice-period")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")   // review RH-050: ADMIN_ROLES removed
    public RefDataItemDto setGradeNoticePeriod(@PathVariable Long id,
                                              @RequestBody UpdateGradeNoticePeriodRequest req) {
        return refService.setGradeNoticePeriod(id, req.getNoticePeriodDays());
    }

    @DeleteMapping("/grades/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<Void> deleteGrade(@PathVariable Long id) {
        refService.deleteGrade(id);
        return ResponseEntity.noContent().build();
    }

    // ── Disciplines ───────────────────────────────────────────────────────────

    @GetMapping("/disciplines")
    @PreAuthorize("isAuthenticated()")
    public List<RefDataItemDto> getDisciplines(@RequestParam(required = false) Long paysId) {
        return refService.getDisciplines(readableP(paysId));
    }

    @PostMapping("/disciplines")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<RefDataItemDto> createDiscipline(@RequestBody CreateRefDataRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(refService.createDiscipline(req));
    }

    @DeleteMapping("/disciplines/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<Void> deleteDiscipline(@PathVariable Long id) {
        refService.deleteDiscipline(id);
        return ResponseEntity.noContent().build();
    }

    // ── NOG Levels ────────────────────────────────────────────────────────────

    @GetMapping("/nog-levels")
    @PreAuthorize("isAuthenticated()")
    public List<RefDataItemDto> getNogLevels(@RequestParam(required = false) Long paysId) {
        return refService.getNogLevels(readableP(paysId));
    }

    @PostMapping("/nog-levels")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<RefDataItemDto> createNogLevel(@RequestBody CreateRefDataRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(refService.createNogLevel(req));
    }

    @DeleteMapping("/nog-levels/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<Void> deleteNogLevel(@PathVariable Long id) {
        refService.deleteNogLevel(id);
        return ResponseEntity.noContent().build();
    }

    // ── Departments ───────────────────────────────────────────────────────────

    @GetMapping("/departments")
    @PreAuthorize("isAuthenticated()")
    public List<RefDataItemDto> getDepartments(@RequestParam(required = false) List<Long> paysId) {
        // Un pays (écrans RH) ou plusieurs (`paysId=179,53` : drapeaux de l'annuaire du shell),
        // bornés au périmètre du rôle ; null = aucun filtre (rôle « Tous les pays »).
        if (paysId == null || paysId.size() <= 1) {
            return refService.getDepartments(readableP(paysId == null || paysId.isEmpty() ? null : paysId.get(0)));
        }
        return refService.getDepartments(tenantService.resolvePaysList(paysId));
    }

    @PostMapping("/departments")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<RefDataItemDto> createDepartment(@RequestBody CreateRefDataRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(refService.createDepartment(req));
    }

    @DeleteMapping("/departments/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<Void> deleteDepartment(@PathVariable Long id) {
        refService.deleteDepartment(id);
        return ResponseEntity.noContent().build();
    }

    // ── Banks ─────────────────────────────────────────────────────────────────

    @GetMapping("/banks")
    @PreAuthorize("isAuthenticated()")
    public List<RefDataItemDto> getBanks(@RequestParam(required = false) Long paysId) {
        return refService.getBanks(readableP(paysId));
    }

    @PostMapping("/banks")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<RefDataItemDto> createBank(@RequestBody CreateRefDataRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(refService.createBank(req));
    }

    @DeleteMapping("/banks/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<Void> deleteBank(@PathVariable Long id) {
        refService.deleteBank(id);
        return ResponseEntity.noContent().build();
    }

    // ── Nationalities (global) ────────────────────────────────────────────────

    @GetMapping("/nationalities")
    @PreAuthorize("isAuthenticated()")
    public List<RefDataItemDto> getNationalities() {
        return refService.getNationalities();
    }

    @PostMapping("/nationalities")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<RefDataItemDto> createNationality(@RequestBody CreateRefDataRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(refService.createNationality(req));
    }

    @DeleteMapping("/nationalities/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<Void> deleteNationality(@PathVariable Long id) {
        refService.deleteNationality(id);
        return ResponseEntity.noContent().build();
    }

    // ── IT Asset Types (read-only — seeded via V23) ───────────────────────────

    @GetMapping("/it-asset-types")
    @PreAuthorize("isAuthenticated()")
    public List<RefDataItemDto> getItAssetTypes() {
        return refService.getItAssetTypes();
    }

    @PostMapping("/it-asset-types")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<RefDataItemDto> createItAssetType(@RequestBody CreateRefDataRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(refService.createItAssetType(req));
    }

    @DeleteMapping("/it-asset-types/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<Void> deleteItAssetType(@PathVariable Long id) {
        refService.deleteItAssetType(id);
        return ResponseEntity.noContent().build();
    }

    // ── Mission expense types (global, V156) ─────────────────────────────────

    /**
     * Types with their sub-expenses (V157) — the expense editor's choice (active ones);
     * {@code includeInactive=true} adds the deactivated types and sub-expenses.
     */
    @GetMapping("/mission-expense-categories")
    @PreAuthorize("isAuthenticated()")
    public List<MissionExpenseTypeDto> getMissionExpenseCategories(
            @RequestParam(defaultValue = "false") boolean includeInactive) {
        return missionExpenseTypes.list(includeInactive);
    }

    /** Adds a type with its sub-expenses. */
    @PostMapping("/mission-expense-categories")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<MissionExpenseTypeDto> createMissionExpenseCategory(@Valid @RequestBody SaveMissionExpenseTypeRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(missionExpenseTypes.create(req));
    }

    /** Edits a type's labels / order and replaces its sub-expense list. */
    @PutMapping("/mission-expense-categories/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public MissionExpenseTypeDto updateMissionExpenseCategory(@PathVariable Long id,
                                                             @Valid @RequestBody SaveMissionExpenseTypeRequest req) {
        return missionExpenseTypes.update(id, req);
    }

    @DeleteMapping("/mission-expense-categories/{id}")
    @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public ResponseEntity<Void> deleteMissionExpenseCategory(@PathVariable Long id) {
        missionExpenseTypes.deactivate(id);
        return ResponseEntity.noContent().build();
    }

    // ── Contract Types (per-country; read-only — no admin UI yet) ────────────

    @GetMapping("/contract-types")
    @PreAuthorize("isAuthenticated()")
    public List<RefDataItemDto> getContractTypes(@RequestParam(required = false) Long paysId) {
        return refService.getContractTypes(readableP(paysId));
    }

    // ── Entity (pays) timezones ───────────────────────────────────────────────
    //
    // The clock an entity's employees work on. Everything in the pointage module compares
    // wall-clock times ("08:00", "12:30") that only mean something in a zone, so this is a
    // prerequisite for presence automation — not a cosmetic setting.

    /**
     * Selectable IANA zones with their current offset, for the admin dropdown.
     * The offset is computed per request for display; only the id is ever persisted.
     */
    @GetMapping("/timezones")
    @PreAuthorize("isAuthenticated()")
    public List<TimezoneOptionDto> getTimezones() {
        return paysTimezoneService.timezoneCatalog();
    }

    /** Un pays du sélecteur de drapeaux de la navbar (shell). */
    public record HeaderPaysDto(Long id, String labelFr, String labelEn, String isoCode) {}

    /**
     * Les pays du sélecteur de drapeaux de la navbar — le PÉRIMÈTRE DU RÔLE de l'appelant.
     *
     * <ul>
     *   <li>Rôle « Pays de l'utilisateur » / « Liste de pays » : exactement les pays du rôle,
     *       y compris ceux qui n'ont encore aucun collaborateur (une entité peut avoir des
     *       affaires ou des clients en finance avant d'avoir des salariés RH).</li>
     *   <li>Rôle « Tous les pays » (ou portée non résolue) : la table compte environ 240
     *       pays ; on ne propose que ceux qui ont au moins un collaborateur actif, comme le
     *       faisait le sélecteur jusqu'ici.</li>
     * </ul>
     * Le code ISO donne le drapeau ({@code fi fi-tn}) ; un pays supprimé n'est jamais proposé.
     */
    @GetMapping("/pays/header")
    @PreAuthorize("isAuthenticated()")
    public List<HeaderPaysDto> getHeaderPays() {
        PaysScopeContext.Scope scope = tenantService.getPaysScope();
        org.springframework.jdbc.core.RowMapper<HeaderPaysDto> row = (rs, i) -> new HeaderPaysDto(
                rs.getLong("id"), rs.getString("french_label"),
                rs.getString("english_label"), rs.getString("iso_code"));
        if (scope.unfiltered()) {
            return jdbc.query(
                    "SELECT p.id, p.french_label, p.english_label, p.iso_code FROM [dbo].[pays] p " +
                    "WHERE ISNULL(p.deleted, 0) = 0 AND p.french_label IS NOT NULL " +
                    "  AND EXISTS (SELECT 1 FROM [dbo].[Users] u WHERE u.pays_id = p.id " +
                    "              AND (u.isActive = 1 OR u.isActive IS NULL) " +
                    "              AND " + com.daf360.rh.common.UserScope.realPeople("u") + ") " +
                    "ORDER BY p.french_label", row);
        }
        List<Long> ids = List.copyOf(scope.paysIds());
        return jdbc.query(
                "SELECT p.id, p.french_label, p.english_label, p.iso_code FROM [dbo].[pays] p " +
                "WHERE ISNULL(p.deleted, 0) = 0 AND p.french_label IS NOT NULL " +
                "  AND p.id IN (" + String.join(",", java.util.Collections.nCopies(ids.size(), "?")) + ") " +
                "ORDER BY p.french_label", row, ids.toArray());
    }

    /** All entities with their configured zone; a null timezone means automation is disabled. */
    @GetMapping("/pays")
    @PreAuthorize("isAuthenticated()")
    public List<PaysTimezoneDto> getPays() {
        return paysTimezoneService.listPays();
    }

    /**
     * Sets an entity's zone. Blank clears it (and disables its automation).
     *
     * ADMIN_REGIMES only (review RH-050 — ADMIN_LISTS removed): the setting is edited from the
     * regimes admin page, and whoever configures an entity's hours configures the clock those
     * hours are read in. The entity must be in the caller's perimeter (it was not checked:
     * another entity's zone could be changed by its id).
     */
    @PutMapping("/pays/{id}/timezone")
    @PreAuthorize("hasAuthority('ADMIN_REGIMES')")
    public ResponseEntity<Void> updatePaysTimezone(@PathVariable Long id,
                                                   @RequestBody UpdatePaysTimezoneRequest req) {
        if (!tenantService.getPaysScope().unfiltered() && !tenantService.allows(id)) {
            throw new org.springframework.security.access.AccessDeniedException("Entité hors de votre périmètre");
        }
        paysTimezoneService.setTimezone(id, req.getTimezone());
        return ResponseEntity.noContent().build();
    }

    // ── The caller's own public holidays ─────────────────────────────────────

    /**
     * Public holidays for the CALLER'S OWN entity, for the home calendar.
     *
     * NOT permission-gated, deliberately, and for the same reason as
     * {@code /api/hr/leave/my/calendar} next to it: it answers for the caller alone, every
     * employee may see the days their own company is closed, and demanding GET_HOLIDAYS would
     * blank the calendar for most of the company.
     *
     * Goes through {@code WorkingDayCalculator.holidayNames} rather than reading the table, so
     * the calendar, the leave day-count and the date pickers resolve holidays identically —
     * recurrence included. A second query here is how the three would drift.
     *
     * READS THE TOKEN'S OWN ENTITY, NOT {@code getEffectivePaysId()}.
     * -------------------------------------------------------------------------------------
     * That method answers « quelle portée cet appelant a-t-il », and returns null for a global
     * admin to mean « aucun filtre ». This endpoint asks the opposite question — « dans quel
     * pays cette personne travaille-t-elle » — and null there means « aucun pays ». Going
     * through it emptied the home calendar for every administrator while working for everyone
     * else, because an admin's own entity was thrown away before the lookup. An administrator
     * of several countries is still an employee of exactly one.
     */
    @GetMapping("/my/holidays")
    @PreAuthorize("isAuthenticated()")
    public List<Map<String, String>> myHolidays(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "fr") String lang) {
        Long paysId = TenantContext.get();
        if (paysId == null) {
            // A token with no entity resolves to no holidays rather than to everyone's:
            // showing another country's closures on someone's own calendar is worse than
            // showing none.
            return List.of();
        }
        return workingDays.holidayNames(paysId, from, to, lang).entrySet().stream()
                .map(e -> Map.of("date", e.getKey(), "name", e.getValue()))
                .toList();
    }

    // ── Entity (pays) working calendar ────────────────────────────────────────
    //
    // Which days are an entity's weekend, plus the two leave-scheduling delays that every
    // leave type inherits unless it sets its own (V109).
    //
    // `pays_weekends` had FIVE readers and no writer: the congé day-count, the presence
    // automation, the break deduction, the regime resolver and the holiday service all consult
    // it, and it silently falls back to Saturday/Sunday when a country has no rows. Until this
    // endpoint, changing it meant hand-written SQL.

    /** Entities worth configuring — those with employees, or with configuration already. */
    @GetMapping("/pays/scheduling")
    @PreAuthorize("hasAuthority('ADMIN_REGIMES')")   // review RH-050: ADMIN_LISTS, GET_PAYS removed
    public List<PaysSchedulingDto> getPaysScheduling() {
        return paysSchedulingService.list();
    }

    /**
     * Replaces an entity's weekend and its two default delays.
     *
     * Same gate as the timezone endpoint above, and for the same reason: whoever configures
     * the hours an entity works must be able to configure which days it works at all. Both
     * settings are edited from the same administration screen.
     */
    @PutMapping("/pays/{id}/scheduling")
    @PreAuthorize("hasAuthority('ADMIN_REGIMES')")   // review RH-050: ADMIN_LISTS removed
    public PaysSchedulingDto updatePaysScheduling(@PathVariable Long id,
                                                  @Valid @RequestBody UpdatePaysSchedulingRequest req,
                                                  Authentication auth) {
        return paysSchedulingService.update(id, req, actorIdOrNull(auth));
    }

    /** Best-effort actor for the audit line; a missing or odd principal must not fail a save. */
    private Long actorIdOrNull(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try { return Long.valueOf(auth.getPrincipal().toString()); }
        catch (NumberFormatException e) { return null; }
    }
}
