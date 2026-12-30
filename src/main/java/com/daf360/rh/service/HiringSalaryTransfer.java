package com.daf360.rh.service;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.JobOffer;
import com.daf360.rh.domain.enums.OfferStatus;
import com.daf360.rh.lists.ContractTypeRefs;
import com.daf360.rh.repository.CandidateCostApprovalRepository;
import com.daf360.rh.repository.JobOfferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;

/**
 * End of the onboarding: the agreed net salary becomes the employee's first salary in the
 * payroll service (Rémunération tab), which works out the gross itself.
 *
 * <p>Only a figure finance approved goes through on its own: the net and the contract nature
 * must be those of the accepted offer. Anything else is left to someone who confirms it on the
 * Rémunération tab. Never throws: the onboarding is already committed when this runs.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HiringSalaryTransfer {

    /** Recorded in payroll (or a salary was already there, left as is). */
    public static final String SAVED = "SAVED";
    /** Not the approved figure, or no approved offer: to confirm on the Rémunération tab. */
    public static final String TO_CONFIRM = "TO_CONFIRM";
    /** Payroll unreachable, not configured, or it refused: to record from the same tab. */
    public static final String FAILED = "FAILED";

    private final JobOfferRepository              offerRepo;
    private final CandidateCostApprovalRepository approvalRepo;
    private final ContractTypeRefs                contractTypeRefs;
    private final PayrollInternalClient           payroll;

    /** One of the statuses above; null when no salary was agreed. */
    public String transfer(EmployeeProfile profile, Long candidateId, BigDecimal agreedNet, Long hrOfficerId) {
        if (agreedNet == null || agreedNet.signum() <= 0) return null;
        try {
            String nature = contractTypeRefs.natureOf(profile.getContractTypeId(), profile.getPaysId());
            if (!isApprovedFigure(candidateId, agreedNet, nature, profile.getPaysId())) {
                log.info("Hiring salary of profile {} differs from the approved offer (or has none) — to confirm.",
                        profile.getId());
                return TO_CONFIRM;
            }
            return send(profile, agreedNet, nature, hrOfficerId) ? SAVED : FAILED;
        } catch (Exception ex) {
            log.warn("Hiring salary of profile {} not sent to payroll", profile.getId(), ex);
            return FAILED;
        }
    }

    private boolean isApprovedFigure(Long candidateId, BigDecimal agreedNet, String nature, Long paysId) {
        JobOffer offer = offerRepo
                .findFirstByCandidateIdAndStatusOrderByDecidedAtDesc(candidateId, OfferStatus.ACCEPTED)
                .orElse(null);
        if (offer == null || offer.getProposedSalary() == null
                || offer.getProposedSalary().compareTo(agreedNet) != 0) return false;
        return approvalRepo.findByJobOfferIdOrderBySubmittedAtDesc(offer.getId()).stream()
                .filter(a -> "APPROVED".equals(a.getStatus()))
                .anyMatch(a -> nature.equals(contractTypeRefs.natureOf(a.getContractTypeId(), paysId)));
    }

    private boolean send(EmployeeProfile profile, BigDecimal agreedNet, String nature, Long hrOfficerId) {
        if (hrOfficerId == null || profile.getHireDate() == null) {
            log.warn("Hiring salary of profile {} not sent: no HR officer or no hire date.", profile.getId());
            return false;
        }
        return payroll.post("/api/payroll/internal/employee-configs/" + profile.getUserId()
                        + "/hiring-salary?actorUserId=" + hrOfficerId,
                Map.of("netSalary", agreedNet,
                        "paysId", profile.getPaysId(),
                        "contractType", nature,
                        "effectiveDate", profile.getHireDate().toString()),
                "Hiring salary of profile " + profile.getId()).isPresent();
    }
}
