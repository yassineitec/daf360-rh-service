package com.daf360.rh.dto.payslip;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;

/** Outcome for one page of a processed payslip batch PDF. */
@Data
@Builder
public class PayslipPageResultDto {

    /** 1-based position of this page in the source PDF. */
    private int pageNumber;

    /** Matricule read off the page text, or null when none was found. */
    private String matricule;

    /** The matched employee's Users.fullName, or null when matricule is null/unmatched. */
    private String employeeFullName;

    /** TEXT (the page's own text) | OCR (page printed as drawings) — null when no matricule was found. */
    private String readBy;

    /** SUCCESS | ERROR | UNIDENTIFIED | DUPLICATE | TO_VERIFY — see PayslipBatchService. */
    private String status;

    /** SharePoint URL of the uploaded single-page PDF, or null when not uploaded. */
    private String sharePointUrl;

    /** Set when status != SUCCESS. */
    private String errorMessage;

    /** Amounts printed on the page (see PayslipAmountsExtractor) — read on every page,
     *  whatever its status; null when not found. Display only. */
    private BigDecimal grossSalary;
    private BigDecimal totalContributions;
    private BigDecimal netPay;
}
