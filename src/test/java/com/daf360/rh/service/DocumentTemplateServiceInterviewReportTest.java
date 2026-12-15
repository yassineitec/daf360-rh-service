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

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** « Compte rendu d'entretien » from an admin-editable ENTRETIEN template (Maquettes documents). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DocumentTemplateServiceInterviewReportTest {

    @Mock DocumentTemplateRepository repo;
    @Mock PdfClientService pdfClient;
    @Mock JdbcTemplate jdbc;
    @Mock TenantService tenantService;

    DocumentTemplateService service;

    @BeforeEach
    void setUp() {
        service = new DocumentTemplateService(repo, pdfClient, jdbc, new ObjectMapper(), tenantService);
        when(pdfClient.generatePdfFromHtml(anyString(), anyString())).thenReturn(new byte[] {1});
        when(tenantService.allows(any())).thenReturn(true);
    }

    private String renderedHtml() {
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(pdfClient).generatePdfFromHtml(html.capture(), anyString());
        return html.getValue();
    }

    @Test
    void activeEntretienTemplate_isRenderedWithTheInterviewVariables() {
        DocumentTemplate tmpl = DocumentTemplate.builder().id(9L).paysId(179L).category("ENTRETIEN")
            .name("Compte rendu d'entretien").lang("fr")
            .htmlContent("<table>{{interview.rows}}</table>|{{interview.candidate}}|{{company.dgName}}|{{date.year}}").build();
        when(repo.findFirstByPaysIdAndCategoryAndIsActiveTrueOrderByIdAsc(179L, "ENTRETIEN")).thenReturn(Optional.of(tmpl));

        Optional<byte[]> pdf = service.renderInterviewReport(179L, Map.of(
            "interview.rows", "<tr><td>Q</td></tr>", "interview.candidate", "Candidat Test", "company.dgName", "DG Person"));

        assertThat(pdf).isPresent();
        String html = renderedHtml();
        assertThat(html).startsWith("<table><tr><td>Q</td></tr></table>|Candidat Test|DG Person|");
        assertThat(html).doesNotContain("{{");
    }

    @Test
    void noActiveTemplate_isEmpty_soTheCallerFallsBack() {
        when(repo.findFirstByPaysIdAndCategoryAndIsActiveTrueOrderByIdAsc(179L, "ENTRETIEN")).thenReturn(Optional.empty());
        assertThat(service.renderInterviewReport(179L, Map.of())).isEmpty();
        verifyNoInteractions(pdfClient);
    }

    @Test
    void adminPreview_fillsTheInterviewVariablesWithSamples() {
        DocumentTemplate tmpl = DocumentTemplate.builder().id(9L).paysId(179L).category("ENTRETIEN")
            .name("Compte rendu d'entretien").lang("fr")
            .htmlContent("{{interview.rows}}|{{interview.avis}}|{{interview.globalScore}}").build();
        when(repo.findById(9L)).thenReturn(Optional.of(tmpl));

        service.render(9L, null);

        String html = renderedHtml();
        assertThat(html).contains("<tr><td class=\"c1\">").contains("box on").contains("SCORE GLOBAL");
        assertThat(html).doesNotContain("{{interview.");
    }
}
