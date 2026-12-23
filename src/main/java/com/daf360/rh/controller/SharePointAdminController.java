package com.daf360.rh.controller;

import com.daf360.rh.service.document.DocumentTypeService;
import com.daf360.rh.service.sharepoint.DocKind;
import com.daf360.rh.service.sharepoint.GraphSharePointService;
import com.daf360.rh.service.sharepoint.KindRef;
import com.daf360.rh.service.sharepoint.SharePointAdminService;
import com.daf360.rh.service.sharepoint.SharePointLocationService;
import com.daf360.rh.service.sharepoint.SharePointResolver;
import com.daf360.rh.service.sharepoint.SharePointStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The SharePoint administration API: configure paths, browse the tree to pick them, see which
 * employees resolve, and pin a folder by hand.
 *
 * <p>Replaces the phase-A diagnostic controller, whose two read endpoints are folded in below.
 *
 * <p>Gated on {@code ADMIN_SHAREPOINT} (V86) alone. {@code ADMIN_ROLES}/{@code HR_ADMIN_ROLES}
 * were accepted too during the V86 roll-out; permissions review RH-050 removed them (role
 * administration is not SharePoint administration) — the migration gives ADMIN_SHAREPOINT to
 * the roles that relied on them. The same review holds the per-country endpoints (document
 * types, paths, the employee table, one employee's folder / diagnosis) to the caller's
 * entities: 403 outside them, and the lists only show rows of those entities.
 */
@RestController
@RequestMapping("/api/hr/sharepoint")
@RequiredArgsConstructor
public class SharePointAdminController {

    private static final String ADMIN =
            "hasAuthority('ADMIN_SHAREPOINT')";

    /** Year folders listed for a diagnosis. Enough to see the shape, not the whole history. */
    private static final int YEAR_SAMPLE = 5;

    private final SharePointResolver resolver;
    private final SharePointLocationService locationService;
    private final SharePointAdminService adminService;
    private final GraphSharePointService graph;
    private final com.daf360.rh.service.photo.ProfilePhotoWarmupService photoWarmup;
    private final DocumentTypeService documentTypeService;
    private final com.daf360.rh.history.SharePointActivityLogger activityLogger;
    private final com.daf360.rh.history.SharePointActivityService activityService;
    private final com.daf360.rh.security.TenantService tenantService;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    // ── Country scope (review RH-050) ─────────────────────────────────────────

    private boolean inScope(Long paysId) {
        return tenantService.getPaysScope().unfiltered() || tenantService.allows(paysId);
    }

    private void requirePays(Long paysId) {
        if (!inScope(paysId)) {
            throw new org.springframework.security.access.AccessDeniedException("Entité hors de votre périmètre");
        }
    }

    /** Same, from the "paysId" of an activity snapshot (a row read by its id). */
    private void requirePays(Map<String, String> snapshot) {
        String raw = snapshot == null ? null : snapshot.get("paysId");
        Long paysId = null;
        try { paysId = raw == null ? null : Long.valueOf(raw); } catch (NumberFormatException ignored) { }
        if (snapshot != null && snapshot.isEmpty()) return;   // unknown id: the service answers 404
        requirePays(paysId);
    }

    private Long profilePays(Long profileId) {
        List<Long> rows = jdbc.queryForList(
                "SELECT pays_id FROM [dbo].[employee_profiles] WHERE id = ?", Long.class, profileId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void requireProfile(Long profileId) {
        if (tenantService.getPaysScope().unfiltered()) return;
        requirePays(profilePays(profileId));
    }

    /** « Activité » of the SharePoint settings: paths and document types, newest first. */
    @GetMapping("/activity")
    @PreAuthorize(ADMIN)
    public ResponseEntity<List<com.daf360.rh.history.ProfileHistoryService.Entry>> activity() {
        return ResponseEntity.ok(activityService.getActivity());
    }
    private final com.daf360.rh.service.sharepoint.SharePointDocumentSyncService documentSync;
    private final com.daf360.rh.service.sharepoint.CandidateCvBackfillService cvBackfill;
    private final com.daf360.rh.service.sharepoint.CandidateCvMirror cvMirror;

    // ── DTOs ──────────────────────────────────────────────────────────────────

    /** @param problems empty when the stored template is valid — a non-empty list is why the
     *                  resolver treats this row as "no configuration" */
    public record LocationDto(Long id, Long paysId, String isoCode, String docKind,
                              String pathTemplate, boolean active, List<String> problems) {}

    @Data
    public static class SaveLocationRequest {
        @NotNull  private Long   paysId;
        @NotBlank private String docKind;
        @NotBlank private String pathTemplate;
    }

    @Data
    public static class PinFolderRequest {
        @NotBlank private String docKind;
        @NotBlank private String folderSegment;
    }

    @Data
    public static class SaveDocumentTypeRequest {
        @NotNull  private Long    paysId;
        @NotBlank private String  code;
        @NotBlank private String  labelFr;
                  private String  labelEn;
        /** Null means active -- creating a type you cannot select would be a strange default. */
                  private Boolean active;
                  private Integer sortOrder;
    }

    @Data
    public static class SetRequiredRequest {
        @NotNull  private Long    paysId;
        @NotBlank private String  code;
        @NotNull  private Boolean required;
    }

    public record FolderListingDto(String path, List<String> folders) {}

    public record EmployeeRowDto(Long profileId, Long userId, String fullName, String paysIso,
                                 String folderSegment, String source, SharePointStatus status,
                                 OffsetDateTime resolvedAt, String lastError) {}

    public record DiagnosisDto(Long profileId, String docKind, SharePointStatus status,
                              String path, String basePath, String employeeFolder,
                              String source, String detail, boolean graphConfigured,
                              List<String> files, List<String> years) {}

    public record BatchRowDto(Long profileId, String employeeFolder, SharePointStatus status,
                              String source, String detail) {}

    /** @param byStatus counts per status — the headline an operator actually reads */
    public record BatchResultDto(String docKind, int total, Map<String, Long> byStatus,
                                 List<BatchRowDto> rows) {}

    /**
     * One configurable kind offered by the path form.
     *
     * @param builtIn true for a {@link DocKind} -- those have behaviour attached (year scoping,
     *                their own template rules) and cannot be added or removed from the UI;
     *                false for a document type, which is just a row
     * @param label   what to show: the enum name for a built-in kind, the configured French
     *                label for a document type
     */
    public record KindDto(String code, boolean yearScoped, boolean builtIn, String label) {}

    // ── Reference ─────────────────────────────────────────────────────────────

    /**
     * The kinds a path can be configured for: the built-in ones, plus this country's document
     * types when {@code paysId} is given.
     *
     * <p>Document types are per country ({@code document_types}, V87), so they can only be
     * offered once a country is chosen. Without them the form could configure paths for three
     * kinds while the table held thirty-odd document rows it could not name — which is precisely
     * what made document folders uneditable here.
     *
     * @param paysId optional; omit for the built-in kinds alone
     */
    @GetMapping("/kinds")
    @PreAuthorize(ADMIN)
    public ResponseEntity<List<KindDto>> kinds(@RequestParam(required = false) Long paysId) {
        List<KindDto> kinds = new java.util.ArrayList<>(
                java.util.Arrays.stream(DocKind.values())
                        .map(k -> new KindDto(k.name(), k.isYearScoped(), true, k.name()))
                        .toList());
        if (paysId != null) {
            requirePays(paysId);
            for (var t : documentTypeService.forPays(paysId)) {
                // PHOTO exists in both vocabularies and shares one row in sharepoint_locations
                // (the key is (pays_id, doc_kind)). Listing it twice would offer the same row
                // under two entries and let a form overwrite the profile-photo path by accident.
                if (DocKind.from(t.code()).isPresent()) continue;
                kinds.add(new KindDto(t.code(), false, false, t.labelFr()));
            }
            // A person's own root folder (V162 interns, V166 candidate CVs): configurable per
            // country like a document type, so offered only once a country is chosen. The screen
            // keeps them out of the employee table's kind picker (no employee is filed there).
            kinds.add(new KindDto(SharePointLocationService.INTERN_DOCUMENT, false, false, "Dossiers stagiaires"));
            kinds.add(new KindDto(SharePointLocationService.CANDIDATE_CV, false, false, "CV candidats"));
        }
        return ResponseEntity.ok(kinds);
    }

    // ── Panel 0: the document-type vocabulary ─────────────────────────────────

    /** Every type for a country, deactivated ones included — they must be reactivatable. */
    @GetMapping("/document-types")
    @PreAuthorize(ADMIN)
    public ResponseEntity<List<DocumentTypeService.AdminRow>> documentTypes(@RequestParam Long paysId) {
        requirePays(paysId);
        return ResponseEntity.ok(documentTypeService.listForAdmin(paysId));
    }

    /** Creates or updates one type. 422 carries the validation keys. */
    @PutMapping("/document-types")
    @PreAuthorize(ADMIN)
    public ResponseEntity<List<String>> saveDocumentType(@RequestBody SaveDocumentTypeRequest req,
                                                         Authentication auth) {
        requirePays(req.getPaysId());
        String typeCode = req.getCode() == null ? "" : req.getCode().trim().toUpperCase(java.util.Locale.ROOT);
        java.util.Map<String, String> typeBefore = activityLogger.docType(req.getPaysId(), typeCode);
        List<String> problems = documentTypeService.save(
                req.getPaysId(), req.getCode(), req.getLabelFr(), req.getLabelEn(),
                req.getActive() == null || req.getActive(), req.getSortOrder(), actorId(auth));
        if (problems.isEmpty()) {
            activityLogger.log(typeBefore.isEmpty() ? "CREATE_DOCUMENT_TYPE" : "UPDATE_DOCUMENT_TYPE",
                    com.daf360.rh.history.SharePointActivityLogger.DOC_TYPE, typeBefore,
                    activityLogger.docType(req.getPaysId(), typeCode), actorId(auth));
        }
        return problems.isEmpty()
                ? ResponseEntity.noContent().build()
                : ResponseEntity.unprocessableEntity().body(problems);
    }

    /**
     * Deactivates a type — there is no delete.
     *
     * <p>Documents already filed store the code with no foreign key behind it, so removing the
     * row would label them with something nothing can resolve. Deactivation takes it out of the
     * dropdown and leaves every existing document readable.
     */
    @DeleteMapping("/document-types/{id}")
    @PreAuthorize(ADMIN)
    public ResponseEntity<Void> deactivateDocumentType(@PathVariable Long id, Authentication auth) {
        java.util.Map<String, String> typeBefore = activityLogger.docTypeById(id);
        requirePays(typeBefore);
        documentTypeService.deactivate(id, actorId(auth));
        activityLogger.log("DEACTIVATE_DOCUMENT_TYPE", com.daf360.rh.history.SharePointActivityLogger.DOC_TYPE,
                typeBefore, activityLogger.docTypeById(id), actorId(auth));
        return ResponseEntity.noContent().build();
    }

    /**
     * RH's checklist (V121): which types make this country's dossiers complete. Drives the
     * « Documents manquants » card, the documents bar and the nightly SharePoint sync.
     * 404 when the type has no row for this country (or V121 is not applied).
     */
    /** Live state of the run in flight — what the progress bar shows. */
    public record SyncProgressDto(int total, int done, String current, OffsetDateTime startedAt,
                                  int imported, int restored, int removed, int foldersListed,
                                  int foldersUnreadable, int foldersAmbiguous, int failed) {}

    /**
     * @param progress null when no run is going
     * @param lastRun  null before the first run (or without V121); its {@code outcome} is the
     *                 answer to "did it work?"
     */
    public record DocumentSyncStatusDto(boolean running, SyncProgressDto progress,
            com.daf360.rh.service.sharepoint.SharePointDocumentSyncService.RunDto lastRun) {}

    /** State of the SharePoint → dossier sync: polled by the screen while a run is going. */
    @GetMapping("/document-sync")
    @PreAuthorize(ADMIN)
    public ResponseEntity<DocumentSyncStatusDto> documentSyncStatus() {
        var live = documentSync.liveProgress();
        SyncProgressDto progress = live == null ? null : new SyncProgressDto(
                live.profilesTotal, live.profilesScanned, live.current, live.startedAt,
                live.imported, live.restored, live.removed, live.foldersListed,
                live.foldersUnreadable, live.foldersAmbiguous, live.profilesFailed);
        return ResponseEntity.ok(new DocumentSyncStatusDto(documentSync.isRunning(), progress, documentSync.lastRun()));
    }

    /**
     * Runs the nightly sync now, in the background — 202 at once, then poll GET. 409 when a run
     * (nightly or manual) is already going: two passes would only race on the same rows.
     */
    @PostMapping("/document-sync")
    @PreAuthorize(ADMIN)
    public ResponseEntity<Void> startDocumentSync() {
        return documentSync.startInBackground()
                ? ResponseEntity.accepted().build()
                : ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT).build();
    }

    // ── Candidate CVs → SharePoint (V166) ─────────────────────────────────────

    /** Last (or running) catch-up pass of candidate CVs not yet in SharePoint. */
    public record CvBackfillDto(boolean running, Integer total, Integer processed, Integer copied,
                                Integer already, Integer noFile, Integer noPath, Integer failed,
                                OffsetDateTime startedAt, OffsetDateTime finishedAt, String fatalError,
                                long pending) {}

    @GetMapping("/candidate-cv-backfill")
    @PreAuthorize(ADMIN)
    public ResponseEntity<CvBackfillDto> candidateCvBackfillStatus() {
        var r = cvBackfill.lastReport();
        long pending;
        try {
            pending = cvMirror.pendingIds().size();
        } catch (Exception e) {
            pending = -1;   // V166 not applied: the column does not exist
        }
        return ResponseEntity.ok(r == null
                ? new CvBackfillDto(cvBackfill.isRunning(), null, null, null, null, null, null, null, null, null, null, pending)
                : new CvBackfillDto(cvBackfill.isRunning(), r.total, r.processed, r.copied, r.already, r.noFile,
                        r.noPath, r.failed, r.startedAt, r.finishedAt, r.fatalError, pending));
    }

    /**
     * Copies now every candidate CV that has no SharePoint copy — 202 at once, then poll GET;
     * 409 when a pass is already running. All countries: copying exposes nothing, and each CV
     * only goes where its own country's CANDIDATE_CV path says.
     */
    @PostMapping("/candidate-cv-backfill")
    @PreAuthorize(ADMIN)
    public ResponseEntity<Void> startCandidateCvBackfill() {
        return cvBackfill.startInBackground()
                ? ResponseEntity.accepted().build()
                : ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT).build();
    }

    @PutMapping("/document-types/required")
    @PreAuthorize(ADMIN)
    public ResponseEntity<?> setRequired(@jakarta.validation.Valid @RequestBody SetRequiredRequest req,
                                            Authentication auth) {
        requirePays(req.getPaysId());
        try {
            String reqCode = req.getCode() == null ? "" : req.getCode().trim().toUpperCase(java.util.Locale.ROOT);
            java.util.Map<String, String> reqBefore = activityLogger.docType(req.getPaysId(), reqCode);
            boolean done = documentTypeService.setRequired(req.getPaysId(), req.getCode(), req.getRequired(), actorId(auth));
            if (done) {
                activityLogger.log("SET_DOCUMENT_REQUIRED", com.daf360.rh.history.SharePointActivityLogger.DOC_TYPE,
                        reqBefore, activityLogger.docType(req.getPaysId(), reqCode), actorId(auth));
            }
            return done
                    ? ResponseEntity.noContent().build()
                    : ResponseEntity.notFound().build();
        } catch (org.springframework.dao.DataAccessException dbError) {
            // Usually V121 (or V87) absent from THIS database — but say what the database said
            // rather than assume it: "V121 not applied" on a server where it is sends people
            // re-running a script that already succeeded.
            String cause = dbError.getMostSpecificCause().getMessage();
            org.slf4j.LoggerFactory.getLogger(SharePointAdminController.class)
                    .warn("Enregistrement de required_for_completion impossible ({} / {}) : {}",
                          req.getPaysId(), req.getCode(), cause);
            return ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT)
                    .body(java.util.Map.of("message", cause == null ? "" : cause));
        }
    }

    // ── Panel 1: configured paths ─────────────────────────────────────────────

    /**
     * Every configured path, with its validation problems if any.
     *
     * <p>Reports problems rather than hiding invalid rows: a template the resolver rejects
     * looks identical to no configuration at all from the outside, and that is precisely the
     * confusion worth eliminating.
     */
    @GetMapping("/locations")
    @PreAuthorize(ADMIN)
    public ResponseEntity<List<LocationDto>> locations() {
        return ResponseEntity.ok(locationService.listAll().stream()
                .filter(r -> inScope(r.paysId()))
                // kindCode, not docKind().name(): V87 fills this table with document-type codes
                // that have no enum constant, and reporting those as UNKNOWN_KIND made 32 valid
                // rows look broken. Validation routes on the code instead.
                .map(r -> new LocationDto(
                        r.id(), r.paysId(), r.isoCode(), r.kindCode(),
                        r.pathTemplate(), r.active(),
                        locationService.validateTemplateForCode(r.kindCode(), r.pathTemplate())))
                .toList());
    }

    /** Creates or replaces one country's path for one kind. 422 carries the validation keys. */
    @PutMapping("/locations")
    @PreAuthorize(ADMIN)
    public ResponseEntity<List<String>> saveLocation(@RequestBody SaveLocationRequest request,
                                                     Authentication auth) {
        // Code, not DocKind: a document type from document_types (V87) has no enum constant,
        // and rejecting it here is what used to make document paths uneditable in this tab.
        // The service validates the code against both vocabularies.
        requirePays(request.getPaysId());
        java.util.Map<String, String> pathBefore = activityLogger.location(request.getPaysId(), request.getDocKind());
        List<String> problems = adminService.saveLocation(
                request.getPaysId(), request.getDocKind(), request.getPathTemplate(), actorId(auth));
        if (problems.isEmpty()) {
            activityLogger.log(pathBefore.isEmpty() ? "CREATE_LOCATION" : "UPDATE_LOCATION",
                    com.daf360.rh.history.SharePointActivityLogger.LOCATION, pathBefore,
                    activityLogger.location(request.getPaysId(), request.getDocKind()), actorId(auth));
        }
        return problems.isEmpty()
                ? ResponseEntity.noContent().build()
                : ResponseEntity.unprocessableEntity().body(problems);
    }

    @DeleteMapping("/locations/{id}")
    @PreAuthorize(ADMIN)
    public ResponseEntity<Void> deleteLocation(@PathVariable Long id, Authentication auth) {
        java.util.Map<String, String> pathBefore = activityLogger.locationById(id);
        requirePays(pathBefore);
        adminService.deleteLocation(id);
        java.util.Map<String, String> pathAfter = activityLogger.locationById(id);
        if (pathAfter.isEmpty()) {
            // Hard delete: the line keeps the country, the kind and the path that went away.
            pathAfter.put("id", pathBefore.get("id"));
            pathAfter.put("paysId", pathBefore.get("paysId"));
            pathAfter.put("docKind", pathBefore.get("docKind"));
            pathAfter.put("deleted", "true");
        }
        activityLogger.log("DELETE_LOCATION", com.daf360.rh.history.SharePointActivityLogger.LOCATION,
                pathBefore, pathAfter, actorId(auth));
        return ResponseEntity.noContent().build();
    }

    // ── Folder browser ────────────────────────────────────────────────────────

    /**
     * Immediate subfolders of a path, so a path can be picked in the app instead of copied out
     * of a SharePoint tab. Omit {@code path} for the drive root.
     *
     * <p>400 on a rejected path rather than a sanitised one: this value is interpolated into a
     * Graph URL with reach over the whole site, so a path that needs cleaning is a path the
     * caller did not mean.
     */
    @GetMapping("/folders")
    @PreAuthorize(ADMIN)
    public ResponseEntity<FolderListingDto> folders(
            @RequestParam(required = false) String path) {
        try {
            SharePointAdminService.FolderListing listing = adminService.browse(path);
            return ResponseEntity.ok(new FolderListingDto(listing.path(), listing.folders()));
        } catch (IllegalArgumentException rejected) {
            return ResponseEntity.badRequest().build();
        }
    }

    // ── Panel 2: who resolves, who does not ───────────────────────────────────

    /**
     * The status table. Database only — no Graph call, whatever the row count.
     *
     * <p>{@code docKind} is a CODE from either vocabulary, so 400 here now means malformed, not
     * "not one of the three enum kinds". That distinction is the whole point of {@link KindRef}:
     * this endpoint used to reject every {@code document_types} row, which made the panel
     * unusable for the 15-odd document types whose paths the form next door could already save.
     * An unconfigured kind is not an error — it resolves to NO_CONFIG per employee, which is
     * exactly what this table exists to show.
     */
    @GetMapping("/employees")
    @PreAuthorize(ADMIN)
    public ResponseEntity<List<EmployeeRowDto>> employees(@RequestParam String docKind) {
        Optional<KindRef> kind = KindRef.parse(docKind);
        if (kind.isEmpty()) return ResponseEntity.badRequest().build();

        // Review RH-050: the table listed the employees of every entity.
        java.util.Set<Long> visible = new java.util.HashSet<>();
        boolean all = tenantService.getPaysScope().unfiltered();
        if (!all) {
            jdbc.query("SELECT id, pays_id FROM [dbo].[employee_profiles]", (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                long pays = rs.getLong("pays_id");
                if (!rs.wasNull() && tenantService.allows(pays)) visible.add(rs.getLong("id"));
            });
        }
        return ResponseEntity.ok(adminService.employeeRows(kind.get()).stream()
                .filter(r -> all || visible.contains(r.profileId()))
                .map(r -> new EmployeeRowDto(r.profileId(), r.userId(), r.fullName(), r.paysIso(),
                        r.folderSegment(), r.source(), r.status(), r.resolvedAt(), r.lastError()))
                .toList());
    }

    /**
     * Resolves every employee for one kind and reports the tally plus every row.
     *
     * <p>The operation that replaces "hope somebody opens the right page": resolution used to
     * happen only as a side effect of a request, so on the live tenant two employees out of
     * ~130 had a located photo and the rest had simply never been asked about.
     *
     * <p>POST because it writes the resolution cache, and sequential inside because a parallel
     * fan-out of 130 Graph lookups earns a 429 and a screenful of failures that say nothing
     * about the folders.
     */
    @PostMapping("/resolve")
    @PreAuthorize(ADMIN)
    public ResponseEntity<BatchResultDto> resolveAll(
            @RequestParam String docKind,
            @RequestParam(defaultValue = "false") boolean force) {

        Optional<KindRef> kind = KindRef.parse(docKind);
        if (kind.isEmpty()) return ResponseEntity.badRequest().build();

        List<SharePointResolver.BatchRow> rows = resolver.resolveAll(kind.get(), force);

        // Knowing WHERE the photo is does not put it on the page: the bytes are still fetched
        // lazily on first view, two Graph calls deep, and photo_url stays NULL so the frontend
        // never asks. Warming follows the resolve for PHOTO, in the BACKGROUND — a hundred
        // sequential downloads outlive any reverse-proxy read timeout, and the admin needs the
        // resolve verdict now, not in three minutes.
        if (DocKind.PHOTO.name().equals(kind.get().code())) {
            photoWarmup.warmInBackground("resolution admin");
        }
        Map<String, Long> byStatus = rows.stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        r -> r.status().name(), java.util.stream.Collectors.counting()));

        return ResponseEntity.ok(new BatchResultDto(kind.get().code(), rows.size(), byStatus,
                rows.stream()
                        .map(r -> new BatchRowDto(r.profileId(), r.employeeFolder(), r.status(),
                                r.source() == null ? null : r.source().name(), r.detail()))
                        .toList()));
    }

    // ── Manual override ───────────────────────────────────────────────────────

    /**
     * Pins one employee's folder segment. Checked against the tree first — an override
     * pointing at a folder that does not exist is worse than none, because it looks configured
     * and resolves to nothing.
     */
    @PutMapping("/employees/{profileId}/folder")
    @PreAuthorize(ADMIN)
    public ResponseEntity<String> pinFolder(@PathVariable Long profileId,
                                            @RequestBody PinFolderRequest request) {
        requireProfile(profileId);
        Optional<KindRef> kind = KindRef.parse(request.getDocKind());
        if (kind.isEmpty()) {
            return ResponseEntity.badRequest().body("SHAREPOINT.TEMPLATE.UNKNOWN_KIND");
        }
        return adminService.pinFolder(profileId, kind.get(), request.getFolderSegment())
                .map(problem -> ResponseEntity.unprocessableEntity().body(problem))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** Forgets an employee's resolution, override included, so the next lookup starts over. */
    @DeleteMapping("/employees/{profileId}/folder")
    @PreAuthorize(ADMIN)
    public ResponseEntity<Void> clearFolder(@PathVariable Long profileId,
                                            @RequestParam String docKind) {
        requireProfile(profileId);
        Optional<KindRef> kind = KindRef.parse(docKind);
        if (kind.isEmpty()) return ResponseEntity.badRequest().build();
        adminService.clearFolder(profileId, kind.get());
        return ResponseEntity.noContent().build();
    }

    // ── Panel 3: diagnosis ────────────────────────────────────────────────────

    /**
     * Resolves one employee for one kind and reports everything known about it — the answer to
     * "why is this person's document missing", which previously meant reading container logs
     * and hand-crafting Graph calls.
     *
     * @param force re-run discovery, ignoring both caches. Use after correcting a folder in
     *              SharePoint; without it a remembered failure is trusted for 24h.
     */
    @GetMapping("/diagnose")
    @PreAuthorize(ADMIN)
    public ResponseEntity<DiagnosisDto> diagnose(
            @RequestParam Long profileId,
            @RequestParam String docKind,
            @RequestParam(defaultValue = "false") boolean force) {

        requireProfile(profileId);
        Optional<KindRef> kind = KindRef.parse(docKind);
        if (kind.isEmpty()) return ResponseEntity.badRequest().build();

        SharePointResolver.ResolvedLocation loc = resolver.resolve(profileId, kind.get(), force);

        List<String> files = List.of();
        List<String> years = List.of();
        if (loc.isFound()) {
            years = kind.get().yearScoped() ? resolver.years(loc, YEAR_SAMPLE) : List.of();
            // For a year-scoped kind the files live under a year, not under basePath, so list
            // the newest year rather than reporting an empty folder that is not empty.
            String listAt = kind.get().yearScoped()
                    ? (years.isEmpty() ? null
                                       : loc.path().replace(
                                             com.daf360.rh.service.sharepoint.SharePointPaths.YEAR_TOKEN,
                                             years.get(0)))
                    : loc.basePath();
            if (listAt != null) {
                files = graph.listFiles(listAt).stream()
                        .map(GraphSharePointService.RemoteFile::name)
                        .toList();
            }
        }

        return ResponseEntity.ok(new DiagnosisDto(
                profileId, kind.get().code(), loc.status(), loc.path(), loc.basePath(),
                loc.employeeFolder(), loc.source() == null ? null : loc.source().name(),
                loc.detail(), graph.isConfigured(), files, years));
    }

    /**
     * Same convention as MissionController: the authentication principal is the user id.
     *
     * <p>Null rather than an AccessDeniedException, unlike there, because this only feeds
     * {@code updated_by} on an audit column. Refusing a valid path edit over an unreadable
     * principal would be trading a working feature for a nicer log line.
     */
    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try {
            return Long.valueOf(auth.getPrincipal().toString());
        } catch (NumberFormatException notAnId) {
            return null;
        }
    }
}
