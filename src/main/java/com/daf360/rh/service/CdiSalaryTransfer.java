package com.daf360.rh.service;

import com.daf360.rh.domain.CdiConversionRequest;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.dto.lifecycle.ContractDetailDto;
import com.daf360.rh.repository.CdiConversionRequestRepository;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/**
 * After a CIVP → CDI conversion: the net salary validated on the request goes to payroll as a
 * salary change <b>waiting for approval</b> (finance approvals, « Révision salariale »). Nothing changes
 * on the payslip until it is approved there. Call it once the conversion is committed: it never
 * throws, and payroll reads this service back.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CdiSalaryTransfer {

    /** Payroll unreachable, not configured, or it refused: to submit from the Rémunération tab. */
    public static final String FAILED = "FAILED";
    /**
     * SUBMITTED: waiting for approval. PENDING_EXISTS: another change was already waiting, left
     * as is. NO_SALARY: the employee has no salary in payroll yet, so there is none to change.
     */
    private static final Set<String> ANSWERS = Set.of("SUBMITTED", "PENDING_EXISTS", "NO_SALARY");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final CdiConversionRequestRepository requestRepo;
    private final EmployeeProfileRepository      profileRepo;
    private final PayrollInternalClient          payroll;

    /** One of the statuses above; null when the CDI does not come from a validated request (CDD → CDI). */
    public String transfer(Long previousContractId, ContractDetailDto cdi, Long actorId) {
        try {
            CdiConversionRequest req = requestRepo
                    .findFirstByContractIdOrderByCreatedAtDescIdDesc(previousContractId)
                    .filter(r -> cdi.getId() != null && cdi.getId().equals(r.getConvertedContractId()))
                    .orElse(null);
            if (req == null || req.getValidatedNetSalary() == null) return null;
            EmployeeProfile profile = profileRepo.findById(req.getEmployeeProfileId()).orElse(null);
            if (profile == null || profile.getUserId() == null || actorId == null) return FAILED;
            return payroll.post("/api/payroll/internal/salary-changes/" + profile.getUserId()
                                    + "/cdi-conversion?actorUserId=" + actorId,
                            Map.of("netSalary", req.getValidatedNetSalary(),
                                    "paysId", req.getPaysId(),
                                    "effectiveDate", cdi.getDateDebut().toString()),
                            "CDI salary of request " + req.getId())
                    .map(CdiSalaryTransfer::status).orElse(FAILED);
        } catch (Exception ex) {
            log.warn("CDI salary of contract {} not sent to payroll", cdi.getId(), ex);
            return FAILED;
        }
    }

    private static String status(String answer) {
        try {
            String status = JSON.readTree(answer).path("status").asText();
            return ANSWERS.contains(status) ? status : FAILED;
        } catch (Exception ex) {
            return FAILED;
        }
    }
}
