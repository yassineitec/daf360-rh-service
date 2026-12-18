package com.daf360.rh.service;

import com.daf360.rh.common.PermissionCatalog;
import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionExpenseLine;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.dto.mission.MissionDto;
import com.daf360.rh.dto.mission.SaveMissionExpensesRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.mission.MissionAccess;
import com.daf360.rh.mission.MissionAttachmentStore;
import com.daf360.rh.mission.MissionHistoryWriter;
import com.daf360.rh.mission.MissionMapper;
import com.daf360.rh.repository.MissionExpenseLineRepository;
import com.daf360.rh.repository.MissionRepository;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static com.daf360.rh.mission.MissionRules.*;

/**
 * Frais des missions (spécification §5–§6) : lignes de dépense, justificatifs, soumission, puis
 * décision finance. Statut des frais séparé du statut de la mission ({@code expense_status}).
 *
 * Règles : frais saisissables seulement sur une mission VALIDATED / COMPLETED (RG01) ;
 * verrouillés pendant PENDING_FINANCE ; toute modification après FINANCE_VALIDATED les remet en
 * DRAFT (décision 2026-12-16) ; la finance ne voit que les frais soumis (RG03) ; quatre yeux
 * côté finance — qui a soumis ne valide ni ne refuse ; le refus renvoie en brouillon avec son
 * motif (RG12). Chaque écriture charge la mission verrouillée ({@code findByIdForUpdate}).
 */
@Service
@Transactional
@RequiredArgsConstructor
public class MissionExpenseService {

    private static final Set<MissionStatus> ELIGIBLE = EnumSet.of(MissionStatus.VALIDATED, MissionStatus.COMPLETED);

    private final MissionRepository            missionRepo;
    private final MissionExpenseLineRepository lineRepo;
    private final MissionAccess                access;
    private final MissionHistoryWriter         history;
    private final MissionAttachmentStore       store;
    private final MissionMapper                mapper;
    private final TenantService                tenantService;
    private final com.daf360.rh.mission.MissionExpenseTypeService expenseTypes;

    // ── RH : « Frais des missions » ───────────────────────────────────────────

    /** Missions qui acceptent des frais, dans le périmètre pays du rôle × drapeaux de la navbar. */
    @Transactional(readOnly = true)
    public List<MissionDto> listEligible(List<Long> requestedPaysIds) {
        List<Long> paysIds = tenantService.resolvePaysList(requestedPaysIds);
        return mapper.toDtos(paysIds == null
                ? missionRepo.findByStatusInOrderByStartDateDesc(ELIGIBLE)
                : missionRepo.findByStatusInAndPaysIdInOrderByStartDateDesc(ELIGIBLE, paysIds));
    }

    /**
     * Enregistre TOUTES les lignes (brouillon). Une ligne sans id est créée ; une ligne existante
     * absente de la requête est supprimée avec son justificatif.
     */
    public MissionDto save(Long missionId, SaveMissionExpensesRequest req, Long callerId) {
        Mission m = editable(missionId);
        Map<Long, MissionExpenseLine> existing = lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(missionId)
                .stream().collect(Collectors.toMap(MissionExpenseLine::getId, l -> l, (a, b) -> a, LinkedHashMap::new));
        List<SaveMissionExpensesRequest.Line> input = req.getLines() == null ? List.of() : req.getLines();
        if (input.isEmpty() && existing.isEmpty() && m.getExpenseStatus() == null) {
            // Nothing entered and nothing to remove: the expenses stay « Non saisis ».
            return mapper.toDto(m, true);
        }
        var catalog = expenseTypes.catalog();
        Set<Long> kept = new HashSet<>();
        List<MissionExpenseLine> toSave = new ArrayList<>();
        for (var in : input) {
            MissionExpenseLine line = in.id() == null ? null : existing.get(in.id());
            if (in.id() != null && line == null) {
                throw new AppException(ErrorCode.MISSION_EXPENSE_LINE_UNKNOWN, "Ligne de frais inconnue pour cette mission : " + in.id());
            }
            if (line == null) {
                line = MissionExpenseLine.builder().missionId(missionId).createdBy(callerId).build();
            } else {
                kept.add(line.getId());
                line.setUpdatedBy(callerId);
                line.setUpdatedAt(OffsetDateTime.now());
            }
            String type = catalog.checkedType(in.category(), line.getCategory());
            line.setSubcategoryId(catalog.checkedSub(in.subcategoryId(), type, line.getSubcategoryId()));
            line.setCategory(type);
            line.setDescription(trimToNull(in.description()));
            line.setAmount(in.amount());
            line.setExpenseDate(in.expenseDate());
            line.setComment(trimToNull(in.comment()));
            toSave.add(line);
        }
        List<MissionExpenseLine> removed = existing.values().stream().filter(l -> !kept.contains(l.getId())).toList();
        if (!removed.isEmpty()) {
            lineRepo.deleteAll(removed);
            removed.forEach(l -> store.delete(l.getAttachmentPath()));
        }
        if (!toSave.isEmpty()) lineRepo.saveAll(toSave);
        m.setExpenseCurrency(req.getCurrency());
        backToDraft(m, callerId, "Frais enregistrés en brouillon");
        return mapper.toDto(missionRepo.save(m), true);
    }

