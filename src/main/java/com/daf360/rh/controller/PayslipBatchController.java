package com.daf360.rh.controller;

import com.daf360.rh.dto.payslip.PayslipBatchResultDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.service.payslip.PayslipBatchService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * Monthly payslip batch: one multi-page PDF (one employee per page) in, one split-and-filed
 * report out. See {@link PayslipBatchService} for the matching/upload logic.
 */
@RestController
@RequestMapping("/api/hr/payslips")
@RequiredArgsConstructor
public class PayslipBatchController {

    private final PayslipBatchService payslipBatchService;
    private final com.daf360.rh.history.PayslipActivityService activityService;

    /** « Activité » of /payroll/payslips/:id: the processing of ONE batch (its ref), then its exports. */
    @GetMapping("/activity")
    @PreAuthorize("hasAnyAuthority('RH_MANAGE_PAYSLIPS')")
    public java.util.List<com.daf360.rh.history.ProfileHistoryService.Entry> activity(@RequestParam String ref) {
        return activityService.activity(ref);
    }

    /** The batch report is exported in the browser; this only records it in the batch's activity. */
    @PostMapping("/activity/export")
    @PreAuthorize("hasAnyAuthority('RH_MANAGE_PAYSLIPS')")
    public void activityExport(@RequestParam String ref,
                               @RequestParam(required = false) Long paysId,
                               @RequestParam(required = false) String fileName,
                               org.springframework.security.core.Authentication auth) {
        activityService.recordExport(auth != null ? auth.getName() : "SYSTEM", ref, paysId, fileName);
    }

    @PostMapping(value = "/process-batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyAuthority('RH_MANAGE_PAYSLIPS')")
    public PayslipBatchResultDto processBatch(
            @RequestParam("file") MultipartFile file,
            @RequestParam("paysId") Long paysId,
            @RequestParam("periodYear") int periodYear,
            @RequestParam("periodMonth") int periodMonth,
            @RequestParam(value = "ref", required = false) String ref,
            org.springframework.security.core.Authentication auth) throws IOException {

        if (file.isEmpty()) {
            throw new AppException(ErrorCode.DOCUMENT_TYPE_UNSUPPORTED, "Le fichier PDF est vide.");
        }
        if (!MediaType.APPLICATION_PDF_VALUE.equals(file.getContentType())) {
            throw new AppException(ErrorCode.DOCUMENT_TYPE_UNSUPPORTED,
                    "Le fichier doit etre un PDF (recu : " + file.getContentType() + ").");
        }
        if (periodMonth < 1 || periodMonth > 12) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Le mois doit etre entre 1 et 12.");
        }

        PayslipBatchResultDto result = payslipBatchService.processBatch(file.getBytes(), paysId, periodYear, periodMonth);
        activityService.record(auth != null ? auth.getName() : "SYSTEM", paysId, periodYear, periodMonth,
                file.getOriginalFilename(), result, ref);
        return result;
    }
}
