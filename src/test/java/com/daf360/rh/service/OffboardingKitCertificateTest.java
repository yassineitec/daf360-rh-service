package com.daf360.rh.service;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.OffboardingWorkflowInstance;
import com.daf360.rh.dto.requests.GeneratedDocumentResponseDto;
import com.daf360.rh.dto.pdf.GeneratedDocumentResponse;
import com.daf360.rh.dto.pdf.OffboardingPdfData;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.repository.OffboardingSettlementLineRepository;
import com.daf360.rh.service.pdf.PdfDocumentService;
import com.daf360.rh.service.pdf.PdfGenerationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Kit RH « Certificat de travail » line → the new certificat-travail document (Word 06). */
@ExtendWith(MockitoExtension.class)
class OffboardingKitCertificateTest {

    @Mock PdfDocumentService pdfDocumentService;
    @Mock DocumentGenerationService documentGenerationService;
    @Mock EmployeeProfileRepository profileRepo;
    @Mock OffboardingSettlementLineRepository settlementRepo;

    @InjectMocks OffboardingWorkflowService service;

    private OffboardingWorkflowInstance instance() {
        OffboardingWorkflowInstance i = new OffboardingWorkflowInstance();
        i.setId(3L);
        i.setEmployeeProfileId(5L);
        i.setLastWorkingDay(LocalDate.of(2026, 11, 30));
        i.setDepartureReason("RESIGNATION");
        return i;
    }

    @Test
    void workCertificate_isGeneratedAsTheCertificatDeTravail_withTheEndOfContractData() {
        when(pdfDocumentService.generateCertificatTravailPdf(eq(5L), any(), eq(9L)))
            .thenReturn(GeneratedDocumentResponse.builder().fileUrl("/data/ct.pdf")
                .documentType("OFFBOARDING_WORK_CERTIFICATE").build());

        String url = service.renderKitDocument(instance(), "WORK_CERTIFICATE", "fallback", 9L);

        assertThat(url).isEqualTo("/data/ct.pdf");
        verify(pdfDocumentService).generateCertificatTravailPdf(5L,
            new OffboardingPdfData.WorkCertificateData(LocalDate.of(2026, 11, 30), "RESIGNATION"), 9L);
        verify(pdfDocumentService, never()).generateAttestationTravailPdf(any(), any(), any(), any());
        verifyNoInteractions(documentGenerationService);
    }

    @Test
    void workCertificate_fallsBackToThePlainTextRenderer_whenPdfServiceFails() {
        when(pdfDocumentService.generateCertificatTravailPdf(any(), any(), any()))
            .thenThrow(new PdfGenerationException("pdf-service down"));
        EmployeeProfile profile = new EmployeeProfile();
        when(profileRepo.findById(5L)).thenReturn(Optional.of(profile));
        when(settlementRepo.findByWorkflowInstanceIdOrderByOrderIndexAsc(3L)).thenReturn(List.of());
        GeneratedDocumentResponseDto plain = new GeneratedDocumentResponseDto();
        plain.setFileUrl("/data/plain.pdf");
        when(documentGenerationService.generateStandalone(anyString(), eq("OFFBOARDING_WORK_CERTIFICATE"),
            eq("fallback"), eq(profile), anyMap(), eq(9L))).thenReturn(plain);

        String url = service.renderKitDocument(instance(), "WORK_CERTIFICATE", "fallback", 9L);

        assertThat(url).isEqualTo("/data/plain.pdf");
    }
}
