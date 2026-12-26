package com.daf360.rh.lifecycle;

import com.daf360.rh.domain.EmployeeContract;
import com.daf360.rh.dto.lifecycle.ContractDetailDto;
import com.daf360.rh.dto.lifecycle.ContractProcessRequest;
import com.daf360.rh.dto.lifecycle.CreateContractRequest;
import com.daf360.rh.exception.BusinessRuleException;
import com.daf360.rh.lists.ContractTypeRefs;
import com.daf360.rh.repository.EmployeeContractRepository;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.service.EmployeeDocumentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

/**
 * Carries out a {@link ContractProcessAction} — the steps of a contract's life that are not a
 * deadline decision: start it, record a signature, start / end a détachement, a mission…
 *
 * <p>Every step goes through {@link EmployeeLifecycleService#applyTransition}, so it is
 * logged (who, when, before → after), the profile follows and EMPLOYEE_STATUS_CHANGED is
 * raised — exactly like the existing transitions.
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class ContractProcessService {

    private final EmployeeContractRepository contractRepo;
    private final EmployeeProfileRepository  profileRepo;
    private final ContractTypeRefs           contractTypeRefs;
    /** Through the proxy: transitions, creation and start keep one implementation. */
    private final EmployeeLifecycleService   lifecycleService;
    private final EmployeeDocumentService    documentService;

    /**
     * @param signedContract the signed contract (PDF or image, 10 MB), for SIGN_CONTRACT and for
     *                       START_CONTRACT when it is not attached yet; ignored otherwise
     */
    @PreAuthorize("hasPermission(null, 'RH_MANAGE_LIFECYCLE')")
    public ContractDetailDto perform(Long contractId, ContractProcessRequest req, MultipartFile signedContract, Long by) {
        EmployeeContract c = contractRepo.findById(contractId)
            .orElseThrow(() -> new BusinessRuleException("D3-96", "Contrat introuvable."));
        if (Boolean.TRUE.equals(c.getDossierLocked())) {
            throw new BusinessRuleException("D3-104",
                "Le dossier de ce collaborateur est verrouillé en lecture seule.");
        }
        ContractProcessAction action = ContractProcessAction.parse(req.getAction())
            .filter(a -> lifecycleService.availableActions(c).contains(a))
            .orElseThrow(() -> new BusinessRuleException("D3-96",
                "Cette étape n'est pas possible pour ce contrat au statut " + c.getCurrentStatusCode() + "."));

        String comment = req.getCommentaire() != null && !req.getCommentaire().isBlank() ? req.getCommentaire().trim() : null;
        if (action.requiresComment() && comment == null) {
            throw new BusinessRuleException("D3-96", "Le motif est obligatoire pour cette étape.");
        }
        if (action.requiresDate() && req.getDate() == null) {
            throw new BusinessRuleException("D3-96", "La date est obligatoire pour cette étape.");
        }

        LocalDate today = LocalDate.now();
        return switch (action) {
            case SIGN_CONTRACT ->
                lifecycleService.attachSignedContract(c.getId(), storeSigned(c, signedContract, by), by, comment);

            case START_CONTRACT -> {
                if (lifecycleService.awaitsSignature(c)) {
                    lifecycleService.recordSignature(c, storeSigned(c, signedContract, by), by, null);
                }
                yield lifecycleService.startContract(c, by, comment);
            }

            case CANCEL_CONTRACT -> cancelUnsigned(c, by, comment);

            case START_STAGE, START_MISSION, START_DETACHMENT ->
                lifecycleService.startContract(c, by, comment);

            // Signatures: recorded by RH, then the contract starts at once if its start date
            // has come (else on that date, ContractStartJob).
            case SIGN_CONVENTION -> {
                c.setStageConventionSignee(true);
                yield signThenStart(c, action, by, comment, today);
            }
            case SIGN_PRESTATION, SIGN_DETACHMENT_AGREEMENT -> signThenStart(c, action, by, comment, today);

            case TERMINATE_MISSION, BREAK_AGREEMENT, RETURN_TO_ORIGIN ->
                lifecycleService.applyTransition(c, action.targetStatus(null), action.name(), by, comment, null,
                    action == ContractProcessAction.RETURN_TO_ORIGIN ? "RETOUR_ENTITE_ORIGINE" : null, null);

            case NEW_MISSION -> newMission(c, req.getDate(), by, comment, today);

            case INTEGRATE -> integrate(c, req, by, comment);
        };
    }

    /**
     * Closes a contract that was never signed. It never ran, so it ends on its own start date
     * (the day of the cancellation is in the history). The profile drops the trial and end dates
     * the onboarding copied on it, which would keep feeding the home cards.
     */
    private ContractDetailDto cancelUnsigned(EmployeeContract c, Long by, String comment) {
        c.setDateFinReelle(c.getDateDebut());
        ContractDetailDto cancelled = lifecycleService.applyTransition(c, "ANNULE",
            ContractProcessAction.CANCEL_CONTRACT.name(), by, comment, null, null, null);
        profileRepo.findById(c.getEmployeeProfile().getId())
            .filter(p -> c.getId().equals(p.getCurrentContractId()))
            .ifPresent(p -> {
                p.setIsOnProbation(false);
                p.setProbationEndDate(null);
                p.setContractEndDate(null);
                profileRepo.save(p);
            });
        return cancelled;
    }

    /** Files the signed contract in the employee's documents (Documents tab, SharePoint) and returns its id. */
    private Long storeSigned(EmployeeContract c, MultipartFile file, Long by) {
        if (file == null || file.isEmpty()) {
            throw new BusinessRuleException("D3-96", "Joignez le contrat signé (PDF ou image).");
        }
        try {
            return documentService.storeFile(c.getEmployeeProfile().getId(), "CONTRACT_SIGNED",
                file.getOriginalFilename(), file.getContentType(), file.getBytes(), null, by).getId();
        } catch (IOException e) {
            log.error("Signed contract of contract {} could not be stored", c.getId(), e);
            throw new BusinessRuleException("D3-96", "Le contrat signé n'a pas pu être enregistré. Réessayez.");
        }
    }

    private ContractDetailDto signThenStart(EmployeeContract c, ContractProcessAction action, Long by,
                                            String comment, LocalDate today) {
        ContractDetailDto signed = lifecycleService.applyTransition(c, action.targetStatus(null), action.name(),
            by, comment, null, null, null);
        boolean due = lifecycleService.startTarget(c) != null
            && c.getDateDebut() != null && !c.getDateDebut().isAfter(today);
        return due ? lifecycleService.startContract(c, by, "Démarrage à la date de début (signature enregistrée).")
                   : signed;
    }

    /** « Fin de mission → Nouvelle mission : nouveau bon de commande — pas de période d'essai — accès réactivés ». */
    private ContractDetailDto newMission(EmployeeContract c, LocalDate newEnd, Long by, String comment, LocalDate today) {
        if (!newEnd.isAfter(today)) {
            throw new BusinessRuleException("D3-96", "La fin de la nouvelle mission doit être dans le futur.");
        }
        LocalDate previousEnd = c.getDateFinPrevue();
        c.setIsActive(true);
        c.setDateFinReelle(null);
        c.setDateFinPrevue(newEnd);
        return lifecycleService.applyTransition(c, "MISSION_ACTIVE", ContractProcessAction.NEW_MISSION.name(), by,
            comment, null, null, EmployeeLifecycleService.dateMove(previousEnd, newEnd));
    }

    /**
     * « Intégration définitive (entité B) — transfert contrat — avenant CDI entité B — accord des
     * trois parties ». Closes the détachement and the original contract (entité A), opens a CDI
     * in the host entity, without trial (the person is already confirmed), starting on the
     * chosen date. The employee's entity (profile pays) is NOT moved here: that is an RH edit
     * of the profile, with its own consequences (régime, congés, paie).
     */
    private ContractDetailDto integrate(EmployeeContract det, ContractProcessRequest req, Long by, String comment) {
        if (!Boolean.TRUE.equals(req.getEmployeeConsent()) || !Boolean.TRUE.equals(req.getAvenantSigned())) {
            throw new BusinessRuleException("D3-99",
                "Le transfert définitif requiert l'accord explicite du collaborateur et l'avenant CDI signé.");
        }
        LocalDate cdiStart = req.getDate();
        if (det.getDateDebut() != null && cdiStart.isBefore(det.getDateDebut())) {
            throw new BusinessRuleException("D3-99", "Le CDI ne peut pas commencer avant le détachement.");
        }
        Long hostPays = det.getDetachementEntiteAccueilId() != null ? det.getDetachementEntiteAccueilId() : det.getPaysId();
        LocalDate lastDay = cdiStart.minusDays(1);

        lifecycleService.applyTransition(det, "INTEGRATION_DEFINITIVE", ContractProcessAction.INTEGRATE.name(), by,
            comment != null ? comment : "Intégration définitive dans l'entité d'accueil.", null, "TRANSFERT_ENTITE", null);
        det.setDateFinReelle(det.getDateDebut() != null && lastDay.isBefore(det.getDateDebut()) ? det.getDateDebut() : lastDay);
        contractRepo.save(det);

        // The original contract ends with the transfer, whatever its state — hence no state
        // machine check here (FIN_CONTRAT is reachable from every running status anyway).
        EmployeeContract origin = origin(det);
        Integer notice = null;
        if (origin != null && Boolean.TRUE.equals(origin.getIsActive())) {
            notice = origin.getNoticePeriodDays();
            lifecycleService.applyTransition(origin, "FIN_CONTRAT", "TRANSFER_TO_HOST_ENTITY", by,
                "Transfert définitif vers l'entité d'accueil (détachement " + det.getId() + ").", null, "TRANSFERT_ENTITE", null);
            origin.setDateFinReelle(origin.getDateDebut() != null && lastDay.isBefore(origin.getDateDebut()) ? origin.getDateDebut() : lastDay);
            contractRepo.save(origin);
        }

        CreateContractRequest cdi = new CreateContractRequest();
        cdi.setEmployeeProfileId(det.getEmployeeProfile().getId());
        cdi.setPaysId(hostPays);
        cdi.setContractTypeCode("CDI");
        cdi.setDateDebut(cdiStart);
        cdi.setNoTrialPeriod(true);
        cdi.setNoticePeriodDays(notice);
        cdi.setReferenceContrat(det.getReferenceContrat() != null ? det.getReferenceContrat() + "-CDI" : null);
        ContractDetailDto created = lifecycleService.createContractFromBridge(cdi, by);

        profileRepo.findById(det.getEmployeeProfile().getId()).ifPresent(p -> {
            try {
                p.setContractTypeId(contractTypeRefs.toStored("CDI", hostPays));
            } catch (RuntimeException e) {
                log.warn("Profile {} keeps its contract type: no CDI value for pays {}", p.getId(), hostPays);
            }
            p.setContractEndDate(null);
            profileRepo.save(p);
        });
        return created;
    }

    /** The contract the détachement is attached to: the stored link, else the running one. */
    private EmployeeContract origin(EmployeeContract det) {
        if (det.getDetachementOrigineContractId() != null) {
            return contractRepo.findById(det.getDetachementOrigineContractId()).orElse(null);
        }
        List<EmployeeContract> all = contractRepo.findByEmployeeProfileIdOrderByCreatedAtDesc(det.getEmployeeProfile().getId());
        return all.stream()
            .filter(x -> !x.getId().equals(det.getId()) && Boolean.TRUE.equals(x.getIsActive()))
            .filter(x -> !"DETACHEMENT".equals(contractTypeRefs.natureOf(x.getContractTypeId(), x.getPaysId())))
            .findFirst().orElse(null);
    }
}
