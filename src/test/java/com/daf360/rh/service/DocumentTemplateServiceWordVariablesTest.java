package com.daf360.rh.service;

import com.daf360.rh.domain.DocumentTemplate;
import com.daf360.rh.repository.DocumentTemplateRepository;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.pdf.PdfClientService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The variables the ARX Word models need (rh V152 templates): nationality, address, birth date,
 * net annual salary in words, contract-duration label, « de / d’ » elision, long civility, and
 * the gérant signatory with its DG fallback.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DocumentTemplateServiceWordVariablesTest {

    private static final String VARS =
        "nat={{employee.nationality}}|addr={{employee.address}}|birth={{employee.birthDate}}"
        + "|birthCity={{employee.birthCity}}|netWords={{employee.salaireNetAnnuelEnLettres}}"
        + "|dur={{employee.contractDurationLabel}}|de={{employee.dePosition}}"
        + "|civ={{employee.civiliteLongue}}|gName={{company.gerantName}}|gCin={{company.gerantCin}}"
        + "|gCity={{company.gerantCinCity}}|gDate={{company.gerantCinDate}}|gTitle={{company.gerantTitle}}";

    @Mock DocumentTemplateRepository repo;
    @Mock PdfClientService pdfClient;
    @Mock JdbcTemplate jdbc;
    @Mock TenantService tenantService;

    DocumentTemplateService service;

    @BeforeEach
    void setUp() {
        service = new DocumentTemplateService(repo, pdfClient, jdbc, new ObjectMapper(), tenantService);
        DocumentTemplate tmpl = DocumentTemplate.builder()
            .id(7L).paysId(179L).name("Attestation de Travail").lang("fr").htmlContent(VARS).build();
        when(repo.findFirstByPaysIdAndNameAndLangAndIsActiveTrue(179L, "Attestation de Travail", "fr"))
            .thenReturn(Optional.of(tmpl));
        when(repo.findById(7L)).thenReturn(Optional.of(tmpl));
        when(tenantService.allows(any())).thenReturn(true);
        when(pdfClient.generatePdfFromHtml(anyString(), anyString())).thenReturn(new byte[] {1});
    }

    private String renderedHtml() {
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(pdfClient).generatePdfFromHtml(html.capture(), anyString());
        return html.getValue();
    }

    private Map<String, Object> employeeRow() {
        Map<String, Object> r = new HashMap<>();
        r.put("full_name", "Test Employee");
        r.put("gender", "FEMALE");
        r.put("grade", "Ingénieure structure");
        r.put("discipline", "");
        r.put("iso_code", "TN");
        r.put("pays_label", "Tunisie");
        r.put("contract_type", "CDD");
        r.put("salaire_net_rh", new BigDecimal("1000.000"));
        r.put("hire_date", Date.valueOf(LocalDate.of(2024, 3, 1)));
        r.put("date_of_birth", Date.valueOf(LocalDate.of(1990, 5, 12)));
        r.put("nationality_fr", "Tunisienne");
        r.put("nationality_en", "Tunisian");
        r.put("personal_address", "12 rue Exemple, Tunis");
        return r;
    }

    @Test
    void productionRender_resolvesTheWordModelVariables_fromTheProfile() {
        when(jdbc.queryForList(startsWith("SELECT ep.national_id"), eq(5L))).thenReturn(List.of(employeeRow()));
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(List.of(
            Map.of("cle", "DG_NAME", "valeur", "DG Person"),
            Map.of("cle", "DG_TITLE", "valeur", "Responsable Administrative et Financière"),
            Map.of("cle", "GERANT_NAME", "valeur", "Gerant Person"),
            Map.of("cle", "GERANT_CIN", "valeur", ""),
            Map.of("cle", "DG_CIN", "valeur", "DGCIN")));

        service.renderByName("Attestation de Travail", 179L, 5L, "fr", Map.of());

        String html = renderedHtml();
        assertThat(html).contains("nat=Tunisienne|");
        assertThat(html).contains("addr=12 rue Exemple, Tunis|");
        assertThat(html).contains("birth=12 mai 1990|");
        assertThat(html).contains("birthCity=________|");
        assertThat(html).contains("netWords=douze mille|");
        assertThat(html).contains("dur=déterminée|");
        assertThat(html).contains("de=d’Ingénieure structure|");
        assertThat(html).contains("civ=Madame|");
        assertThat(html).contains("gName=Gerant Person|");
        assertThat(html).contains("gCin=DGCIN|");           // blank GERANT_CIN -> DG_CIN
        assertThat(html).contains("gTitle=Gérant");         // gérant named, no title -> « Gérant »
        assertThat(html).doesNotContain("{{");
    }

    @Test
    void englishRender_usesEnglishLabels() {
        when(jdbc.queryForList(startsWith("SELECT ep.national_id"), eq(5L))).thenReturn(List.of(employeeRow()));
        DocumentTemplate en = DocumentTemplate.builder()
            .id(8L).paysId(179L).name("Attestation de Travail").lang("en").htmlContent(VARS).build();
        when(repo.findFirstByPaysIdAndNameAndLangAndIsActiveTrue(179L, "Attestation de Travail", "en"))
            .thenReturn(Optional.of(en));

        service.renderByName("Attestation de Travail", 179L, 5L, "en", Map.of());

        String html = renderedHtml();
        assertThat(html).contains("nat=Tunisian|");
        assertThat(html).contains("dur=fixed|");
        assertThat(html).contains("civ=Ms|");
        assertThat(html).contains("netWords=twelve thousand|");
    }

    @Test
    void preview_withoutProfile_showsBracketedPlaceholders() {
        service.render(7L, null);

        String html = renderedHtml();
        assertThat(html).contains("nat=[NATIONALITÉ]|");
        assertThat(html).contains("addr=[ADRESSE]|");
        assertThat(html).contains("birth=[DATE DE NAISSANCE]|");
        assertThat(html).contains("birthCity=[LIEU DE NAISSANCE]|");
        assertThat(html).contains("netWords=[SALAIRE NET EN LETTRES]|");
        assertThat(html).contains("dur=[INDÉTERMINÉE / DÉTERMINÉE]|");
        assertThat(html).contains("de=[DE / D’ POSTE]|");
        assertThat(html).contains("civ=[MONSIEUR / MADAME]|");
        assertThat(html).contains("gName=________|");
        assertThat(html).doesNotContain("{{");
    }
}
