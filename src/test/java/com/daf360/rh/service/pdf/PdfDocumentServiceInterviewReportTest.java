package com.daf360.rh.service.pdf;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.dto.interview.InterviewReportPdfSource;
import com.daf360.rh.service.DocumentTemplateService;
import com.daf360.rh.service.sharepoint.EmployeeFolderResolver;
import com.daf360.rh.service.sharepoint.GraphSharePointService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PdfDocumentServiceInterviewReportTest {

    @Mock PdfClientService pdfClient;
    @Mock JdbcTemplate jdbc;
    @Mock AppProperties appProperties;
    @Mock DocumentTemplateService documentTemplateService;
    @Mock GraphSharePointService graphSharePointService;
    @Mock EmployeeFolderResolver employeeFolderResolver;

    PdfDocumentService service;

    @BeforeEach
    void setUp() {
        service = new PdfDocumentService(pdfClient, jdbc, appProperties, documentTemplateService,
            graphSharePointService, employeeFolderResolver);
        when(pdfClient.generatePdf(anyString(), anyMap())).thenReturn(new byte[] {37, 80, 68, 70});
    }

    private static InterviewReportPdfSource src() {
        return new InterviewReportPdfSource(179L, 42L, 1, "Candidat Test", "Poste", null, "Entretien RH",
            List.of("Évaluateur A"), LocalDateTime.of(2026, 12, 10, 9, 30), "Tunis", false,
            "Évaluateur A", "Synthèse", "FAVORABLE", List.of(), null, null, null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void rendersTheInterviewTemplate_withTheDgSignatory() {
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(List.of(
            Map.of("cle", "DG_NAME", "valeur", "DG Person"),
            Map.of("cle", "DG_TITLE", "valeur", "Directrice RH")));

        byte[] pdf = service.generateInterviewReportPdf(src());

        assertThat(pdf).hasSize(4);
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(pdfClient).generatePdf(eq("compte-rendu-entretien"), data.capture());
        assertThat(data.getValue())
            .containsEntry("signatoryName", "DG Person")
            .containsEntry("signatoryTitle", "Directrice RH")
            .containsEntry("documentRef", "ARX-RH-REC-2026-042-1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void activeEntretienTemplate_winsOverTheBuiltInModel() {
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(java.util.List.of());
        when(documentTemplateService.renderInterviewReport(eq(179L), anyMap()))
            .thenReturn(java.util.Optional.of(new byte[] {9, 9}));

        byte[] pdf = service.generateInterviewReportPdf(src());

        assertThat(pdf).containsExactly(9, 9);
        ArgumentCaptor<Map<String, String>> vars = ArgumentCaptor.forClass(Map.class);
        verify(documentTemplateService).renderInterviewReport(eq(179L), vars.capture());
        assertThat(vars.getValue()).containsEntry("interview.reference", "ARX-RH-REC-2026-042-1")
            .containsEntry("company.dgName", "________");
        verify(pdfClient, never()).generatePdf(anyString(), anyMap());
    }

    @Test
    void missingOrBlankSignatory_fallsBackToBlanks() {
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(List.of(
            Map.of("cle", "DG_NAME", "valeur", "")));

        service.generateInterviewReportPdf(src());

        verify(pdfClient).generatePdf(eq("compte-rendu-entretien"),
            argThat(m -> "________".equals(m.get("signatoryName")) && "________".equals(m.get("signatoryTitle"))));
    }
}
