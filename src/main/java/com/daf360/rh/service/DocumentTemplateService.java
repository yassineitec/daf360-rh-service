package com.daf360.rh.service;

import com.daf360.rh.common.DocumentVariableCatalog;
import com.daf360.rh.domain.DocumentTemplate;
import com.daf360.rh.dto.document.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.DocumentTemplateRepository;
import com.daf360.rh.security.TenantContext;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.pdf.HrDocumentWording;
import com.daf360.rh.service.pdf.NumberToWordsEn;
import com.daf360.rh.service.pdf.NumberToWordsFr;
import com.daf360.rh.service.pdf.PdfClientService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class DocumentTemplateService {

    private final DocumentTemplateRepository repo;
    private final PdfClientService           pdfClient;
    private final JdbcTemplate               jdbc;
    private final ObjectMapper               objectMapper;
    private final TenantService              tenantService;

    private static final DateTimeFormatter DATE_FR  = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Pattern           VAR_PATTERN = Pattern.compile("\\{\\{([^}]+)}}");

    // Month labels with accents — used for date.monthLabel (new catalog variable)
    private static final String[] MONTH_LABELS_FR = {
        "janvier","février","mars","avril","mai","juin",
        "juillet","août","septembre","octobre","novembre","décembre"
    };

    // Month labels without accents — used in long-form dates matching PdfDocumentService format
    private static final String[] MOIS_FR = {
        "janvier","fevrier","mars","avril","mai","juin",
        "juillet","aout","septembre","octobre","novembre","decembre"
    };

    // English month labels — used for both date.monthLabel and long-form dates when lang="en".
    private static final String[] MONTH_LABELS_EN = {
        "January","February","March","April","May","June",
        "July","August","September","October","November","December"
    };

    // ── SQL ───────────────────────────────────────────────────────────────────

    private static final String EMPLOYEE_CTX_SQL =
        "SELECT ep.national_id, ep.cin_city, ep.cin_date, ep.hire_date, " +
        "       ep.probation_end_date, " + com.daf360.rh.lists.ContractTypeRefs.sqlCode("ep", "ctv") + " AS contract_type, ep.salaire_net_rh, " +
        "       ep.gender, ep.rib, ep.iban, " +
        "       u.fullName AS full_name, u.username AS ms365_email, " +
        "       ISNULL(g.label_fr, '') AS grade, " +
        "       ISNULL(d.label_fr, '') AS discipline, " +
        "       p.french_label AS pays_label, p.iso_code, " +
        "       ISNULL(b.label_fr, '') AS bank_name, " +
        "       c.first_name, c.last_name, " +
        "       ep.date_of_birth, ep.personal_address, " +
        "       n.label_fr AS nationality_fr, n.label_en AS nationality_en " +
        "FROM [dbo].[employee_profiles] ep " +
        "JOIN [dbo].[Users]       u ON u.id = ep.user_id " +
        "JOIN [dbo].[pays]        p ON p.id = ep.pays_id " +
        "LEFT JOIN [dbo].[candidates]  c ON c.id = ep.candidate_id " +
        "LEFT JOIN [dbo].[grades]       g ON g.id = ep.grade_id " +
        "LEFT JOIN [dbo].[disciplines]  d ON d.id = ep.discipline_id " +
        "LEFT JOIN [dbo].[banks]        b ON b.id = ep.bank_id " +
        "LEFT JOIN [dbo].[nationalities] n ON n.id = ep.nationality_id " +
        com.daf360.rh.lists.ContractTypeRefs.sqlJoin("ep", "ctv") +
        "WHERE ep.id = ?";

    // GERANT_* (rh V152): signatory of the certificat de travail, each key falling back to DG_*.
    private static final String DG_CTX_SQL =
        "SELECT cle, valeur FROM [dbo].[parameter_sets] " +
        "WHERE pays_id = ? AND cle IN " +
        "('DG_NAME','DG_CIN','DG_CIN_DATE','DG_CIN_CITY','DG_TITLE','COMPANY_NAME'," +
        " 'GERANT_NAME','GERANT_CIN','GERANT_CIN_DATE','GERANT_CIN_CITY','GERANT_TITLE')";

    // ── CRUD ──────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<DocumentTemplateDto> list(Long paysId, String category, boolean includeInactive) {
        List<DocumentTemplate> templates;
        boolean hasCategory = category != null && !category.isBlank();
        if (paysId == null) {
            // Admin all-entities view
            templates = hasCategory
                ? (includeInactive
                    ? repo.findByCategoryOrderByPaysIdAscNameAsc(category)
                    : repo.findByCategoryAndIsActiveTrueOrderByPaysIdAscNameAsc(category))
                : (includeInactive
                    ? repo.findAllByOrderByPaysIdAscCategoryAscNameAsc()
                    : repo.findAllByIsActiveTrueOrderByPaysIdAscCategoryAscNameAsc());
        } else {
            templates = hasCategory
                ? (includeInactive
                    ? repo.findByPaysIdAndCategoryOrderByNameAsc(paysId, category)
                    : repo.findByPaysIdAndCategoryAndIsActiveTrueOrderByNameAsc(paysId, category))
                : (includeInactive
                    ? repo.findByPaysIdOrderByCategoryAscNameAsc(paysId)
                    : repo.findByPaysIdAndIsActiveTrueOrderByCategoryAscNameAsc(paysId));
        }
        return templates.stream().map(this::toDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public DocumentTemplateDto getById(Long id) {
        DocumentTemplate tmpl = findOrThrow(id);
        assertPaysOwnership(tmpl);
        return toDto(tmpl);
    }

    public DocumentTemplateDto create(SaveDocumentTemplateDto dto, Long actorId) {
        // Périmètre du rôle, plus la permission admin (voir TenantService.resolvePays).
        Long effectivePaysId = tenantService.resolvePays(dto.getPaysId());
        String effectiveLang = dto.getLang() != null ? dto.getLang().trim().toLowerCase() : "fr";
        if (repo.existsByPaysIdAndNameAndLang(effectivePaysId, dto.getName(), effectiveLang)) {
            throw new AppException(ErrorCode.ALREADY_EXISTS,
                "Une maquette nommée \"" + dto.getName() + "\" existe déjà pour ce pays dans cette langue.");
        }
        DocumentTemplate tmpl = DocumentTemplate.builder()
            .paysId(effectivePaysId)
            .category(dto.getCategory())
            .lang(effectiveLang)
            .name(dto.getName().trim())
            .description(dto.getDescription())
            .htmlContent(dto.getHtmlContent())
            .variables(extractVariablesJson(dto.getHtmlContent()))
            .pageSize(dto.getPageSize() != null ? dto.getPageSize() : "A4")
            .sharepointLocation(dto.getSharepointLocation())
            .isActive(true)
            .createdBy(actorId)
            .createdAt(OffsetDateTime.now())
            .build();
        return toDto(repo.save(tmpl));
    }

    public DocumentTemplateDto update(Long id, SaveDocumentTemplateDto dto) {
        DocumentTemplate tmpl = findOrThrow(id);
        assertPaysOwnership(tmpl);
        String effectiveLang = dto.getLang() != null ? dto.getLang().trim().toLowerCase() : "fr";
        if (repo.existsByPaysIdAndNameAndLangAndIdNot(tmpl.getPaysId(), dto.getName(), effectiveLang, id)) {
            throw new AppException(ErrorCode.ALREADY_EXISTS,
                "Une maquette nommée \"" + dto.getName() + "\" existe déjà pour ce pays dans cette langue.");
        }
        tmpl.setCategory(dto.getCategory());
        tmpl.setLang(effectiveLang);
        tmpl.setName(dto.getName().trim());
        tmpl.setDescription(dto.getDescription());
        tmpl.setHtmlContent(dto.getHtmlContent());
        tmpl.setVariables(extractVariablesJson(dto.getHtmlContent()));
        tmpl.setPageSize(dto.getPageSize() != null ? dto.getPageSize() : tmpl.getPageSize());
        tmpl.setSharepointLocation(dto.getSharepointLocation());
        tmpl.setUpdatedAt(OffsetDateTime.now());
        return toDto(repo.save(tmpl));
    }

    public DocumentTemplateDto toggleActive(Long id) {
        DocumentTemplate tmpl = findOrThrow(id);
        assertPaysOwnership(tmpl);
        tmpl.setIsActive(!Boolean.TRUE.equals(tmpl.getIsActive()));
        tmpl.setUpdatedAt(OffsetDateTime.now());
        return toDto(repo.save(tmpl));
    }

    public void delete(Long id) {
        DocumentTemplate tmpl = findOrThrow(id);
        assertPaysOwnership(tmpl);
        tmpl.setIsActive(false);
        tmpl.setUpdatedAt(OffsetDateTime.now());
        repo.save(tmpl);
    }

    // ── Render ────────────────────────────────────────────────────────────────

    /** Admin preview — renders by template ID, uses placeholder context when profileId is null.
     * Uses the template's OWN stored language (not the caller's) so dates/amounts-in-words
     * match the language the template body is actually written in. */
    public byte[] render(Long templateId, Long employeeProfileId) {
        DocumentTemplate tmpl = findOrThrow(templateId);
        assertPaysOwnership(tmpl);
        requireProfileInScope(employeeProfileId);
        Map<String, String> ctx = resolveContext(employeeProfileId, tmpl.getPaysId(), tmpl.getLang());
        putAdvanceSamples(ctx, tmpl.getLang());
        putInterviewSamples(ctx);
        String resolved = replaceVariables(tmpl.getHtmlContent(), ctx);
        return pdfClient.generatePdfFromHtml(resolved, sanitizeFilename(tmpl.getName()) + ".pdf");
    }

    /**
     * Sample values for the advance.* variables (rh V128) in the admin previews only — the
     * real ones exist only once an advance is approved, and arrive through renderByName's
     * extraCtx. Without them the preview printed the raw {{advance.x}} tokens.
     */
    private static void putAdvanceSamples(Map<String, String> ctx, String lang) {
        boolean en = "en".equalsIgnoreCase(lang);
        ctx.putIfAbsent("advance.grantedAmount",        "1 500,000");
        ctx.putIfAbsent("advance.grantedAmountInWords", en ? "one thousand five hundred" : "mille cinq cents");
        ctx.putIfAbsent("advance.currency",             "TND");
        ctx.putIfAbsent("advance.effectiveDate",        "01/12/2026");
        ctx.putIfAbsent("advance.installments",         "3");
        ctx.putIfAbsent("advance.monthlyAmount",        "500,000");
        ctx.putIfAbsent("advance.firstDeductionMonth",  en ? "January 2027" : "janvier 2027");
        ctx.putIfAbsent("advance.lastDeductionMonth",   en ? "March 2027" : "mars 2027");
        ctx.putIfAbsent("advance.scheduleTable", en
                ? "<table class=\"s\"><tr><th>No.</th><th>Payroll month</th><th>Amount</th></tr>"
                  + "<tr><td>1</td><td>January 2027</td><td>500,000 TND</td></tr>"
                  + "<tr><td>2</td><td>February 2027</td><td>500,000 TND</td></tr>"
                  + "<tr><td>3</td><td>March 2027</td><td>500,000 TND</td></tr></table>"
                : "<table class=\"s\"><tr><th>N°</th><th>Mois de paie</th><th>Montant</th></tr>"
                  + "<tr><td>1</td><td>janvier 2027</td><td>500,000 TND</td></tr>"
                  + "<tr><td>2</td><td>février 2027</td><td>500,000 TND</td></tr>"
                  + "<tr><td>3</td><td>mars 2027</td><td>500,000 TND</td></tr></table>");
    }

    /** Category of the « compte rendu d'entretien » templates (one per country, Word model 03). */
    public static final String INTERVIEW_CATEGORY = "ENTRETIEN";

    /**
     * « Compte rendu d'entretien » of one PV from the country's active ENTRETIEN template, if the
     * admin kept one; empty → the caller falls back on pdf-service's built-in model. No employee
     * profile behind a candidate: the context is the {{interview.*}} / signatory variables built
     * by InterviewReportPdfFormatter.toTemplateVars, plus the date.* ones.
     */
    @Transactional(readOnly = true)
    public Optional<byte[]> renderInterviewReport(Long paysId, Map<String, String> vars) {
        return repo.findFirstByPaysIdAndCategoryAndIsActiveTrueOrderByIdAsc(paysId, INTERVIEW_CATEGORY)
                .map(tmpl -> {
                    Map<String, String> ctx = new HashMap<>(vars);
                    putDateVars(ctx);
                    return pdfClient.generatePdfFromHtml(replaceVariables(tmpl.getHtmlContent(), ctx),
                            sanitizeFilename(tmpl.getName()) + ".pdf");
                });
    }

    private static void putDateVars(Map<String, String> ctx) {
        LocalDate today = LocalDate.now();
        ctx.putIfAbsent("date.today", today.format(DATE_FR));
        ctx.putIfAbsent("date.year", String.valueOf(today.getYear()));
    }

    /**
     * Sample values for the interview.* variables (ENTRETIEN templates) in the admin previews —
     * the real ones exist only for a submitted PV. Same shape as the real ones (pre-rendered rows
     * and boxes), so the preview shows the layout as it will print.
     */
    private static void putInterviewSamples(Map<String, String> ctx) {
        ctx.putIfAbsent("interview.reference",   "ARX-RH-REC-2026-001-1");
        ctx.putIfAbsent("interview.year",        String.valueOf(LocalDate.now().getYear()));
        ctx.putIfAbsent("interview.candidate",   "[Nom et Prénom du Candidat]");
        ctx.putIfAbsent("interview.posteVise",   "[Intitulé du Poste] — Niveau : [Confirmé]");
        ctx.putIfAbsent("interview.type",        "[Type d'entretien]");
        ctx.putIfAbsent("interview.evaluators",  "[Évaluateur A], [Évaluateur B]");
        ctx.putIfAbsent("interview.dateLieu",    "Le 10/12/2026 à 09:30 — Tunis");
        ctx.putIfAbsent("interview.rows",
                "<tr><td class=\"c1\"><b>[Question notée]</b></td><td class=\"c2\">4 / 5</td><td class=\"c3\"></td></tr>"
                + "<tr><td class=\"c1\"><b>[Question notée]</b></td><td class=\"c2\">3 / 5</td><td class=\"c3\"></td></tr>"
                + "<tr><td class=\"c1\"><b>[Question à choix]</b></td><td class=\"c2\">—</td><td class=\"c3\">[Option choisie]</td></tr>"
                + "<tr><td class=\"c1\"><b>[Question texte]</b></td><td class=\"c2\">—</td><td class=\"c3\">[Réponse de l'évaluateur]</td></tr>");
        ctx.putIfAbsent("interview.avis",
                "<span class=\"box on\"></span>Retenir<span class=\"box\"></span>Dossier en attente<span class=\"box\"></span>Non retenu");
        ctx.putIfAbsent("interview.globalScore", "SCORE GLOBAL : 7 / 10");
        ctx.putIfAbsent("interview.summary",     "[Synthèse de l'évaluateur : points forts, points de vigilance, étapes suivantes]");
        ctx.putIfAbsent("interview.author",      "[Nom de l'évaluateur]");
        ctx.putIfAbsent("interview.validation",  "<div class=\"dec\">Décision : Validé — le 11/12/2026</div>");
    }

    /** The language of the active template of this name for this country, if any. */
    @Transactional(readOnly = true)
    public Optional<String> activeLang(String name, Long paysId) {
        return repo.findFirstByPaysIdAndNameAndIsActiveTrue(paysId, name).map(DocumentTemplate::getLang);
    }

    /** Whether renderByName() would really write this document in this language, not fall back to French. */
    @Transactional(readOnly = true)
    public boolean hasActive(String name, Long paysId, String lang) {
        return repo.findFirstByPaysIdAndNameAndLangAndIsActiveTrue(paysId, name, lang).isPresent();
    }

    /** Admin raw-HTML preview — renders arbitrary HTML without saving. */
    public byte[] previewRaw(String htmlContent, Long paysId, Long employeeProfileId, String lang) {
        Long effectivePaysId = tenantService.resolvePays(paysId);
        requireProfileInScope(employeeProfileId);
        Map<String, String> ctx = resolveContext(employeeProfileId, effectivePaysId, lang);
        putAdvanceSamples(ctx, lang);
        putInterviewSamples(ctx);
        String resolved = replaceVariables(htmlContent, ctx);
        return pdfClient.generatePdfFromHtml(resolved, "apercu.pdf");
    }

    /**
     * Production render by template name, in the requested language.
     * Called by PdfDocumentService with pre-generated document.ref / document.verificationCode
     * in extraCtx, so those are not overwritten by the generic resolveContext().
     * Falls back to the French row when the pays has no active template in the requested
     * language yet (e.g. a country onboarded before its English translation was authored),
     * and resolves variables using the ACTUAL row's language, never the requested one, so a
     * French fallback body never gets English dates/amounts mixed into it.
     * Returns Optional.empty() only if neither language has an active row for this pays.
     */
    public Optional<byte[]> renderByName(String name, Long paysId, Long profileId, String lang,
                                          Map<String, String> extraCtx) {
        String requestedLang = lang != null ? lang.trim().toLowerCase() : "fr";
        Optional<DocumentTemplate> tmplOpt = repo.findFirstByPaysIdAndNameAndLangAndIsActiveTrue(paysId, name, requestedLang);
        if (tmplOpt.isEmpty() && !"fr".equals(requestedLang)) {
            tmplOpt = repo.findFirstByPaysIdAndNameAndLangAndIsActiveTrue(paysId, name, "fr");
        }
        return tmplOpt.map(tmpl -> {
            Map<String, String> ctx = resolveContext(profileId, paysId, tmpl.getLang());
            if (extraCtx != null) ctx.putAll(extraCtx);
            String resolved = replaceVariables(tmpl.getHtmlContent(), ctx);
            return pdfClient.generatePdfFromHtml(resolved, sanitizeFilename(tmpl.getName()) + ".pdf");
        });
    }

    /** Emplacement SharePoint configuré pour la maquette active de ce nom/pays — indépendant de
     * la source de rendu (DB ou fichier statique) utilisée par renderByName(). Vide si aucune
     * maquette active, ou si son sharepoint_location n'a pas encore été renseigné. */
    @Transactional(readOnly = true)
    public Optional<String> getSharepointLocation(String name, Long paysId) {
        return repo.findFirstByPaysIdAndNameAndIsActiveTrue(paysId, name)
                .map(DocumentTemplate::getSharepointLocation)
                .filter(loc -> loc != null && !loc.isBlank());
    }

    // ── Variable catalog ──────────────────────────────────────────────────────

    public List<DocumentVariableCatalog.VariableDef> getVariableCatalog() {
        return DocumentVariableCatalog.ALL;
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private DocumentTemplate findOrThrow(Long id) {
        return repo.findById(id).orElseThrow(() ->
            new AppException(ErrorCode.NOT_FOUND, "Maquette introuvable: id=" + id));
    }

    private void assertPaysOwnership(DocumentTemplate tmpl) {
        // Une maquette d'un pays du périmètre du rôle (OWN / LIST / ALL) — plus « tout admin ».
        if (!tenantService.allows(tmpl.getPaysId())) {
            throw new AppException(ErrorCode.FORBIDDEN,
                "Accès refusé : cette maquette appartient à un autre pays.");
        }
    }

    /**
     * Review RH-050: the admin previews (render, preview-raw) take an employeeProfileId from the
     * request and resolve that person's data — salary, RIB, CIN — into the PDF. The profile must
     * belong to one of the caller's entities; before, any id was accepted. {@code null} = the
     * placeholder preview, nothing to check.
     */
    private void requireProfileInScope(Long employeeProfileId) {
        if (employeeProfileId == null) return;
        if (tenantService.getPaysScope().unfiltered()) return;
        List<Long> pays = jdbc.queryForList(
            "SELECT pays_id FROM [dbo].[employee_profiles] WHERE id = ?", Long.class, employeeProfileId);
        Long paysId = pays.isEmpty() ? null : pays.get(0);
        if (!tenantService.allows(paysId)) {
            throw new org.springframework.security.access.AccessDeniedException(
                "Dossier hors de votre périmètre");
        }
    }

    private DocumentTemplateDto toDto(DocumentTemplate t) {
        List<String> vars = null;
        if (t.getVariables() != null) {
            try {
                vars = objectMapper.readValue(t.getVariables(), new TypeReference<>() {});
            } catch (Exception ignored) {}
        }
        return DocumentTemplateDto.builder()
            .id(t.getId())
            .paysId(t.getPaysId())
            .category(t.getCategory())
            .lang(t.getLang())
            .name(t.getName())
            .description(t.getDescription())
            .htmlContent(t.getHtmlContent())
            .variables(vars)
            .pageSize(t.getPageSize())
            .sharepointLocation(t.getSharepointLocation())
            .isActive(t.getIsActive())
            .createdAt(t.getCreatedAt())
            .updatedAt(t.getUpdatedAt())
            .build();
    }

    /** Scans HTML for {{key}} tokens and stores them as a JSON array. */
    private String extractVariablesJson(String html) {
        Set<String> keys = new LinkedHashSet<>();
        Matcher m = VAR_PATTERN.matcher(html);
        while (m.find()) keys.add(m.group(1).trim());
        try {
            return objectMapper.writeValueAsString(keys);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }

    private String replaceVariables(String html, Map<String, String> ctx) {
        for (Map.Entry<String, String> e : ctx.entrySet()) {
            html = html.replace("{{" + e.getKey() + "}}", e.getValue() != null ? e.getValue() : "");
        }
        return html;
    }

    private String sanitizeFilename(String name) {
        return name.replaceAll("[^a-zA-Z0-9\\-_àâäéèêëîïôùûüç ]", "")
                   .trim().replace(' ', '_');
    }

    /**
     * Builds the full variable context map for a given employee profile and pays, in the
     * given language ("fr"/"en" — anything else falls back to "fr"). Every value that is
     * language-sensitive (dates, civilité, contract-duration label, amount-in-words) is
     * picked here so the template body itself never needs an {{#if}}-style branch — it just
     * references the same {{employee.xxx}}/{{document.xxx}} tokens regardless of language.
     * When profileId is null, every employee variable gets a labeled placeholder for preview.
     * document.ref and document.verificationCode default to "PREVIEW" — callers that need
     * real values must override them via the extraCtx parameter of renderByName().
     */
    private Map<String, String> resolveContext(Long profileId, Long paysId, String lang) {
        boolean isEnglish = "en".equalsIgnoreCase(lang);
        Map<String, String> ctx = new HashMap<>();

        // ── Date ──────────────────────────────────────────────────────────────
        LocalDate today = LocalDate.now();
        ctx.put("date.today",      today.format(DATE_FR));
        ctx.put("date.day",        String.valueOf(today.getDayOfMonth()));
        ctx.put("date.month",      String.valueOf(today.getMonthValue()));
        ctx.put("date.monthLabel", isEnglish ? MONTH_LABELS_EN[today.getMonthValue() - 1] : MONTH_LABELS_FR[today.getMonthValue() - 1]);
        ctx.put("date.year",       String.valueOf(today.getYear()));

        // ── Document defaults (overridden by extraCtx in production renders) ──
        ctx.put("document.date",             formatDateLong(today, isEnglish));
        ctx.put("document.ref",              "PREVIEW");
        ctx.put("document.verificationCode", "PREVIEW");

        // ── Company / DG parameters ───────────────────────────────────────────
        // "________" fallback mirrors PdfDocumentService.loadDgParameters() -- these
        // parameter_sets rows are only seeded for Tunisia (V19 migration), so any other
        // pays (e.g. Egypt, ~94 employees, zero rows) would otherwise leave the raw
        // "{{company.dgXxx}}" placeholder unresolved in the rendered document.
        ctx.put("company.dgName",    "________");
        ctx.put("company.dgCin",     "________");
        ctx.put("company.dgCinDate", "________");
        ctx.put("company.dgCinCity", "________");
        ctx.put("company.dgTitle",   "________");
        Map<String, String> signatoryParams = new HashMap<>();
        if (paysId != null) {
            try {
                List<Map<String, Object>> dgRows = jdbc.queryForList(DG_CTX_SQL, paysId);
                for (Map<String, Object> row : dgRows) {
                    String cle    = (String) row.get("cle");
                    String valeur = (String) row.get("valeur");
                    signatoryParams.put(cle, valeur);
                    switch (cle) {
                        case "DG_NAME"      -> ctx.put("company.dgName",    valeur);
                        case "DG_CIN"       -> ctx.put("company.dgCin",     valeur);
                        case "DG_CIN_DATE"  -> ctx.put("company.dgCinDate", valeur);
                        case "DG_CIN_CITY"  -> ctx.put("company.dgCinCity", valeur);
                        case "DG_TITLE"     -> ctx.put("company.dgTitle",   valeur);
                        case "COMPANY_NAME" -> ctx.put("company.name",      valeur);
                    }
                }
            } catch (Exception ex) {
                log.warn("Could not load DG parameters for paysId={}: {}", paysId, ex.getMessage());
            }
        }
        HrDocumentWording.Signatory gerant = HrDocumentWording.gerantSignatory(signatoryParams);
        ctx.put("company.gerantName",    gerant.name());
        ctx.put("company.gerantCin",     gerant.cin());
        ctx.put("company.gerantCinCity", gerant.cinCity());
        ctx.put("company.gerantCinDate", gerant.cinDate());
        ctx.put("company.gerantTitle",   gerant.title());

        // ── Employee data ─────────────────────────────────────────────────────
        if (profileId == null) {
            if (isEnglish) {
                ctx.put("employee.fullName",                   "[FULL NAME]");
                ctx.put("employee.firstName",                  "[FIRST NAME]");
                ctx.put("employee.lastName",                   "[LAST NAME]");
                ctx.put("employee.civilite",                   "Mr");
                ctx.put("employee.cin",                        "[ID NO.]");
                ctx.put("employee.cinCity",                    "[ID ISSUE CITY]");
                ctx.put("employee.cinDate",                    "[ID ISSUE DATE]");
                ctx.put("employee.grade",                      "[GRADE]");
                ctx.put("employee.position",                   "[POSITION]");
                ctx.put("employee.startDate",                  "[HIRE DATE]");
                ctx.put("employee.startDateMoisAn",            "[HIRE MONTH]");
                ctx.put("employee.titularisationDate",         "[TENURE DATE]");
                ctx.put("employee.contractType",               "[CONTRACT TYPE]");
                ctx.put("employee.contractDuration",           "[CONTRACT DURATION]");
                ctx.put("employee.salary",                     "[NET SALARY]");
                ctx.put("employee.salaireBrutAnnuel",          "[ANNUAL SALARY]");
                ctx.put("employee.salaireBrutAnnuelEnLettres", "[SALARY IN WORDS]");
                ctx.put("employee.salaireNetAnnuel",           "[ANNUAL NET SALARY]");
                ctx.put("employee.bank",                       "[BANK]");
                ctx.put("employee.rib",                        "[ACCOUNT NO.]");
                ctx.put("employee.iban",                       "[IBAN]");
                ctx.put("employee.city",                       "[CITY]");
                ctx.put("employee.email",                      "[EMAIL]");
                ctx.put("employee.nationality",                "[NATIONALITY]");
                ctx.put("employee.address",                    "[ADDRESS]");
                ctx.put("employee.birthDate",                  "[DATE OF BIRTH]");
                ctx.put("employee.birthCity",                  "[PLACE OF BIRTH]");
                ctx.put("employee.salaireNetAnnuelEnLettres",  "[NET SALARY IN WORDS]");
                ctx.put("employee.contractDurationLabel",      "[INDEFINITE / FIXED]");
                ctx.put("employee.dePosition",                 "[POSITION]");
                ctx.put("employee.civiliteLongue",             "[MR / MS]");
                ctx.putIfAbsent("company.name",                "[COMPANY]");
            } else {
                ctx.put("employee.fullName",                   "[NOM COMPLET]");
                ctx.put("employee.firstName",                  "[PRÉNOM]");
                ctx.put("employee.lastName",                   "[NOM]");
                ctx.put("employee.civilite",                   "M.");
                ctx.put("employee.cin",                        "[N° CIN]");
                ctx.put("employee.cinCity",                    "[VILLE CIN]");
                ctx.put("employee.cinDate",                    "[DATE CIN]");
                ctx.put("employee.grade",                      "[GRADE]");
                ctx.put("employee.position",                   "[POSTE]");
                ctx.put("employee.startDate",                  "[DATE EMBAUCHE]");
                ctx.put("employee.startDateMoisAn",            "[MOIS EMBAUCHE]");
                ctx.put("employee.titularisationDate",         "[DATE TITULARISATION]");
                ctx.put("employee.contractType",               "[TYPE CONTRAT]");
                ctx.put("employee.contractDuration",           "[DURÉE CONTRAT]");
                ctx.put("employee.salary",                     "[SALAIRE NET]");
                ctx.put("employee.salaireBrutAnnuel",          "[SALAIRE BRUT ANNUEL]");
                ctx.put("employee.salaireBrutAnnuelEnLettres", "[SALAIRE EN LETTRES]");
                ctx.put("employee.salaireNetAnnuel",           "[SALAIRE NET ANNUEL]");
                ctx.put("employee.bank",                       "[BANQUE]");
                ctx.put("employee.rib",                        "[RIB]");
                ctx.put("employee.iban",                       "[IBAN]");
                ctx.put("employee.city",                       "[VILLE]");
                ctx.put("employee.email",                      "[EMAIL]");
                ctx.put("employee.nationality",                "[NATIONALITÉ]");
                ctx.put("employee.address",                    "[ADRESSE]");
                ctx.put("employee.birthDate",                  "[DATE DE NAISSANCE]");
                ctx.put("employee.birthCity",                  "[LIEU DE NAISSANCE]");
                ctx.put("employee.salaireNetAnnuelEnLettres",  "[SALAIRE NET EN LETTRES]");
                ctx.put("employee.contractDurationLabel",      "[INDÉTERMINÉE / DÉTERMINÉE]");
                ctx.put("employee.dePosition",                 "[DE / D’ POSTE]");
                ctx.put("employee.civiliteLongue",             "[MONSIEUR / MADAME]");
                ctx.putIfAbsent("company.name",                "[ENTREPRISE]");
            }
            return ctx;
        }

        try {
            List<Map<String, Object>> rows = jdbc.queryForList(EMPLOYEE_CTX_SQL, profileId);
            if (rows.isEmpty()) {
                log.warn("No employee data found for profileId={}", profileId);
                return ctx;
            }
            Map<String, Object> r = rows.get(0);

            String firstName  = (String) r.get("first_name");
            String lastName   = (String) r.get("last_name");
            String fullName   = (String) r.get("full_name");
            String gender     = (String) r.get("gender");
            String grade      = (String) r.get("grade");
            String discipline = (String) r.get("discipline");
            String isoCode    = (String) r.get("iso_code");
            String paysLabel  = (String) r.get("pays_label");

            ctx.put("employee.fullName",  fullName != null ? fullName : (firstName + " " + lastName));
            ctx.put("employee.firstName", nvl(firstName));
            ctx.put("employee.lastName",  nvl(lastName));
            ctx.put("employee.civilite",  "FEMALE".equalsIgnoreCase(gender) ? (isEnglish ? "Ms" : "Mme") : (isEnglish ? "Mr" : "M."));
            ctx.put("employee.civiliteLongue", HrDocumentWording.civiliteLongue(gender, isEnglish));
            ctx.put("employee.cin",       nvl((String) r.get("national_id")));
            ctx.put("employee.cinCity",   nvl((String) r.get("cin_city")));
            ctx.put("employee.cinDate",   nvl((String) r.get("cin_date")));
            ctx.put("employee.grade",     nvl(grade));
            ctx.put("employee.position",  (grade != null && !grade.isEmpty()) ? grade : nvl(discipline));
            ctx.put("employee.dePosition", HrDocumentWording.dePosition(
                (grade != null && !grade.isEmpty()) ? grade : discipline));
            ctx.put("employee.email",     nvl((String) r.get("ms365_email")));
            ctx.put("employee.city",      deriveCity(isoCode, paysLabel, isEnglish));
            ctx.putIfAbsent("company.name", nvl(paysLabel));

            // Word models (rh V152): nationality, address, birth. The profile has no place of
            // birth (no column anywhere), so employee.birthCity stays a blank to fill by hand —
            // except in the lettre d'invitation, whose caller passes it in extraCtx.
            String nationality = (String) r.get(isEnglish ? "nationality_en" : "nationality_fr");
            String address     = (String) r.get("personal_address");
            ctx.put("employee.nationality", nationality != null && !nationality.isBlank() ? nationality : "________");
            ctx.put("employee.address",     address != null && !address.isBlank() ? address.trim() : "________");
            Object birthObj = r.get("date_of_birth");
            ctx.put("employee.birthDate",   birthObj instanceof java.sql.Date bd
                ? formatDateLong(bd.toLocalDate(), isEnglish) : "________");
            ctx.put("employee.birthCity",   "________");

            // Hire date — two formats
            Object hireDateObj = r.get("hire_date");
            if (hireDateObj instanceof java.sql.Date sd) {
                LocalDate hd = sd.toLocalDate();
                ctx.put("employee.startDate",       formatDateLong(hd, isEnglish));
                ctx.put("employee.startDateMoisAn", formatMoisAn(hd, isEnglish));
            } else {
                ctx.put("employee.startDate",       "________");
                ctx.put("employee.startDateMoisAn", "________");
            }

            // Titularisation date (probation end date, fallback to hire date)
            Object probEndObj = r.get("probation_end_date");
            if (probEndObj instanceof java.sql.Date pd) {
                ctx.put("employee.titularisationDate", formatDateLong(pd.toLocalDate(), isEnglish));
            } else if (hireDateObj instanceof java.sql.Date sd) {
                ctx.put("employee.titularisationDate", formatDateLong(sd.toLocalDate(), isEnglish));
            } else {
                ctx.put("employee.titularisationDate", "________");
            }

            // Contract
            String contractType = (String) r.get("contract_type");
            ctx.put("employee.contractType",     nvl(contractType));
            ctx.put("employee.contractDuration", deriveContractDuration(contractType, isEnglish));
            ctx.put("employee.contractDurationLabel", HrDocumentWording.contractDurationLabel(contractType, isEnglish));

            // Salary
            Object salaryObj = r.get("salaire_net_rh");
            if (salaryObj instanceof BigDecimal net) {
                ctx.put("employee.salary", formatAmount(net));
                BigDecimal annuel = net.multiply(BigDecimal.valueOf(12));
                ctx.put("employee.salaireBrutAnnuel",          formatAmount(annuel));
                ctx.put("employee.salaireBrutAnnuelEnLettres", isEnglish ? NumberToWordsEn.convert(annuel) : NumberToWordsFr.convert(annuel));
                ctx.put("employee.salaireNetAnnuel",           formatAmount(annuel));
                ctx.put("employee.salaireNetAnnuelEnLettres",  isEnglish ? NumberToWordsEn.convert(annuel) : NumberToWordsFr.convert(annuel));
            } else {
                ctx.put("employee.salary",                     "0");
                ctx.put("employee.salaireBrutAnnuel",          "0");
                ctx.put("employee.salaireBrutAnnuelEnLettres", isEnglish ? "zero" : "zéro");
                ctx.put("employee.salaireNetAnnuel",           "0");
                ctx.put("employee.salaireNetAnnuelEnLettres",  isEnglish ? "zero" : "zéro");
            }

            // Bank
            ctx.put("employee.bank", nvl((String) r.get("bank_name")));
            ctx.put("employee.rib",  nvl((String) r.get("rib")));
            ctx.put("employee.iban", nvl((String) r.get("iban")));

        } catch (Exception ex) {
            log.warn("Could not resolve employee context for profileId={}: {}", profileId, ex.getMessage());
        }

        return ctx;
    }

    // ── Format helpers ────────────────────────────────────────────────────────

    /** "15 janvier 2024" / "15 January 2024" — French has no accent in month, matching
     * PdfDocumentService.formatDateFr(); English mirrors the same day-month-year order. */
    private String formatDateLong(LocalDate d, boolean isEnglish) {
        if (d == null) return "________";
        String month = isEnglish ? MONTH_LABELS_EN[d.getMonthValue() - 1] : MOIS_FR[d.getMonthValue() - 1];
        return d.getDayOfMonth() + " " + month + " " + d.getYear();
    }

    /** "janvier 2024" / "January 2024" — matches PdfDocumentService.formatMoisAnFr(). */
    private String formatMoisAn(LocalDate d, boolean isEnglish) {
        if (d == null) return "________";
        String month = isEnglish ? MONTH_LABELS_EN[d.getMonthValue() - 1] : MOIS_FR[d.getMonthValue() - 1];
        return month + " " + d.getYear();
    }

    private String deriveCity(String iso, String label, boolean isEnglish) {
        if (iso == null) return label != null ? label : "________";
        return switch (iso.toUpperCase()) {
            case "TN" -> "Tunis";
            case "EG" -> isEnglish ? "Cairo" : "Le Caire";
            default   -> label != null ? label : "________";
        };
    }

    private String deriveContractDuration(String ct, boolean isEnglish) {
        if (ct == null) return isEnglish ? "indefinite" : "indeterminee";
        if (isEnglish) {
            return switch (ct.toUpperCase()) {
                case "PERMANENT", "CDI"  -> "indefinite (permanent)";
                case "FIXED_TERM", "CDD", "CIVP", "DETACHEMENT" -> "fixed";
                case "INTERN", "STAGE"     -> "internship";
                default           -> "indefinite";
            };
        }
        return switch (ct.toUpperCase()) {
            case "PERMANENT", "CDI"  -> "indeterminee (titulaire)";
            case "FIXED_TERM", "CDD", "CIVP", "DETACHEMENT" -> "determinee";
            case "INTERN", "STAGE"     -> "stage";
            default           -> "indeterminee";
        };
    }

    private String formatAmount(BigDecimal v) {
        if (v == null) return "0";
        long whole = v.longValue();
        String wholeStr = String.format("%,d", whole).replace(',', ' ');
        int cents = v.remainder(BigDecimal.ONE).multiply(BigDecimal.valueOf(100)).intValue();
        if (cents == 0) return wholeStr;
        return wholeStr + "," + String.format("%02d", cents);
    }

    private String nvl(String s) {
        return s != null ? s : "________";
    }
}