    /** DRAFT (≥ 1 ligne) → PENDING_FINANCE. Le soumetteur est retenu pour le contrôle à quatre yeux. */
    public MissionDto submit(Long missionId, Long callerId) {
        Mission m = loadForUpdate(missionRepo, missionId);
        access.requireDesk(m, PermissionCatalog.RH_MANAGE_MISSION_BILLETERIE);
        requireEligible(m);
        if (m.getExpenseStatus() != MissionExpenseStatus.DRAFT) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION, "Seuls des frais en brouillon peuvent être soumis");
        }
        if (lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(missionId).isEmpty()) {
            throw new AppException(ErrorCode.MISSION_EXPENSES_MISSING, "Ajoutez au moins une dépense avant de soumettre");
        }
        m.setExpenseStatus(MissionExpenseStatus.PENDING_FINANCE);
        m.setExpenseSubmittedBy(callerId);
        m.setExpenseSubmittedAt(OffsetDateTime.now());
        Mission saved = missionRepo.save(m);
        history.expenses(saved, MissionExpenseStatus.DRAFT, MissionExpenseStatus.PENDING_FINANCE, callerId,
                "Frais soumis pour validation financière");
        return mapper.toDto(saved, true);
    }

    /** Ajoute / remplace le justificatif d'une ligne. Mêmes règles que l'enregistrement. */
    public MissionDto uploadAttachment(Long missionId, Long lineId, MultipartFile file, Long callerId) {
        Mission m = editable(missionId);
        MissionExpenseLine line = lineOf(missionId, lineId);
        MissionAttachmentStore.Stored stored = store.save(missionId, lineId, file);
        String previous = line.getAttachmentPath();
        line.setAttachmentPath(stored.relativePath());
        line.setAttachmentName(stored.name());
        line.setAttachmentContentType(stored.contentType());
        line.setUpdatedBy(callerId);
        line.setUpdatedAt(OffsetDateTime.now());
        lineRepo.save(line);
        store.delete(previous);
        backToDraft(m, callerId, "Justificatif ajouté");
        return mapper.toDto(missionRepo.save(m), true);
    }

    /**
     * Guichet frais : toute mission de ses pays ; finance : seulement des frais soumis ou validés
     * (RG03). Sinon la mission « n'existe pas ».
     */
    @Transactional(readOnly = true)
    public MissionAttachmentStore.Payload downloadAttachment(Long missionId, Long lineId) {
        Mission m = load(missionRepo, missionId);
        if (!access.canReadAsDesk(m)) throw MissionAccess.notFound(m);
        MissionExpenseLine line = lineOf(missionId, lineId);
        if (line.getAttachmentPath() == null) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Aucun justificatif sur cette dépense");
        }
        return store.read(line.getAttachmentPath(), line.getAttachmentName(), line.getAttachmentContentType());
    }

    // ── Finance ───────────────────────────────────────────────────────────────

    /** RG03 : seuls les frais soumis (PENDING_FINANCE), périmètre pays du rôle × drapeaux. */
    @Transactional(readOnly = true)
    public List<MissionDto> financeQueue(List<Long> requestedPaysIds) {
        List<Long> paysIds = tenantService.resolvePaysList(requestedPaysIds);
        return mapper.toDtos(paysIds == null
                ? missionRepo.findByExpenseStatusOrderByStartDateAsc(MissionExpenseStatus.PENDING_FINANCE)
                : missionRepo.findByExpenseStatusAndPaysIdInOrderByStartDateAsc(MissionExpenseStatus.PENDING_FINANCE, paysIds));
    }

    public MissionDto financeApprove(Long missionId, String notes, Long callerId) {
        Mission m = pendingFinance(missionId, callerId);
        m.setExpenseStatus(MissionExpenseStatus.FINANCE_VALIDATED);
        stampFinance(m, callerId, notes);
        Mission saved = missionRepo.save(m);
        history.expenses(saved, MissionExpenseStatus.PENDING_FINANCE, MissionExpenseStatus.FINANCE_VALIDATED, callerId,
                StringUtils.hasText(notes) ? "Frais validés financièrement — " + notes.trim() : "Frais validés financièrement");
        return mapper.toDto(saved, true);
    }

    /** Refus finance : motif obligatoire, les frais repartent en brouillon (RG12). */
    public MissionDto financeReject(Long missionId, String notes, Long callerId) {
        assertReason(notes, "Motif de refus obligatoire");
        Mission m = pendingFinance(missionId, callerId);
        m.setExpenseStatus(MissionExpenseStatus.DRAFT);
        stampFinance(m, callerId, notes);
        Mission saved = missionRepo.save(m);
        history.expenses(saved, MissionExpenseStatus.PENDING_FINANCE, MissionExpenseStatus.DRAFT, callerId,
                MissionMapper.FINANCE_REFUSAL_PREFIX + " — " + notes.trim());
        return mapper.toDto(saved, true);
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    /** Frais modifiables : mission validée/terminée, frais NULL / DRAFT / FINANCE_VALIDATED. */
    private Mission editable(Long missionId) {
        Mission m = loadForUpdate(missionRepo, missionId);
        access.requireDesk(m, PermissionCatalog.RH_MANAGE_MISSION_BILLETERIE);
        requireEligible(m);
        if (m.getExpenseStatus() == MissionExpenseStatus.PENDING_FINANCE) {
            throw new AppException(ErrorCode.MISSION_EXPENSES_LOCKED,
                    "Frais en attente de validation financière : non modifiables");
        }
        return m;
    }

    private void backToDraft(Mission m, Long callerId, String note) {
        MissionExpenseStatus from = m.getExpenseStatus();
        if (from == MissionExpenseStatus.DRAFT) return;
        m.setExpenseStatus(MissionExpenseStatus.DRAFT);
        history.expenses(m, from, MissionExpenseStatus.DRAFT, callerId,
                from == MissionExpenseStatus.FINANCE_VALIDATED
                        ? "Frais modifiés après validation financière : à resoumettre" : note);
    }

    private Mission pendingFinance(Long missionId, Long callerId) {
        Mission m = loadForUpdate(missionRepo, missionId);
        access.requireDesk(m, MissionAccess.FACT_APPROVE_MISSION_COST);
        if (m.getExpenseStatus() != MissionExpenseStatus.PENDING_FINANCE) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION, "Ces frais n'attendent pas de décision financière");
        }
        if (Objects.equals(m.getExpenseSubmittedBy(), callerId)) {
            throw new AppException(ErrorCode.MISSION_FOUR_EYES,
                    "Vous avez soumis ces frais : un autre financier doit les valider");
        }
        return m;
    }

    private static void requireEligible(Mission m) {
        if (m.getStatus() == null || !ELIGIBLE.contains(m.getStatus())) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION,
                    "Frais possibles uniquement sur une mission validée ou terminée (statut " + m.getStatus() + ")");
        }
    }

    private MissionExpenseLine lineOf(Long missionId, Long lineId) {
        return lineRepo.findById(lineId)
                .filter(l -> Objects.equals(l.getMissionId(), missionId))
                .orElseThrow(() -> new AppException(ErrorCode.MISSION_NOT_FOUND, "Ligne de frais introuvable : id=" + lineId));
    }

    private static void stampFinance(Mission m, Long callerId, String notes) {
        m.setFinanceDecidedBy(callerId);
        m.setFinanceDecidedAt(OffsetDateTime.now());
        m.setFinanceNotes(trimToNull(notes));
    }

}
