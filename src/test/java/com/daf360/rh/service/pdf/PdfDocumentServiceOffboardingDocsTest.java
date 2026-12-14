package com.daf360.rh.service.pdf;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.dto.pdf.EmployeeDataDto;
import com.daf360.rh.dto.pdf.GeneratedDocumentResponse;
import com.daf360.rh.dto.pdf.OffboardingPdfData;
import com.daf360.rh.service.DocumentTemplateService;
import com.daf360.rh.service.sharepoint.EmployeeFolderResolver;
import com.daf360.rh.service.sharepoint.GraphSharePointService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The two offboarding documents aligned on the ARX Word models 05 (solde) and 06 (certificat). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PdfDocumentServiceOffboardingDocsTest {

    @Mock PdfClientService pdfClient;
    @Mock JdbcTemplate jdbc;
    @Mock AppProperties appProperties;
    @Mock DocumentTemplateService documentTemplateService;
    @Mock GraphSharePointService graphSharePointService;
    @Mock EmployeeFolderResolver employeeFolderResolver;

    @TempDir Path storage;

    PdfDocumentService service;

    @BeforeEach
    void setUp() {
        service = new PdfDocumentService(pdfClient, jdbc, appProperties, documentTemplateService,
            graphSharePointService, employeeFolderResolver);
        when(appProperties.getStoragePath()).thenReturn(storage.toString());

        EmployeeDataDto emp = EmployeeDataDto.builder()
            .employeeProfileId(5L).paysId(179L).fullName("Test Employee").gender("MALE")
            .isoCode("TN").paysLabel("Tunisie").nationalId("ID-TEST").cinCity("Tunis").cinDate("01/01/2015")
            .grade("Ingénieur structure").contractType("PERMANENT")
            .hireDate(LocalDate.of(2022, 9, 1))
            .dateOfBirth(LocalDate.of(1995, 4, 3)).nationality("Tunisienne").personalAddress("1 rue Test, Tunis")
            .build();
        when(jdbc.queryForObject(anyString(), ArgumentMatchers.<RowMapper<EmployeeDataDto>>any(), eq(5L)))
            .thenReturn(emp);
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*)"), eq(Integer.class), any(), any())).thenReturn(0);
        when(jdbc.queryForObject(startsWith("INSERT INTO generated_documents"), eq(Long.class),
            any(), any(), any(), any(), any(), any(), any())).thenReturn(42L);
        when(pdfClient.generatePdf(anyString(), anyMap())).thenReturn(new byte[] {37, 80, 68, 70});
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sentTo(String slug) {
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(pdfClient).generatePdf(eq(slug), data.capture());
        return data.getValue();
    }

    @Test
    void certificatTravail_rendersTheNewTemplate_withTheGerantSignatory_andIsSavedAsWorkCertificate() {
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(List.of(
            Map.of("cle", "DG_NAME", "valeur", "DG Person"),
            Map.of("cle", "DG_TITLE", "valeur", "Responsable Administrative et Financière"),
            Map.of("cle", "GERANT_NAME", "valeur", "Gerant Person"),
            Map.of("cle", "GERANT_CIN", "valeur", "GCIN"),
            Map.of("cle", "GERANT_CIN_CITY", "valeur", "Tunis"),
            Map.of("cle", "GERANT_CIN_DATE", "valeur", "1er janvier 2020"),
            Map.of("cle", "GERANT_TITLE", "valeur", "Gérant")));

        GeneratedDocumentResponse res = service.generateCertificatTravailPdf(5L,
            new OffboardingPdfData.WorkCertificateData(LocalDate.of(2026, 11, 30), "RESIGNATION"), 9L);

        Map<String, Object> d = sentTo("certificat-travail");
        assertThat(d).containsEntry("gerantName", "Gerant Person")
            .containsEntry("gerantCin", "GCIN")
            .containsEntry("gerantCinCity", "Tunis")
            .containsEntry("gerantCinDate", "1er janvier 2020")
            .containsEntry("gerantTitle", "Gérant")
            .containsEntry("civiliteLongue", "Monsieur")
            .containsEntry("fullName", "Test Employee")
            .containsEntry("nationality", "Tunisienne")
            .containsEntry("birthDate", "3 avril 1995")
            .containsEntry("birthCity", "________")
            .containsEntry("address", "1 rue Test, Tunis")
            .containsEntry("nationalId", "ID-TEST")
            .containsEntry("dePosition", "d’Ingénieur structure")
            .containsEntry("startDate", "1 septembre 2022")
            .containsEntry("endDate", "30 novembre 2026")
            .containsEntry("contractDurationLabel", "indéterminée");
        assertThat((String) d.get("documentRef")).startsWith("RH-CT-");
        assertThat(res.getDocumentType()).isEqualTo("OFFBOARDING_WORK_CERTIFICATE");
        assertThat(res.getId()).isEqualTo(42L);
        assertThat(Path.of(res.getFileUrl())).exists();
    }

    @Test
    void certificatTravail_fallsBackToTheDgKeys_whenTheGerantKeysAreEmpty() {
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(List.of(
            Map.of("cle", "DG_NAME", "valeur", "DG Person"),
            Map.of("cle", "DG_CIN", "valeur", "DGCIN"),
            Map.of("cle", "DG_TITLE", "valeur", "Responsable Administrative et Financière"),
            Map.of("cle", "GERANT_NAME", "valeur", ""),
            Map.of("cle", "GERANT_TITLE", "valeur", "")));

        service.generateCertificatTravailPdf(5L,
            new OffboardingPdfData.WorkCertificateData(LocalDate.of(2026, 11, 30), null), 9L);

        Map<String, Object> d = sentTo("certificat-travail");
        assertThat(d).containsEntry("gerantName", "DG Person")
            .containsEntry("gerantCin", "DGCIN")
            .containsEntry("gerantTitle", "Responsable Administrative et Financière");
    }

    @Test
    void recuSolde_carriesTheWordModelFields_andTheTotalInWordsInTunisianDinars() {
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(List.of(
            Map.of("cle", "DG_NAME", "valeur", "DG Person"),
            Map.of("cle", "DG_TITLE", "valeur", "Responsable Administrative et Financière")));

        var input = new OffboardingPdfData.SettlementReceiptData(
            LocalDate.of(2026, 11, 30), "RESIGNATION", "Virement", LocalDate.of(2026, 12, 5),
            List.of(new OffboardingPdfData.SettlementLine("Congés payés non consommés", new BigDecimal("700.000"), null),
                    new OffboardingPdfData.SettlementLine("Salaire de novembre 2026", new BigDecimal("500.500"), null)),
            new BigDecimal("1200.500"));

        GeneratedDocumentResponse res = service.generateRecuSoldeToutComptePdf(5L, input, 9L);

        Map<String, Object> d = sentTo("recu-solde-tout-compte");
        assertThat(d).containsEntry("totalInWords", "mille deux cents dinars tunisiens et 500 millimes")
            .containsEntry("startDate", "1 septembre 2022")
            .containsEntry("endDate", "30 novembre 2026")
            .containsEntry("departureReason", "démission")
            .containsEntry("contractDurationLabel", "indéterminée")
            .containsEntry("nationality", "Tunisienne")
            .containsEntry("birthDate", "3 avril 1995")
            .containsEntry("address", "1 rue Test, Tunis")
            .containsEntry("currency", "TND")
            .containsEntry("dgName", "DG Person");
        assertThat((List<?>) d.get("lines")).hasSize(2);
        assertThat(res.getDocumentType()).isEqualTo("OFFBOARDING_SETTLEMENT_RECEIPT");
    }
}
