package com.daf360.rh.payslip;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.dto.payslip.PayslipBatchResultDto;
import com.daf360.rh.dto.payslip.PayslipPageResultDto;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.service.payslip.PayslipBatchService;
import com.daf360.rh.service.payslip.PayslipOcrService;
import com.daf360.rh.service.sharepoint.EmployeeFolderResolver;
import com.daf360.rh.service.sharepoint.GraphSharePointService;
import com.daf360.rh.service.sharepoint.SharePointLocationService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The two ways of reading a page, in order: the page's own text first, OCR only when that found
 * no matricule — and an OCR read is uploaded only if the employee's name is on the page too.
 */
class PayslipBatchServiceOcrFallbackTest {

    private static final long TN = 179L;

    private final EmployeeProfileRepository repository = mock(EmployeeProfileRepository.class);
    private final EmployeeFolderResolver resolver = mock(EmployeeFolderResolver.class);
    private final SharePointLocationService locations = mock(SharePointLocationService.class);
    private final GraphSharePointService graph = mock(GraphSharePointService.class);
    private final PayslipOcrService ocr = mock(PayslipOcrService.class);
    private final PayslipBatchService service = new PayslipBatchService(repository, resolver, locations, graph, ocr);

    @BeforeEach
    void employee206() {
        EmployeeProfile profile = EmployeeProfile.builder().userId(990001L).paysId(TN).build();
        when(repository.findByPaysIdAndPayrollMatricule(TN, "206")).thenReturn(Optional.of(profile));
        when(resolver.fullNameOf(990001L)).thenReturn("Abir ESSAYEM");
        when(locations.templateFor(any(), any())).thenReturn(Optional.empty()); // no SharePoint in tests
    }

    @Test
    void pageWithText_isReadFromItsText_andOcrIsNeverCalled() throws IOException {
        PayslipPageResultDto page = onlyPage(service.processBatch(textPage("MATRICULE 206"), TN, 2026, 8));

        assertThat(page.getStatus()).isEqualTo(PayslipBatchService.STATUS_SUCCESS);
        assertThat(page.getReadBy()).isEqualTo(PayslipBatchService.READ_BY_TEXT);
        verify(ocr, never()).readPage(any(), anyInt());
    }

    @Test
    void pageWithoutText_fallsBackToOcr_andIsFiledWhenTheNameIsOnThePage() throws IOException {
        when(ocr.readPage(any(), anyInt())).thenReturn(Optional.of("07 Avenue de Paris MATRICULE 206\nMme ESSAYEM ABIR"));

        PayslipBatchResultDto batch = service.processBatch(drawnPage(), TN, 2026, 8);
        PayslipPageResultDto page = onlyPage(batch);

        assertThat(page.getStatus()).isEqualTo(PayslipBatchService.STATUS_SUCCESS);
        assertThat(page.getReadBy()).isEqualTo(PayslipBatchService.READ_BY_OCR);
        assertThat(page.getMatricule()).isEqualTo("206");
        assertThat(batch.getSuccessCount()).isEqualTo(1);
    }

    @Test
    void ocrMatriculeWhoseEmployeeNameIsNotOnThePage_isNotFiled_butReportedToVerify() throws IOException {
        // Page actually belongs to another « Abir »: the matricule was misread as 206.
        when(ocr.readPage(any(), anyInt())).thenReturn(Optional.of("MATRICULE 206\nMme AYACHI ABIR"));

        PayslipBatchResultDto batch = service.processBatch(drawnPage(), TN, 2026, 7);
        PayslipPageResultDto page = onlyPage(batch);

        assertThat(page.getStatus()).isEqualTo(PayslipBatchService.STATUS_TO_VERIFY);
        assertThat(page.getSharePointUrl()).isNull();
        assertThat(batch.getToVerifyCount()).isEqualTo(1);
        verify(graph, never()).uploadDocument(any(), any(), any(), any());
    }

    @Test
    void pageWithoutText_andNoOcrResult_staysUnidentified() throws IOException {
        when(ocr.readPage(any(), anyInt())).thenReturn(Optional.empty());

        PayslipPageResultDto page = onlyPage(service.processBatch(drawnPage(), TN, 2026, 8));

        assertThat(page.getStatus()).isEqualTo(PayslipBatchService.STATUS_UNIDENTIFIED);
        assertThat(page.getReadBy()).isNull();
    }

    private static PayslipPageResultDto onlyPage(PayslipBatchResultDto batch) {
        assertThat(batch.getDetails()).hasSize(1);
        return batch.getDetails().get(0);
    }

    private static byte[] textPage(String text) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 12);
                cs.newLineAtOffset(300, 750);
                cs.showText(text);
                cs.endText();
            }
            return save(doc);
        }
    }

    /** No font, no text operator — like a page printed through « Microsoft Print to PDF ». */
    private static byte[] drawnPage() throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.addRect(300, 740, 120, 20);
                cs.fill();
            }
            return save(doc);
        }
    }

    private static byte[] save(PDDocument doc) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.save(out);
        return out.toByteArray();
    }
}
