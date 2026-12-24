package com.daf360.rh.service.pdf;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.dto.pdf.DgParametersDto;
import com.daf360.rh.dto.pdf.EmployeeDataDto;
import com.daf360.rh.dto.pdf.GeneratedDocumentResponse;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.service.DocumentTemplateService;
import com.daf360.rh.service.sharepoint.GraphSharePointService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Year;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class PdfDocumentService {

    private final PdfClientService       pdfClient;
    private final JdbcTemplate           jdbc;
    private final AppProperties          appProperties;
    private final DocumentTemplateService documentTemplateService;
    private final GraphSharePointService  graphSharePointService;
    private final com.daf360.rh.service.sharepoint.EmployeeFolderResolver employeeFolderResolver;

    // -------------------------------------------------------------------------
    // SQL constants
    // -------------------------------------------------------------------------

    private static final String EMPLOYEE_SQL =
            "SELECT ep.id as ep_id, ep.user_id, ep.pays_id, ep.candidate_id, " +
            "ep.gender, ep.national_id, ep.cin_city, ep.cin_date, " +
            "ISNULL(g.label_fr,  '') AS grade, " +
            "ISNULL(d.label_fr,  '') AS discipline, " +
            com.daf360.rh.lists.ContractTypeRefs.sqlCode("ep", "ctv") + " AS contract_type, " +
            "ep.hire_date, ep.probation_end_date, ep.contract_end_date, " +
            "ISNULL(b.label_fr, '') AS bank_name, ep.rib, ep.iban, " +
            "u.fullName, u.username as ms365_email, " +
            "p.iso_code, p.french_label as pays_label, " +
            // firstName/lastName : uniquement pour construire le nom de dossier SharePoint
            // "Prénom NOM" — fullName ne garantit ni cet ordre ni cette casse.
            "c.first_name, c.last_name, " +
            // Word models (rh V152): identity block of the solde / certificat de travail.
            "ep.date_of_birth, ep.personal_address, n.label_fr AS nationality " +
            "FROM employee_profiles ep " +
            "JOIN [dbo].[Users] u ON u.id = ep.user_id " +
            "JOIN [dbo].[pays]  p ON p.id = ep.pays_id " +
            "LEFT JOIN [dbo].[candidates]   c ON c.id = ep.candidate_id " +
            "LEFT JOIN [dbo].[grades]      g ON g.id = ep.grade_id " +
            "LEFT JOIN [dbo].[disciplines] d ON d.id = ep.discipline_id " +
            "LEFT JOIN [dbo].[banks]       b ON b.id = ep.bank_id " +
            "LEFT JOIN [dbo].[nationalities] n ON n.id = ep.nationality_id " +
            com.daf360.rh.lists.ContractTypeRefs.sqlJoin("ep", "ctv") +
            "WHERE ep.id = ?";

    // GERANT_* (rh V152) sign the certificat de travail, each key falling back to its DG_* one.
    private static final String DG_SQL =
            "SELECT cle, valeur FROM parameter_sets " +
            "WHERE pays_id = ? AND cle IN ('DG_NAME','DG_CIN','DG_CIN_DATE','DG_CIN_CITY','DG_TITLE'," +
            "'GERANT_NAME','GERANT_CIN','GERANT_CIN_DATE','GERANT_CIN_CITY','GERANT_TITLE')";

    private static final String SALARY_SQL =
            "SELECT salaire_net_rh FROM [dbo].[employee_profiles] WHERE id = ?";

    // V23: hardware columns moved to it_assets — pivot them back for the PDF template
    private static final String PROV_SQL =
            "SELECT " +
            "  MAX(CASE WHEN iat.code='LAPTOP'          THEN CAST(ia.provided AS INT) ELSE 0 END) AS laptop_provided, " +
            "  MAX(CASE WHEN iat.code='MOUSE'           THEN CAST(ia.provided AS INT) ELSE 0 END) AS mouse_provided, " +
            "  MAX(CASE WHEN iat.code='KEYBOARD'        THEN CAST(ia.provided AS INT) ELSE 0 END) AS keyboard_provided, " +
            "  MAX(CASE WHEN iat.code='SCREEN'          THEN CAST(ia.provided AS INT) ELSE 0 END) AS screen_provided, " +
            "  MAX(CASE WHEN iat.code='HEADSET'         THEN CAST(ia.provided AS INT) ELSE 0 END) AS headset_provided, " +
            "  MAX(CASE WHEN iat.code='DOCKING_STATION' THEN CAST(ia.provided AS INT) ELSE 0 END) AS docking_station_provided, " +
            "  MAX(CASE WHEN iat.code='LAPTOP' THEN ia.serial_number END) AS laptop_sn, " +
            "  MAX(CASE WHEN iat.code='LAPTOP' THEN ia.brand_model   END) AS laptop_brand, " +
            "  MAX(CASE WHEN iat.code='SCREEN' THEN ia.serial_number END) AS screen_sn, " +
            "  MAX(CASE WHEN iat.code='SCREEN' THEN ia.brand_model   END) AS screen_brand, " +
            "  ip.license_other " +
            "FROM [dbo].[it_provisioning] ip " +
            "LEFT JOIN [dbo].[it_assets]      ia  ON ia.provisioning_id = ip.id " +
            "LEFT JOIN [dbo].[it_asset_types] iat ON iat.id = ia.asset_type_id " +
            "WHERE ip.id = ? " +
            "GROUP BY ip.id, ip.license_other";

    // cin_city / cin_date live on employee_profiles (V17), never on candidates: no migration
    // adds them there, and selecting c.cin_city broke the décharge with "Invalid column name"
    // on every database not patched by hand. Take them from the candidate's profile when one
    // exists (OUTER APPLY TOP 1: at IT-provisioning time the profile may not exist yet).
    // The CIN number too: candidates no longer carry one (V139), only the profile does.
    private static final String CAND_SQL =
            "SELECT c.first_name, c.last_name, c.gender, ep.national_id, c.pays_id, " +
            "       ep.cin_city, ep.cin_date " +
            "FROM [dbo].[candidates] c " +
            "OUTER APPLY (SELECT TOP 1 e.national_id, e.cin_city, e.cin_date FROM [dbo].[employee_profiles] e " +
            "             WHERE e.candidate_id = c.id ORDER BY e.id DESC) ep " +
            "WHERE c.id = ?";

    private static final String PAYS_SQL =
            "SELECT french_label, iso_code FROM pays WHERE id = ?";

    // -------------------------------------------------------------------------
    // Public methods
    // -------------------------------------------------------------------------

    // REQUIRES_NEW: runs in its own transaction so a PDF failure never rolls back the caller
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public GeneratedDocumentResponse generateDechargePdf(Long candidateId,
                                                         Long itProvisioningId,
                                                         String context,
                                                         Long generatedBy) {
        Map<String, Object> cand = jdbc.queryForList(CAND_SQL, candidateId)
                .stream().findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.CANDIDATE_NOT_FOUND));

        Map<String, Object> prov = jdbc.queryForList(PROV_SQL, itProvisioningId)
                .stream().findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.IT_PROVISIONING_NOT_FOUND));

        Long paysId = toLong(cand.get("pays_id"));
        Map<String, Object> pays = jdbc.queryForList(PAYS_SQL, paysId)
                .stream().findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.IT_PAYS_NOT_FOUND));

        DgParametersDto dg = loadDgParameters(paysId);

        String firstName  = (String) cand.get("first_name");
        String lastName   = (String) cand.get("last_name");
        String fullName   = firstName + " " + lastName;
        String gender     = (String) cand.get("gender");
        String nationalId = (String) cand.get("national_id");
        String cinCity    = (String) cand.get("cin_city");
        String cinDate    = cand.get("cin_date") != null ? cand.get("cin_date").toString() : "________";
        String isoCode    = (String) pays.get("iso_code");
        String paysLabel  = (String) pays.get("french_label");

        String verCode = generateVerificationCode();

        Map<String, Object> data = new HashMap<>();
        // DG info
        data.put("dgName",    dg.getDgName());
        data.put("dgCin",     dg.getDgCin());
        data.put("dgCinCity", dg.getDgCinCity());
        data.put("dgCinDate", dg.getDgCinDate());
        data.put("dgTitle",   dg.getDgTitle());
        // Employee identity
        data.put("civilite",   deriveCivilite(gender));
        data.put("fullName",   fullName);
        data.put("nationalId", nationalId != null ? nationalId : "________");
        data.put("cinCity",    cinCity != null ? cinCity : "________");
        data.put("cinDate",    cinDate);
        // Hardware
        data.put("laptop_provided",          Integer.valueOf(1).equals(prov.get("laptop_provided")));
        data.put("mouse_provided",           Integer.valueOf(1).equals(prov.get("mouse_provided")));
        data.put("keyboard_provided",        Integer.valueOf(1).equals(prov.get("keyboard_provided")));
        data.put("screen_provided",          Integer.valueOf(1).equals(prov.get("screen_provided")));
        data.put("headset_provided",         Integer.valueOf(1).equals(prov.get("headset_provided")));
        data.put("docking_station_provided", Integer.valueOf(1).equals(prov.get("docking_station_provided")));
        data.put("laptopBrand",   prov.getOrDefault("laptop_brand",  ""));
        data.put("laptopSn",      prov.getOrDefault("laptop_sn",     ""));
        data.put("screenBrand",   prov.getOrDefault("screen_brand",  ""));
        data.put("screenSn",      prov.getOrDefault("screen_sn",     ""));
        data.put("license_other", prov.getOrDefault("license_other", ""));
        // Meta
        data.put("city",              deriveCity(isoCode, paysLabel));
        data.put("date",              formatDateFr(LocalDate.now()));
        data.put("verificationCode",  verCode);
        data.put("documentRef",       "DECHARGE-" + Year.now().getValue());
        data.put("entityAddress",     "");
        data.put("context",           context != null ? context : "");

        byte[] bytes = pdfClient.generatePdf("decharge-responsabilite", data);
        return saveGeneratedDocument(null, "DECHARGE_RESPONSABILITE", bytes, verCode, generatedBy, fullName);
    }

    // Attestations: rendering is apart from saving, so a request can be previewed without
    // leaving a file, a record or a SharePoint copy behind. Generated from a request, they join
    // the decision's transaction: a failure leaves the request open.
    /** @param lang "fr" or "en" — which language's active template (see V99 migration) to
     * render; falls back to French if this pays has no template in the requested language. */
    public GeneratedDocumentResponse generateAttestationTravailPdf(Long employeeProfileId, Long requestId,
                                                          Long generatedBy, String lang) {
        return save(requestId, renderAttestationTravail(employeeProfileId, lang), generatedBy);
    }

    private Rendered renderAttestationTravail(Long employeeProfileId, String lang) {
        EmployeeDataDto emp    = loadEmployeeData(employeeProfileId);
        String          docRef = generateDocumentRef("RH-ATT-115", emp.getPaysId());
        String          verCode = generateVerificationCode();
        String sharepointLocation = documentTemplateService
                .getSharepointLocation("Attestation de Travail", emp.getPaysId()).orElse(null);

        Optional<byte[]> dbPdf = documentTemplateService.renderByName(
            "Attestation de Travail", emp.getPaysId(), employeeProfileId, lang,
            Map.of("document.ref", docRef, "document.verificationCode", verCode));
        if (dbPdf.isPresent()) {
            return new Rendered("ATTESTATION_TRAVAIL", dbPdf.get(), verCode,
                    emp.getFullName(), sharepointLocation, emp.getPaysId());
        }

        DgParametersDto     dg   = loadDgParameters(emp.getPaysId());
        Map<String, Object> data = buildCommonData(emp, dg, docRef, verCode);
        data.put("jobTitle",         emp.getGrade() != null ? emp.getGrade() : emp.getDiscipline());
        data.put("contractDuration", deriveContractDuration(emp.getContractType()));
        data.put("hireDate",         formatMoisAnFr(emp.getHireDate()));

        byte[] bytes = pdfClient.generatePdf("attestation-travail", data);
        return new Rendered("ATTESTATION_TRAVAIL", bytes, verCode,
                emp.getFullName(), sharepointLocation, emp.getPaysId());
    }

    public GeneratedDocumentResponse generateAttestationSalairePdf(Long employeeProfileId, Long requestId,
                                                          Long generatedBy, String lang) {
        return save(requestId, renderAttestationSalaire(employeeProfileId, lang), generatedBy);
    }

    private Rendered renderAttestationSalaire(Long employeeProfileId, String lang) {
        EmployeeDataDto emp    = loadEmployeeData(employeeProfileId);
        String          docRef = generateDocumentRef("RH-ATT-SAL", emp.getPaysId());
        String          verCode = generateVerificationCode();
        String sharepointLocation = documentTemplateService
                .getSharepointLocation("Attestation de Salaire", emp.getPaysId()).orElse(null);

        Optional<byte[]> dbPdf = documentTemplateService.renderByName(
            "Attestation de Salaire", emp.getPaysId(), employeeProfileId, lang,
            Map.of("document.ref", docRef, "document.verificationCode", verCode));
        if (dbPdf.isPresent()) {
            return new Rendered("ATTESTATION_SALAIRE", dbPdf.get(), verCode,
                    emp.getFullName(), sharepointLocation, emp.getPaysId());
        }

        List<Map<String, Object>> salaryRows = jdbc.queryForList(SALARY_SQL, employeeProfileId);
        BigDecimal salaireNet = salaryRows.isEmpty() || salaryRows.get(0).get("salaire_net_rh") == null
                ? BigDecimal.ZERO
                : (BigDecimal) salaryRows.get(0).get("salaire_net_rh");
        BigDecimal salaireNetAnnuel = salaireNet.multiply(BigDecimal.valueOf(12));

        DgParametersDto     dg   = loadDgParameters(emp.getPaysId());
        Map<String, Object> data = buildCommonData(emp, dg, docRef, verCode);
        data.put("jobTitle",                   emp.getGrade() != null ? emp.getGrade() : emp.getDiscipline());
        data.put("contractDuration",           deriveContractDuration(emp.getContractType()));
        data.put("hireDate",                   formatMoisAnFr(emp.getHireDate()));
        data.put("salaireBrutAnnuel",          formatAmount(salaireNetAnnuel));
        data.put("salaireBrutAnnuelEnLettres", NumberToWordsFr.convert(salaireNetAnnuel));
        data.put("salaireNetAnnuel",           formatAmount(salaireNetAnnuel));

        byte[] bytes = pdfClient.generatePdf("attestation-salaire", data);
        return new Rendered("ATTESTATION_SALAIRE", bytes, verCode,
                emp.getFullName(), sharepointLocation, emp.getPaysId());
    }

    public GeneratedDocumentResponse generateAttestationNonBeneficePretPdf(Long employeeProfileId, Long requestId,
                                                          Long generatedBy, String lang) {
        return save(requestId, renderAttestationNonBeneficePret(employeeProfileId, lang), generatedBy);
    }

    private Rendered renderAttestationNonBeneficePret(Long employeeProfileId, String lang) {
        EmployeeDataDto emp    = loadEmployeeData(employeeProfileId);
        String          docRef = generateDocumentRef("RH-ATT-PRET", emp.getPaysId());
        String          verCode = generateVerificationCode();
        String sharepointLocation = documentTemplateService
                .getSharepointLocation("Attestation de Non-Benefice de Pret", emp.getPaysId()).orElse(null);

        Optional<byte[]> dbPdf = documentTemplateService.renderByName(
            "Attestation de Non-Benefice de Pret", emp.getPaysId(), employeeProfileId, lang,
            Map.of("document.ref", docRef, "document.verificationCode", verCode));
        if (dbPdf.isPresent()) {
            return new Rendered("ATTESTATION_NON_BENEFICE_PRET", dbPdf.get(), verCode,
                    emp.getFullName(), sharepointLocation, emp.getPaysId());
        }

        DgParametersDto     dg   = loadDgParameters(emp.getPaysId());
        Map<String, Object> data = buildCommonData(emp, dg, docRef, verCode);

        byte[] bytes = pdfClient.generatePdf("attestation-non-benefice-pret", data);
        return new Rendered("ATTESTATION_NON_BENEFICE_PRET", bytes, verCode,
                emp.getFullName(), sharepointLocation, emp.getPaysId());
    }

    public GeneratedDocumentResponse generateAttestationTitularisationPdf(Long employeeProfileId, Long requestId,
                                                          Long generatedBy, String lang) {
        return save(requestId, renderAttestationTitularisation(employeeProfileId, lang), generatedBy);
    }

    private Rendered renderAttestationTitularisation(Long employeeProfileId, String lang) {
        EmployeeDataDto emp = loadEmployeeData(employeeProfileId);

        if (emp.getContractType() == null || !"PERMANENT".equalsIgnoreCase(emp.getContractType())) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "L'attestation de titularisation est reservee aux employes en CDI.");
        }

        String docRef  = generateDocumentRef("RH-ATT-TIT", emp.getPaysId());
        String verCode = generateVerificationCode();
        String sharepointLocation = documentTemplateService
                .getSharepointLocation("Attestation de Titularisation", emp.getPaysId()).orElse(null);

        Optional<byte[]> dbPdf = documentTemplateService.renderByName(
            "Attestation de Titularisation", emp.getPaysId(), employeeProfileId, lang,
            Map.of("document.ref", docRef, "document.verificationCode", verCode));
        if (dbPdf.isPresent()) {
            return new Rendered("ATTESTATION_TITULARISATION", dbPdf.get(), verCode,
                    emp.getFullName(), sharepointLocation, emp.getPaysId());
        }

        LocalDate       titularisationDate = emp.getProbationEndDate() != null ? emp.getProbationEndDate() : emp.getHireDate();
        DgParametersDto dg                 = loadDgParameters(emp.getPaysId());
        Map<String, Object> data           = buildCommonData(emp, dg, docRef, verCode);
        data.put("jobTitle",           emp.getGrade() != null ? emp.getGrade() : emp.getDiscipline());
        data.put("titularisationDate", formatDateFr(titularisationDate));

        byte[] bytes = pdfClient.generatePdf("attestation-titularisation", data);
        return new Rendered("ATTESTATION_TITULARISATION", bytes, verCode,
                emp.getFullName(), sharepointLocation, emp.getPaysId());
    }

    /** A document ready to be saved, or only shown. */
    private record Rendered(String docType, byte[] bytes, String verCode, String employeeName,
                            String sharepointLocation, Long paysId) {}

    private GeneratedDocumentResponse save(Long requestId, Rendered r, Long generatedBy) {
        return saveGeneratedDocument(requestId, r.docType(), r.bytes(), r.verCode(), generatedBy,
                r.employeeName(), r.sharepointLocation(), r.paysId());
    }

    // ── Documents of a self-service request (V167) ───────────────────────────

    /** Request types the application can write itself → name of their template. */
    private static final Map<String, String> REQUEST_TEMPLATES = Map.of(
            "ATTESTATION_TRAVAIL",               "Attestation de Travail",
            "ATTESTATION_SALAIRE",               "Attestation de Salaire",
            "ATTESTATION_NON_BENEFICE_PRET",     "Attestation de Non-Benefice de Pret",
            "ATTESTATION_TITULARISATION",        "Attestation de Titularisation",
            "ATTESTATION_DOMICILIATION_SALAIRE", "Attestation de Domiciliation de Salaire");

    public static boolean canGenerate(String typeCode) {
        return typeCode != null && REQUEST_TEMPLATES.containsKey(typeCode);
    }

    /**
     * Languages a request's document can really be written in. French always works (template or
     * built-in model); English only with an active English template for the country — without one
     * the generator falls back to French, so it must not be offered.
     */
    @Transactional(readOnly = true)
    public List<String> requestLanguages(String typeCode, Long paysId) {
        if (!canGenerate(typeCode)) return List.of();
        return documentTemplateService.hasActive(REQUEST_TEMPLATES.get(typeCode), paysId, "en")
                ? List.of("fr", "en") : List.of("fr");
    }

    public GeneratedDocumentResponse generateForRequest(String typeCode, Long employeeProfileId, Long requestId,
                                                        Long generatedBy, String lang) {
        return save(requestId, render(typeCode, employeeProfileId, lang), generatedBy);
    }

    /** The PDF as it would be generated — nothing is saved (its reference and code are not final). */
    @Transactional(readOnly = true)
    public byte[] previewForRequest(String typeCode, Long employeeProfileId, String lang) {
        return render(typeCode, employeeProfileId, lang).bytes();
    }

    /** A PDF supplied by HR for a request, filed like a generated one (no verification code). */
    public GeneratedDocumentResponse saveUploadedForRequest(String typeCode, Long employeeProfileId, Long requestId,
                                                            Long uploadedBy, byte[] pdf) {
        EmployeeDataDto emp = loadEmployeeData(employeeProfileId);
        String location = canGenerate(typeCode)
                ? documentTemplateService.getSharepointLocation(REQUEST_TEMPLATES.get(typeCode), emp.getPaysId()).orElse(null)
                : null;
        // The type code is typed by an administrator and becomes a folder name.
        String docType = typeCode.replaceAll("[^A-Za-z0-9_-]", "_");
        return saveGeneratedDocument(requestId, docType, pdf, null, uploadedBy, emp.getFullName(), location, emp.getPaysId());
    }

    private Rendered render(String typeCode, Long profileId, String lang) {
        return switch (typeCode) {
            case "ATTESTATION_TRAVAIL"               -> renderAttestationTravail(profileId, lang);
            case "ATTESTATION_SALAIRE"               -> renderAttestationSalaire(profileId, lang);
            case "ATTESTATION_NON_BENEFICE_PRET"     -> renderAttestationNonBeneficePret(profileId, lang);
            case "ATTESTATION_TITULARISATION"        -> renderAttestationTitularisation(profileId, lang);
            case "ATTESTATION_DOMICILIATION_SALAIRE" -> renderAttestationDomiciliationSalaire(profileId, lang);
            default -> throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Ce document n'est pas généré par l'application : joignez le PDF.");
        };
    }

    public GeneratedDocumentResponse generateLettreInvitationPdf(Long employeeProfileId,
                                                                   Long requestId,
                                                                   Long generatedBy,
                                                                   Map<String, Object> extra) {
        return generateLettreInvitationPdf(employeeProfileId, requestId, generatedBy, extra, "fr");
    }

    public GeneratedDocumentResponse generateLettreInvitationPdf(Long employeeProfileId,
                                                                   Long requestId,
                                                                   Long generatedBy,
                                                                   Map<String, Object> extra,
                                                                   String lang) {
        EmployeeDataDto emp     = loadEmployeeData(employeeProfileId);
        String          docRef  = generateDocumentRef("RH-LTR-INV", emp.getPaysId());
        String          verCode = generateVerificationCode();
        String sharepointLocation = documentTemplateService
                .getSharepointLocation("Lettre d'Invitation ARX France", emp.getPaysId()).orElse(null);

        Map<String, String> extraCtx = new HashMap<>();
        extraCtx.put("document.ref",              docRef);
        extraCtx.put("document.verificationCode", verCode);
        extraCtx.put("employee.passportNumber",   str(extra, "passportNumber"));
        extraCtx.put("employee.birthDate",        str(extra, "birthDate"));
        extraCtx.put("employee.birthCity",        str(extra, "birthCity"));
        extraCtx.put("sender.name",               str(extra, "senderName"));
        extraCtx.put("sender.title",              str(extra, "senderTitle"));
        extraCtx.put("sender.address",            str(extra, "senderAddress"));
        extraCtx.put("sender.city",               str(extra, "senderCity"));
        extraCtx.put("trip.startDate",            str(extra, "tripStartDate"));
        extraCtx.put("trip.endDate",              str(extra, "tripEndDate"));
        extraCtx.put("trip.hotel",                str(extra, "hotel"));

        Optional<byte[]> dbPdf = documentTemplateService.renderByName(
            "Lettre d'Invitation ARX France", emp.getPaysId(), employeeProfileId, lang, extraCtx);
        if (dbPdf.isPresent()) {
            return saveGeneratedDocument(requestId, "LETTRE_INVITATION_ARX_FRANCE",
                    dbPdf.get(), verCode, generatedBy, emp.getFullName(), sharepointLocation, emp.getPaysId());
        }

        // Fallback: Handlebars flat-key template via pdf-service
        Map<String, Object> data = new HashMap<>();
        data.put("civilite",      deriveCivilite(emp.getGender()));
        data.put("fullName",      emp.getFullName());
        data.put("profession",    emp.getGrade() != null ? emp.getGrade() : emp.getDiscipline());
        data.put("city",          deriveCity(emp.getIsoCode(), emp.getPaysLabel()));
        data.put("date",          formatDateFr(LocalDate.now()));
        data.put("documentRef",   docRef);
        data.put("passportNumber", str(extra, "passportNumber"));
        data.put("birthDate",     str(extra, "birthDate"));
        data.put("birthCity",     str(extra, "birthCity"));
        data.put("senderName",    str(extra, "senderName"));
        data.put("senderTitle",   str(extra, "senderTitle"));
        data.put("senderAddress", str(extra, "senderAddress"));
        data.put("senderCity",    str(extra, "senderCity"));
        data.put("tripStartDate", str(extra, "tripStartDate"));
        data.put("tripEndDate",   str(extra, "tripEndDate"));
        data.put("hotel",         str(extra, "hotel"));

        byte[] bytes = pdfClient.generatePdf("lettre-invitation-arx-france", data);
        return saveGeneratedDocument(requestId, "LETTRE_INVITATION_ARX_FRANCE",
                bytes, verCode, generatedBy, emp.getFullName(), sharepointLocation, emp.getPaysId());
    }

    public GeneratedDocumentResponse generateAttestationDomiciliationSalairePdf(Long employeeProfileId, Long requestId,
                                                          Long generatedBy, String lang) {
        return save(requestId, renderAttestationDomiciliationSalaire(employeeProfileId, lang), generatedBy);
    }

    private Rendered renderAttestationDomiciliationSalaire(Long employeeProfileId, String lang) {
        EmployeeDataDto emp = loadEmployeeData(employeeProfileId);

        if (emp.getBankName() == null || emp.getRib() == null) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Les coordonnees bancaires de " + emp.getFullName() +
                    " ne sont pas renseignees. Veuillez les completer dans son profil.");
        }

        String docRef  = generateDocumentRef("RH-ATT-DOM", emp.getPaysId());
        String verCode = generateVerificationCode();
        String sharepointLocation = documentTemplateService
                .getSharepointLocation("Attestation de Domiciliation de Salaire", emp.getPaysId()).orElse(null);

        Optional<byte[]> dbPdf = documentTemplateService.renderByName(
            "Attestation de Domiciliation de Salaire", emp.getPaysId(), employeeProfileId, lang,
            Map.of("document.ref", docRef, "document.verificationCode", verCode));
        if (dbPdf.isPresent()) {
            return new Rendered("ATTESTATION_DOMICILIATION_SALAIRE", dbPdf.get(), verCode,
                    emp.getFullName(), sharepointLocation, emp.getPaysId());
        }

        DgParametersDto     dg   = loadDgParameters(emp.getPaysId());
        Map<String, Object> data = buildCommonData(emp, dg, docRef, verCode);
        data.put("jobTitle", emp.getGrade() != null ? emp.getGrade() : emp.getDiscipline());
        data.put("hireDate", formatDateFr(emp.getHireDate()));
        data.put("bankName", emp.getBankName());
        data.put("rib",      emp.getRib());
        data.put("iban",     emp.getIban() != null ? emp.getIban() : "--");

        byte[] bytes = pdfClient.generatePdf("attestation-domiciliation-salaire", data);
        return new Rendered("ATTESTATION_DOMICILIATION_SALAIRE", bytes, verCode,
                emp.getFullName(), sharepointLocation, emp.getPaysId());
    }

    // -------------------------------------------------------------------------
    // Offboarding documents
    //
    // Stages 4, 5 and 6 first shipped against DocumentGenerationService, which renders plain
    // text through PDFBox — no letterhead, no logo, no verification footer, while every other
    // document the company hands out goes through the branded Handlebars templates here.
    // These three methods put them on the same pipeline.
    //
    // All of them are REQUIRES_NEW, like generateDechargePdf above: the offboarding service
    // calls them inside its own transaction and falls back to the plain-text renderer when
    // pdf-service is down. Without a separate transaction, the exception that triggers that
    // fallback would mark the caller's transaction rollback-only and its commit would fail.
    // -------------------------------------------------------------------------

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public GeneratedDocumentResponse generateDechargeRestitutionPdf(
            Long employeeProfileId,
            com.daf360.rh.dto.pdf.OffboardingPdfData.DischargeData input,
            Long generatedBy) {

        EmployeeDataDto emp     = loadEmployeeData(employeeProfileId);
        String          docRef  = generateDocumentRef("RH-DEC-RES", emp.getPaysId());
        String          verCode = generateVerificationCode();

        DgParametersDto     dg   = loadDgParameters(emp.getPaysId());
        Map<String, Object> data = buildCommonData(emp, dg, docRef, verCode);
        data.put("jobTitle",       emp.getGrade() != null ? emp.getGrade() : emp.getDiscipline());
        data.put("lastWorkingDay", formatDateFr(input.lastWorkingDay()));
        data.put("itAgentName",    input.itAgentName() != null ? input.itAgentName() : "");

        // Two lists rather than one: an item that was never returned is acknowledged in its own
        // section, which is the part of the document a signature actually commits to.
        List<Map<String, Object>> returned = new java.util.ArrayList<>();
        List<Map<String, Object>> written  = new java.util.ArrayList<>();
        for (var a : input.assets()) {
            Map<String, Object> row = new HashMap<>();
            row.put("label",        a.label());
            row.put("serialNumber", a.serialNumber() != null ? a.serialNumber().trim() : "");
            row.put("returnedDate", a.returnedDate() != null ? formatDateFr(a.returnedDate()) : "");
            row.put("condition",    a.condition() != null ? a.condition() : "");
            row.put("notes",        a.notes() != null ? a.notes() : "");
            (a.writtenOff() ? written : returned).add(row);
        }
        data.put("assets",     returned);
        data.put("writtenOff", written);

        byte[] bytes = pdfClient.generatePdf("decharge-restitution", data);
        return saveGeneratedDocument(null, "OFFBOARDING_DISCHARGE", bytes, verCode,
                generatedBy, emp.getFullName());
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public GeneratedDocumentResponse generateAttestationFinContratPdf(
            Long employeeProfileId,
            com.daf360.rh.dto.pdf.OffboardingPdfData.EndOfContractData input,
            Long generatedBy) {

        EmployeeDataDto emp     = loadEmployeeData(employeeProfileId);
        String          docRef  = generateDocumentRef("RH-ATT-FIN", emp.getPaysId());
        String          verCode = generateVerificationCode();

        DgParametersDto     dg   = loadDgParameters(emp.getPaysId());
        Map<String, Object> data = buildCommonData(emp, dg, docRef, verCode);
        data.put("jobTitle",          emp.getGrade() != null ? emp.getGrade() : emp.getDiscipline());
        data.put("contractDuration",  deriveContractDuration(emp.getContractType()));
        data.put("hireDate",          formatDateFr(emp.getHireDate()));
        data.put("endDate",           formatDateFr(input.endDate()));
        data.put("departureReason",   departureReasonFr(input.departureReason()));
        data.put("noticePeriodLabel", input.noticePeriodLabel() != null ? input.noticePeriodLabel() : "");
        data.put("noticeWorked",      !Boolean.FALSE.equals(input.noticeWorked()));

        byte[] bytes = pdfClient.generatePdf("attestation-fin-contrat", data);
        return saveGeneratedDocument(null, "OFFBOARDING_END_OF_CONTRACT", bytes, verCode,
                generatedBy, emp.getFullName());
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public GeneratedDocumentResponse generateRecuSoldeToutComptePdf(
            Long employeeProfileId,
            com.daf360.rh.dto.pdf.OffboardingPdfData.SettlementReceiptData input,
            Long generatedBy) {

        EmployeeDataDto emp     = loadEmployeeData(employeeProfileId);
        String          docRef  = generateDocumentRef("RH-STC", emp.getPaysId());
        String          verCode = generateVerificationCode();

        DgParametersDto     dg   = loadDgParameters(emp.getPaysId());
        Map<String, Object> data = buildCommonData(emp, dg, docRef, verCode);
        data.put("jobTitle",        emp.getGrade() != null ? emp.getGrade() : emp.getDiscipline());
        data.put("hireDate",        formatDateFr(emp.getHireDate()));
        data.put("lastWorkingDay",  formatDateFr(input.lastWorkingDay()));
        // Word 05: « du [début] au [fin] », « contrat à durée [indéterminée / déterminée] ».
        data.put("startDate",       formatDateFr(emp.getHireDate()));
        data.put("endDate",         formatDateFr(input.lastWorkingDay()));
        data.put("contractDurationLabel", HrDocumentWording.contractDurationLabel(emp.getContractType(), false));
        data.put("departureReason", departureReasonFr(input.departureReason()));
        data.put("paymentMode",     input.paymentMode() != null ? input.paymentMode() : "");
        data.put("executionDate",   input.executionDate() != null ? formatDateFr(input.executionDate()) : "");
        data.put("currency",        deriveCurrency(emp.getIsoCode()));

        // Amounts stay numeric: the template's formatMillimes helper renders them at the 3
        // decimals the DECIMAL(12,3) column carries, so no rounding happens on the way out.
        List<Map<String, Object>> lines = new java.util.ArrayList<>();
        for (var l : input.lines()) {
            Map<String, Object> row = new HashMap<>();
            row.put("label",  l.label());
            row.put("amount", l.amount() != null ? l.amount() : BigDecimal.ZERO);
            row.put("note",   l.note() != null ? l.note() : "");
            lines.add(row);
        }
        BigDecimal total = input.total() != null ? input.total() : BigDecimal.ZERO;
        data.put("lines",        lines);
        data.put("total",        total);
        data.put("totalInWords", amountInWords(total, emp.getIsoCode()));

        byte[] bytes = pdfClient.generatePdf("recu-solde-tout-compte", data);
        return saveGeneratedDocument(null, "OFFBOARDING_SETTLEMENT_RECEIPT", bytes, verCode,
                generatedBy, emp.getFullName());
    }

    /**
     * The certificat de travail of the Kit RH (ARX Word model 06), in its own transaction like the
     * other offboarding documents: the offboarding service falls back to its plain-text renderer
     * when this throws, so a pdf-service failure never blocks the departure file.
     *
     * Signed by the gérant (GERANT_* keys, each one falling back to DG_*), unlike the attestations
     * which the DG_* signatory signs. Before rh V152 this Kit RH line reused the attestation de
     * travail, which attests a current employment and so never stated the end of the contract.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public GeneratedDocumentResponse generateCertificatTravailPdf(
            Long employeeProfileId,
            com.daf360.rh.dto.pdf.OffboardingPdfData.WorkCertificateData input,
            Long generatedBy) {

        EmployeeDataDto emp     = loadEmployeeData(employeeProfileId);
        String          docRef  = generateDocumentRef("RH-CT", emp.getPaysId());
        String          verCode = generateVerificationCode();

        Map<String, String> params = loadSignatoryParams(emp.getPaysId());
        Map<String, Object> data   = buildCommonData(emp, toDgParameters(params), docRef, verCode);
        HrDocumentWording.Signatory gerant = HrDocumentWording.gerantSignatory(params);
        data.put("gerantName",    gerant.name());
        data.put("gerantCin",     gerant.cin());
        data.put("gerantCinCity", gerant.cinCity());
        data.put("gerantCinDate", gerant.cinDate());
        data.put("gerantTitle",   gerant.title());

        String jobTitle = emp.getGrade() != null && !emp.getGrade().isBlank() ? emp.getGrade() : emp.getDiscipline();
        data.put("jobTitle",              jobTitle);
        data.put("dePosition",            HrDocumentWording.dePosition(jobTitle));
        data.put("startDate",             formatDateFr(emp.getHireDate()));
        data.put("endDate",               formatDateFr(input.endDate()));
        data.put("contractDurationLabel", HrDocumentWording.contractDurationLabel(emp.getContractType(), false));
        data.put("departureReason",       departureReasonFr(input.departureReason()));

        byte[] bytes = pdfClient.generatePdf("certificat-travail", data);
        return saveGeneratedDocument(null, "OFFBOARDING_WORK_CERTIFICATE", bytes, verCode,
                generatedBy, emp.getFullName());
    }

    /**
     * « Compte rendu d'entretien » of one PV (ARX Word model 03). Generated on demand and not
     * archived: generated_documents hangs off an employee, and a candidate is not one yet.
     * Signed off by the DG_* signatory of the candidate's country.
     */
    public byte[] generateInterviewReportPdf(com.daf360.rh.dto.interview.InterviewReportPdfSource source) {
        DgParametersDto dg = loadDgParameters(source.paysId());
        String name  = dg.getDgName()  == null || dg.getDgName().isBlank()  ? "________" : dg.getDgName();
        String title = dg.getDgTitle() == null || dg.getDgTitle().isBlank() ? "________" : dg.getDgTitle();
        // The country's « Maquettes documents » template (category ENTRETIEN) when the admin kept
        // one active, else pdf-service's built-in model.
        return documentTemplateService
                .renderInterviewReport(source.paysId(), InterviewReportPdfFormatter.toTemplateVars(source, name, title))
                .orElseGet(() -> pdfClient.generatePdf("compte-rendu-entretien",
                        InterviewReportPdfFormatter.toData(source, name, title)));
    }

    /** Departure codes are stored raw on the instance; the French labels live in the UI only. */
    private String departureReasonFr(String code) {
        if (code == null || code.isBlank()) return "";
        return switch (code.toUpperCase()) {
            case "RESIGNATION"  -> "démission";
            case "FIN_CONTRAT"  -> "fin de contrat";
            case "LICENCIEMENT" -> "licenciement";
            case "RETRAITE"     -> "départ à la retraite";
            case "FIN_STAGE"    -> "fin de stage";
            case "FIN_MISSION"  -> "fin de mission";
            case "AUTRE"        -> "autre";
            default             -> code;
        };
    }

    /**
     * "mille deux cents dinars tunisiens et 450 millimes" — the amount spelled out, as a receipt for
     * solde de tout compte is expected to carry. NumberToWordsFr only handles the integer part,
     * so the fraction is appended in figures, which is how the millimes are normally written.
     */
    private String amountInWords(BigDecimal amount, String iso) {
        if (amount == null) return "";
        String words = NumberToWordsFr.convert(amount.abs());
        int fraction = amount.abs().remainder(BigDecimal.ONE)
                .movePointRight(3).setScale(0, java.math.RoundingMode.HALF_UP).intValue();
        // « dinars tunisiens », as the Word model 05 writes the amount in words.
        String unit = "EG".equalsIgnoreCase(String.valueOf(iso)) ? "livres égyptiennes" : "dinars tunisiens";
        StringBuilder sb = new StringBuilder();
        if (amount.signum() < 0) sb.append("moins ");
        sb.append(words).append(" ").append(unit);
        if (fraction > 0) sb.append(" et ").append(fraction).append(" millimes");
        return sb.toString();
    }

    private String deriveCurrency(String iso) {
        if (iso == null) return "TND";
        return switch (iso.toUpperCase()) {
            case "TN" -> "TND";
            case "EG" -> "EGP";
            default   -> "TND";
        };
    }

    @Transactional(readOnly = true)
    public List<GeneratedDocumentResponse> listByProfile(Long employeeProfileId) {
        // employee_requests keys on employee_profile_id, so the profile is compared directly.
        // The previous version hopped through employee_requests.user_id — a column that table
        // does not have (see EmployeeRequest) — so every call died on "Invalid column name
        // 'user_id'" and the profile's documents tab was a permanent 500.
        String sql =
                "SELECT gd.* FROM generated_documents gd " +
                "WHERE gd.employee_request_id IN (" +
                "  SELECT id FROM employee_requests WHERE employee_profile_id = ?" +
                ") ORDER BY gd.generated_at DESC";
        return jdbc.query(sql, (rs, rowNum) -> mapDoc(rs), employeeProfileId);
    }

    @Transactional(readOnly = true)
    public Optional<GeneratedDocumentResponse> findByRequest(Long requestId) {
        List<GeneratedDocumentResponse> rows = jdbc.query(
                "SELECT * FROM generated_documents WHERE employee_request_id = ? ORDER BY generated_at DESC, id DESC",
                (rs, rowNum) -> mapDoc(rs),
                requestId);
        return rows.stream().findFirst();
    }

    /** The request a document belongs to; null when it has none or does not exist. */
    @Transactional(readOnly = true)
    public Long requestOf(Long documentId) {
        return jdbc.query("SELECT employee_request_id FROM generated_documents WHERE id = ?",
                (rs, i) -> rs.getObject(1) == null ? null : rs.getLong(1), documentId)
                .stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    @Transactional(readOnly = true)
    public byte[] downloadDocument(Long documentId) {
        String fileUrl = jdbc.queryForList(
                "SELECT file_url FROM generated_documents WHERE id = ?", documentId)
                .stream().findFirst()
                .map(r -> (String) r.get("file_url"))
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Document introuvable: " + documentId));

        try {
            return Files.readAllBytes(Path.of(fileUrl));
        } catch (java.io.IOException e) {
            log.error("Cannot read PDF file {}: {}", fileUrl, e.getMessage());
            throw new PdfGenerationException("Impossible de lire le fichier PDF: " + fileUrl, e);
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private EmployeeDataDto loadEmployeeData(Long empProfileId) {
        try {
            return jdbc.queryForObject(EMPLOYEE_SQL, (rs, rn) -> EmployeeDataDto.builder()
                    .employeeProfileId(rs.getLong("ep_id"))
                    .userId(rs.getLong("user_id"))
                    .paysId(rs.getLong("pays_id"))
                    .candidateId(rs.getObject("candidate_id") != null ? rs.getLong("candidate_id") : null)
                    .fullName(rs.getString("fullName"))
                    .firstName(rs.getString("first_name"))
                    .lastName(rs.getString("last_name"))
                    .ms365Email(rs.getString("ms365_email"))
                    .isoCode(rs.getString("iso_code"))
                    .paysLabel(rs.getString("pays_label"))
                    .gender(rs.getString("gender"))
                    .nationalId(rs.getString("national_id"))
                    .cinCity(rs.getString("cin_city"))
                    .cinDate(rs.getString("cin_date"))
                    .grade(rs.getString("grade"))
                    .discipline(rs.getString("discipline"))
                    .contractType(rs.getString("contract_type"))
                    .hireDate(toLocalDate(rs.getObject("hire_date")))
                    .probationEndDate(toLocalDate(rs.getObject("probation_end_date")))
                    .contractEndDate(toLocalDate(rs.getObject("contract_end_date")))
                    .dateOfBirth(toLocalDate(rs.getObject("date_of_birth")))
                    .nationality(rs.getString("nationality"))
                    .personalAddress(rs.getString("personal_address"))
                    .bankName(rs.getString("bank_name"))
                    .rib(rs.getString("rib"))
                    .iban(rs.getString("iban"))
                    .build(),
                    empProfileId);
        } catch (Exception e) {
            log.error("Employee profile {} not found: {}", empProfileId, e.getMessage());
            throw new AppException(ErrorCode.EMPLOYEE_NOT_FOUND);
        }
    }

    private DgParametersDto loadDgParameters(Long paysId) {
        return toDgParameters(loadSignatoryParams(paysId));
    }

    /** The DG_* and GERANT_* keys of this country, raw (a key created empty stays ""). */
    private Map<String, String> loadSignatoryParams(Long paysId) {
        Map<String, String> params = new HashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList(DG_SQL, paysId);
        for (Map<String, Object> row : rows) {
            params.put((String) row.get("cle"), (String) row.get("valeur"));
        }
        return params;
    }

    private DgParametersDto toDgParameters(Map<String, String> params) {
        return DgParametersDto.builder()
                .dgName(params.getOrDefault("DG_NAME",     "________"))
                .dgCin(params.getOrDefault("DG_CIN",       "________"))
                .dgCinCity(params.getOrDefault("DG_CIN_CITY", "________"))
                .dgCinDate(params.getOrDefault("DG_CIN_DATE", "________"))
                .dgTitle(params.getOrDefault("DG_TITLE",   "________"))
                .build();
    }

    private Map<String, Object> buildCommonData(EmployeeDataDto emp, DgParametersDto dg,
                                                 String docRef, String verCode) {
        Map<String, Object> data = new HashMap<>();
        data.put("dgName",           dg.getDgName());
        data.put("dgCin",            dg.getDgCin());
        data.put("dgCinCity",        dg.getDgCinCity());
        data.put("dgCinDate",        dg.getDgCinDate());
        data.put("dgTitle",          dg.getDgTitle());
        data.put("civilite",         deriveCivilite(emp.getGender()));
        data.put("civiliteLongue",   HrDocumentWording.civiliteLongue(emp.getGender(), false));
        data.put("fullName",         emp.getFullName());
        // Word models (rh V152). No place of birth exists in the profile: left blank to fill by hand.
        data.put("nationality",      emp.getNationality() != null && !emp.getNationality().isBlank() ? emp.getNationality() : "________");
        data.put("address",          emp.getPersonalAddress() != null && !emp.getPersonalAddress().isBlank() ? emp.getPersonalAddress().trim() : "________");
        data.put("birthDate",        formatDateFr(emp.getDateOfBirth()));
        data.put("birthCity",        "________");
        data.put("nationalId",       emp.getNationalId() != null ? emp.getNationalId() : "________");
        data.put("cinCity",          emp.getCinCity()   != null ? emp.getCinCity()    : "________");
        data.put("cinDate",          emp.getCinDate()   != null ? emp.getCinDate()    : "________");
        data.put("city",             deriveCity(emp.getIsoCode(), emp.getPaysLabel()));
        data.put("date",             formatDateFr(LocalDate.now()));
        data.put("documentRef",      docRef);
        data.put("verificationCode", verCode);
        data.put("entityAddress",    "");
        return data;
    }

    /** Overload conservé pour les generateurs qui n'ont pas (encore) de maquette SharePoint
     * associee (offboarding, decharge candidat) — pas d'upload, comportement inchange. */
    private GeneratedDocumentResponse saveGeneratedDocument(Long requestId,
                                                             String docType,
                                                             byte[] pdfBytes,
                                                             String verCode,
                                                             Long generatedBy,
                                                             String employeeName) {
        return saveGeneratedDocument(requestId, docType, pdfBytes, verCode, generatedBy, employeeName,
                null, null);
    }

    /**
     * Enregistre le PDF sur disque (chemin faisant foi, jamais impacte par ce qui suit) puis,
     * si une maquette SharePoint est configuree pour ce document, tente en plus un depot sur
     * SharePoint via GraphSharePointService — best-effort, jamais bloquant : un echec (ou une
     * ambiguite de nom, cf. EmployeeFolderResolver.isAmbiguous) laisse simplement sharepointUrl a null,
     * la copie locale reste la source de verite.
     *
     * Le nom de dossier employe est employeeName (= Users.fullName) tel quel, PAS reconstruit a
     * partir d'un prenom/nom separes : candidates.first_name/last_name n'est renseigne que pour
     * ~5% des employes reels (les autres n'ont pas de candidate_id), et Users.first_name/last_name
     * est vide a 100% en pratique — fullName est la seule source fiable, et elle correspond deja
     * a la convention de nommage reelle des dossiers SharePoint ("Prenom NOM") pour l'immense
     * majorite des employes (verifie manuellement contre les 133 dossiers reels de Tunisie).
     */
    private GeneratedDocumentResponse saveGeneratedDocument(Long requestId,
                                                             String docType,
                                                             byte[] pdfBytes,
                                                             String verCode,
                                                             Long generatedBy,
                                                             String employeeName,
                                                             String sharepointLocation,
                                                             Long paysId) {
        String dir = appProperties.getStoragePath() + "/hr/documents/" + docType.toLowerCase();
        try {
            Files.createDirectories(Path.of(dir));
        } catch (java.io.IOException e) {
            throw new PdfGenerationException("Cannot create storage directory: " + dir, e);
        }

        String fileName = docType + "-" + System.currentTimeMillis() + ".pdf";
        String filePath = dir + "/" + fileName;
        try {
            Files.write(Path.of(filePath), pdfBytes);
        } catch (java.io.IOException e) {
            throw new PdfGenerationException("Cannot write PDF file: " + filePath, e);
        }

        String sharepointUrl = null;
        String employeeFolder = employeeFolderResolver.normalize(employeeName);
        if (sharepointLocation != null && !sharepointLocation.isBlank() && employeeFolder != null) {
            if (employeeFolderResolver.isAmbiguous(employeeFolder, paysId)) {
                log.warn("Plusieurs employes partagent le nom de dossier SharePoint '{}' — depot SharePoint " +
                        "ignore par securite pour {} (copie locale conservee)", employeeFolder, fileName);
            } else {
                sharepointUrl = graphSharePointService
                        .uploadDocument(sharepointLocation, employeeFolder, fileName, pdfBytes)
                        .orElse(null);
            }
        }

        OffsetDateTime now = OffsetDateTime.now();

        // INSERT and return generated id. OUTPUT ... INTO a table variable, not a bare OUTPUT:
        // generated_documents carries the audit trigger (trg_audit_generated_documents) and SQL
        // Server refuses a bare OUTPUT clause on a table with an enabled trigger (Msg 334).
        Long newId = jdbc.queryForObject(
                "SET NOCOUNT ON; DECLARE @ids TABLE (id BIGINT); " +
                "INSERT INTO generated_documents " +
                "(employee_request_id, document_type, file_url, verification_code, generated_at, generated_by, sharepoint_url) " +
                "OUTPUT INSERTED.id INTO @ids " +
                "VALUES (?, ?, ?, ?, ?, ?, ?); " +
                "SELECT id FROM @ids;",
                Long.class,
                requestId, docType, filePath, verCode, now, generatedBy, sharepointUrl);

        String downloadUrl = "/api/hr/documents/download/" + newId;

        return GeneratedDocumentResponse.builder()
                .id(newId)
                .employeeRequestId(requestId)
                .documentType(docType)
                .fileUrl(filePath)
                .verificationCode(verCode)
                .generatedAt(now)
                .generatedBy(generatedBy)
                .downloadUrl(downloadUrl)
                .sharepointUrl(sharepointUrl)
                .build();
    }

    private String generateDocumentRef(String prefix, Long paysId) {
        int year = Year.now().getValue();
        Integer maxSeq = jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_documents " +
                "WHERE document_type LIKE ? AND YEAR(generated_at) = ?",
                Integer.class, prefix + "%", year);
        int seq = (maxSeq != null ? maxSeq : 0);
        return prefix + "-" + year + "-" + String.format("%03d", seq + 1);
    }

    private String generateVerificationCode() {
        return UUID.randomUUID().toString().replace("-", "").toUpperCase().substring(0, 8);
    }

    private String deriveCivilite(String gender) {
        return "FEMALE".equalsIgnoreCase(gender) ? "Mme" : "M.";
    }

    private String deriveContractDuration(String ct) {
        if (ct == null) return "indeterminee";
        return switch (ct.toUpperCase()) {
            case "PERMANENT", "CDI"   -> "indeterminee (titulaire)";
            case "FIXED_TERM", "CDD", "CIVP", "DETACHEMENT"  -> "determinee";
            case "INTERN", "STAGE"      -> "stage";
            default            -> "indeterminee";
        };
    }

    private String deriveCity(String iso, String label) {
        if (iso == null) return label != null ? label : "________";
        return switch (iso.toUpperCase()) {
            case "TN" -> "Tunis";
            case "EG" -> "Le Caire";
            default   -> label != null ? label : "________";
        };
    }

    private static final String[] MOIS_FR = {
        "janvier", "fevrier", "mars", "avril", "mai", "juin",
        "juillet", "aout", "septembre", "octobre", "novembre", "decembre"
    };

    private String formatDateFr(LocalDate d) {
        if (d == null) return "________";
        return d.getDayOfMonth() + " " + MOIS_FR[d.getMonthValue() - 1] + " " + d.getYear();
    }

    private String formatMoisAnFr(LocalDate d) {
        if (d == null) return "________";
        return MOIS_FR[d.getMonthValue() - 1] + " " + d.getYear();
    }

    private String formatAmount(BigDecimal v) {
        if (v == null) return "0";
        // Format with space as thousands separator and comma as decimal separator
        long whole    = v.longValue();
        String wholeStr = String.format("%,d", whole).replace(',', ' ');
        int cents = v.remainder(BigDecimal.ONE).multiply(BigDecimal.valueOf(100)).intValue();
        if (cents == 0) return wholeStr;
        return wholeStr + "," + String.format("%02d", cents);
    }

    private Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number) return ((Number) v).longValue();
        return Long.parseLong(v.toString());
    }

    private String str(Map<String, Object> map, String key) {
        if (map == null) return "________";
        Object v = map.get(key);
        return v != null && !v.toString().isBlank() ? v.toString() : "________";
    }

    private LocalDate toLocalDate(Object v) {
        if (v == null) return null;
        if (v instanceof LocalDate) return (LocalDate) v;
        if (v instanceof java.sql.Date) return ((java.sql.Date) v).toLocalDate();
        return LocalDate.parse(v.toString());
    }

    private GeneratedDocumentResponse mapDoc(ResultSet rs) throws SQLException {
        return GeneratedDocumentResponse.builder()
                .id(rs.getLong("id"))
                .employeeRequestId(rs.getObject("employee_request_id") != null
                        ? rs.getLong("employee_request_id") : null)
                .documentType(rs.getString("document_type"))
                .fileUrl(rs.getString("file_url"))
                .verificationCode(rs.getString("verification_code"))
                .generatedAt(rs.getObject("generated_at", OffsetDateTime.class))
                .generatedBy(rs.getObject("generated_by") != null ? rs.getLong("generated_by") : null)
                // Relative to the HR API (rh-service), NOT the Node pdf-service.
                // The frontend prepends its hrApiUrl. (Was wrongly using
                // getPdfServiceUrl(), which pointed downloads at the PDF generator.)
                .downloadUrl("/api/hr/documents/download/" + rs.getLong("id"))
                .build();
    }
}
