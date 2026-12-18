package com.daf360.rh.service;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.enums.InternshipEvent;
import com.daf360.rh.domain.enums.InternshipManualStatus;
import com.daf360.rh.domain.enums.InternshipStatus;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.history.HistorySupport;
import com.daf360.rh.internship.*;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipRepository;
import com.daf360.rh.security.TenantContext;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dossiers stagiaires et stages (spécification §4.2, §4.5, §5 ; design « Gestion des stages » V1) :
 * création A + B + C, nouveau stage (RG1), modification, statuts manuels, clôture, date effective
 * de fin, appréciation RH, archivage (RG5). Chaque écriture verrouille le stagiaire (et le stage),
 * vérifie périmètre pays (404) puis droit (403), refuse un dossier archivé et trace l'action (RG6).
 */
@Service
@Transactional
@RequiredArgsConstructor
public class InternshipService {

    private static final DateTimeFormatter DATE_FR = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Pattern ID_REF = Pattern.compile("#(\\d+)");

    private final InternRepository internRepo;
    private final InternshipRepository internshipRepo;
    private final InternRules rules;
    private final InternAccess access;
    private final InternSequenceService sequences;
    private final InternshipClock clock;
    private final InternHistoryWriter history;
    private final InternMapper mapper;
    private final InternLookups lookups;
    private final InternshipCurrency currency;
    private final TenantService tenantService;
    private final JdbcTemplate jdbc;
    private final InternMeetingService meetings;
    private final InternQuestionnaireService questionnaires;

    /** Blocs A + B + C → stagiaire + 1er stage (§4.2). */
    public InternDossierDto create(CreateInternRequest req, Long callerId) {
        requireManage();
        if (req == null || req.intern() == null || req.internship() == null) {
            throw new AppException(ErrorCode.INTERN_INVALID, "Les trois blocs (personnel, académique, stage) sont obligatoires");
        }
        Long paysId = req.intern().paysId() != null ? req.intern().paysId() : TenantContext.get();
        if (paysId == null) {
            throw new AppException(ErrorCode.INTERN_INVALID,
                    "Pays du stagiaire obligatoire : aucun pays par défaut n'est associé à votre compte");
        }
        if (!tenantService.allows(paysId)) {
            throw new AppException(ErrorCode.FORBIDDEN, "Ce pays est hors de votre périmètre");
        }
        int year = clock.today(paysId).getYear();
        Intern intern = Intern.builder().paysId(paysId).createdBy(callerId).archived(false).build();
        rules.applyIdentity(intern, req.intern());
        Internship s = Internship.builder().createdBy(callerId).closed(false).build();
        rules.applyInternship(s, req.internship(), paysId);
        intern.setMatricule(sequences.next(InternSequenceService.Kind.INTERN, paysId, year));
        intern = internRepo.save(intern);
        s.setInternId(intern.getId());
        s.setReference(sequences.next(InternSequenceService.Kind.INTERNSHIP, paysId, year));
        s = internshipRepo.save(s);
        history.write(intern.getId(), s.getId(), InternshipEvent.CREATED,
                "Dossier " + intern.getMatricule() + " créé avec le stage " + s.getReference(), callerId);
        return mapper.dossier(intern.getId());
    }

    /** Blocs A + B (le pays reste celui de la création). */
    public InternDossierDto updateIntern(Long internId, InternIdentityRequest req, Long callerId) {
        Intern intern = lockIntern(internId);
        access.require(intern, InternAccess.MANAGE);
        access.requireWritable(intern);
        List<String> changes = rules.applyIdentity(intern, req);
        if (!changes.isEmpty()) {
            intern.setUpdatedBy(callerId);
            intern.setUpdatedAt(OffsetDateTime.now());
            internRepo.save(intern);
            history.write(internId, null, InternshipEvent.INTERN_UPDATED, withNames(changes), callerId);
        }
        return mapper.dossier(internId);
    }

    /** Nouveau stage pour un stagiaire existant (RG1). */
    public InternDossierDto addInternship(Long internId, InternshipRequest req, Long callerId) {
        Intern intern = lockIntern(internId);
        access.require(intern, InternAccess.MANAGE);
        access.requireWritable(intern);
        Internship s = Internship.builder().internId(internId).createdBy(callerId).closed(false).build();
        rules.applyInternship(s, req, intern.getPaysId());
        assertNoOverlap(s, InternshipRepository.NO_EXCLUSION);
        s.setReference(sequences.next(InternSequenceService.Kind.INTERNSHIP, intern.getPaysId(), clock.today(intern.getPaysId()).getYear()));
        s = internshipRepo.save(s);
        history.write(internId, s.getId(), InternshipEvent.INTERNSHIP_CREATED, "Stage " + s.getReference() + " créé", callerId);
        return mapper.dossier(internId);
    }

    /** Bloc C d'un stage existant. */
    public InternDossierDto updateInternship(Long internshipId, InternshipRequest req, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        Long supervisorBefore = c.s().getSupervisorUserId();
        LocalDate startBefore = c.s().getStartDate(), endBefore = c.s().effectiveEndDate();
        List<String> changes = rules.applyInternship(c.s(), req, c.intern().getPaysId());
        assertNoOverlap(c.s(), c.s().getId());
        if (!changes.isEmpty()) {
            touch(c.s(), callerId);
            history.write(c.intern().getId(), c.s().getId(), InternshipEvent.UPDATED, withNames(changes), callerId);
        }
        // V1.1 : nouvel encadrant → invitations Teams des réunions futures refaites (après le commit).
        if (!Objects.equals(supervisorBefore, c.s().getSupervisorUserId())) meetings.supervisorChanged(c.intern(), c.s(), callerId);
        // V1.1 : période modifiée → réunions futures hors période annulées (Teams compris).
        if (!Objects.equals(startBefore, c.s().getStartDate()) || !Objects.equals(endBefore, c.s().effectiveEndDate())) {
            meetings.periodChanged(c.intern(), c.s(), callerId);
        }
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto suspend(Long internshipId, String reason, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        InternshipStatus st = c.status();
        if (st != InternshipStatus.PREPARATION && st != InternshipStatus.IN_PROGRESS) throw transition("suspendre", st);
        setManual(c, InternshipManualStatus.SUSPENDED, InternRules.reason(reason), "Suspendu", callerId);
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto cancel(Long internshipId, String reason, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        InternshipStatus st = c.status();
        if (st != InternshipStatus.PREPARATION && st != InternshipStatus.IN_PROGRESS && st != InternshipStatus.SUSPENDED) {
            throw transition("annuler", st);
        }
        setManual(c, InternshipManualStatus.CANCELLED, InternRules.reason(reason), "Annulé", callerId);
        meetings.cancelFuture(c.s(), callerId, "stage annulé");   // V1.1 : réunions futures annulées (Teams compris)
        return mapper.dossier(c.intern().getId());
    }

    /** Seul le RH retire un statut manuel (§5). Un stage annulé qui revit ne doit chevaucher aucun autre. */
    public InternDossierDto resume(Long internshipId, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        InternshipManualStatus previous = c.s().getManualStatus();
        if (previous == null) throw transition("reprendre", c.status());
        c.s().setManualStatus(null);
        if (previous == InternshipManualStatus.CANCELLED) assertNoOverlap(c.s(), c.s().getId());
        c.s().setManualStatusReason(null);
        c.s().setManualStatusBy(null);
        c.s().setManualStatusAt(null);
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.STATUS_MANUAL_REMOVED,
                (previous == InternshipManualStatus.SUSPENDED ? "Suspension" : "Annulation") + " levée", callerId);
        return mapper.dossier(c.intern().getId());
    }

    /** §4.5 « passer le stage au statut Terminé » ; V1.1 : questionnaire RH applicable rempli (réponses obligatoires). */
    public InternDossierDto close(Long internshipId, List<AnswerRequest> answers, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        if (c.s().getManualStatus() != null || Boolean.TRUE.equals(c.s().getClosed())) throw transition("clôturer", c.status());
        boolean answered = questionnaires.saveHrAnswers(c.s(), answers, callerId);   // refuse AVANT de clôturer
        c.s().setClosed(true);
        c.s().setClosedBy(callerId);
        c.s().setClosedAt(clock.now());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.CLOSED, "Stage clôturé (Terminé)", callerId);
        if (answered) {
            history.write(c.intern().getId(), c.s().getId(), InternshipEvent.HR_QUESTIONNAIRE, "Questionnaire RH rempli à la clôture", callerId);
        }
        meetings.cancelFuture(c.s(), callerId, "stage clôturé");
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto reopen(Long internshipId, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        if (!Boolean.TRUE.equals(c.s().getClosed())) throw transition("rouvrir", c.status());
        c.s().setClosed(false);
        c.s().setClosedBy(null);
        c.s().setClosedAt(null);
        // Rouvert, le stage bloque de nouveau toute sa période prévue (décision 7).
        assertNoOverlap(c.s(), c.s().getId());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.REOPENED, "Clôture annulée", callerId);
        return mapper.dossier(c.intern().getId());
    }

    /** Date effective de fin (§4.5, décision 3) ; null efface. */
    public InternDossierDto setActualEndDate(Long internshipId, LocalDate date, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.END_DATE);
        if (date != null && date.isBefore(c.s().getStartDate())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD,
                    "La date effective de fin ne peut pas précéder le début du stage (" + c.s().getStartDate().format(DATE_FR) + ")");
        }
        if (Objects.equals(date, c.s().getActualEndDate())) return mapper.dossier(c.intern().getId());
        c.s().setActualEndDate(date);
        // Une fin repoussée ne doit pas faire chevaucher un autre stage (décision 7).
        assertNoOverlap(c.s(), c.s().getId());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.END_DATE_SET,
                date == null ? "Date effective de fin effacée" : "Date effective de fin : " + date.format(DATE_FR), callerId);
        meetings.periodChanged(c.intern(), c.s(), callerId);
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto setHrAppraisal(Long internshipId, String text, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        String t = InternRules.appraisal(text);
        if (Objects.equals(t, c.s().getHrAppraisal())) return mapper.dossier(c.intern().getId());
        c.s().setHrAppraisal(t);
        c.s().setHrAppraisalBy(t == null ? null : callerId);
        c.s().setHrAppraisalAt(t == null ? null : OffsetDateTime.now());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.HR_APPRAISAL,
                t == null ? "Appréciation RH effacée" : "Appréciation RH saisie", callerId);
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto archive(Long internId, Long callerId) {
        Intern intern = lockIntern(internId);
        access.require(intern, InternAccess.MANAGE);
        if (Boolean.TRUE.equals(intern.getArchived())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Dossier déjà archivé");
        }
        intern.setArchived(true);
        intern.setArchivedAt(OffsetDateTime.now());
        intern.setArchivedBy(callerId);
        internRepo.save(intern);
        history.write(internId, null, InternshipEvent.ARCHIVED, "Dossier archivé", callerId);
        return mapper.dossier(internId);
    }

    public InternDossierDto unarchive(Long internId, Long callerId) {
        Intern intern = lockIntern(internId);
        access.require(intern, InternAccess.MANAGE);
        if (!Boolean.TRUE.equals(intern.getArchived())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Dossier non archivé");
        }
        intern.setArchived(false);
        intern.setArchivedAt(null);
        intern.setArchivedBy(null);
        internRepo.save(intern);
        history.write(internId, null, InternshipEvent.UNARCHIVED, "Dossier désarchivé", callerId);
        return mapper.dossier(internId);
    }

    @Transactional(readOnly = true)
    public InternDossierDto dossier(Long internId) {
        Intern intern = internRepo.findById(internId).orElseThrow(() -> InternAccess.notFound(internId));
        access.requireRead(intern);
        return mapper.dossier(internId);
    }

    /**
     * Collaborateurs actifs (même requête que MissionService.eligibleEmployees, appelant inclus).
     * {@code paysId} donné (formulaire de stage) : ceux du pays du stagiaire, seuls éligibles comme
     * encadrant (InternRules) ; un pays hors périmètre ne renvoie rien. Sans pays (filtre « Encadrant »
     * de la liste) : tout le périmètre.
     */
    @Transactional(readOnly = true)
    public List<SupervisorOptionDto> supervisors(Long paysId) {
        String filter;
        if (paysId != null) {
            if (!tenantService.allows(paysId)) return List.of();
            filter = " AND u.pays_id = " + paysId;   // Long only
        } else {
            filter = HistorySupport.paysFilter(tenantService.getPaysScope(), "u.pays_id");
        }
        return jdbc.query("""
                SELECT u.id, u.fullName, COALESCE(u.email, u.username) AS email, u.pays_id
                FROM Users u WHERE u.isActive = 1 AND u.is_employee = 1""" + filter + " ORDER BY u.fullName",
                (rs, n) -> new SupervisorOptionDto(rs.getLong("id"), rs.getString("fullName"),
                        rs.getString("email"), rs.getObject("pays_id", Long.class)));
    }

    /** Pays proposés à la création : ceux du périmètre qui ont au moins un département actif. */
    @Transactional(readOnly = true)
    public List<PaysOptionDto> paysOptions() {
        return jdbc.query("""
                SELECT p.id, p.french_label FROM pays p
                WHERE ISNULL(p.deleted, 0) = 0
                  AND EXISTS (SELECT 1 FROM departments d WHERE d.pays_id = p.id AND d.is_active = 1)""" +
                HistorySupport.paysFilter(tenantService.getPaysScope(), "p.id") + " ORDER BY p.french_label",
                (rs, n) -> new PaysOptionDto(rs.getLong("id"), rs.getString("french_label"), null))
                .stream().map(p -> new PaysOptionDto(p.id(), p.label(), currency.of(p.id()))).toList();
    }

    // ── Internals ─────────────────────────────────────────────────────────────
    private record Ctx(Intern intern, Internship s, LocalDate today) {
        InternshipStatus status() { return InternshipStatusCalculator.of(s, today); }
    }

    /**
     * Stagiaire verrouillé PUIS stage verrouillé (même ordre que les écritures de dossier : stagiaire
     * d'abord — pas d'interblocage), périmètre, droit, dossier non archivé.
     */
    private Ctx lockForWrite(Long internshipId, String code) {
        // Scalar read: the internship is loaded for the first time by findByIdForUpdate below, so the locked
        // instance is fresh (an earlier unlocked findById would be handed back as-is, i.e. stale).
        Long internId = internshipRepo.findInternIdById(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> internshipNotFound(internshipId));
        if (!access.inScope(intern.getPaysId())) throw internshipNotFound(internshipId);
        Internship s = internshipRepo.findByIdForUpdate(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        access.require(intern, code);
        access.requireWritable(intern);
        return new Ctx(intern, s, clock.today(intern.getPaysId()));
    }

    private void setManual(Ctx c, InternshipManualStatus st, String reason, String label, Long callerId) {
        c.s().setManualStatus(st);
        c.s().setManualStatusReason(reason);
        c.s().setManualStatusBy(callerId);
        c.s().setManualStatusAt(OffsetDateTime.now());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.STATUS_MANUAL, label + " — " + reason, callerId);
    }

    private void assertNoOverlap(Internship s, Long excludeId) {
        if (s.getStartDate() == null || s.blockingEndDate() == null) return;
        if (s.getManualStatus() == InternshipManualStatus.CANCELLED) return;   // un stage annulé ne bloque rien
        List<Internship> clashes = internshipRepo.findOverlapping(s.getInternId(), s.getStartDate(), s.blockingEndDate(), excludeId);
        if (clashes != null && !clashes.isEmpty()) {
            Internship o = clashes.get(0);
            throw new AppException(ErrorCode.INTERNSHIP_OVERLAP, "Ce stagiaire a déjà le stage " + o.getReference()
                    + " du " + o.getStartDate().format(DATE_FR) + " au " + o.blockingEndDate().format(DATE_FR));
        }
    }

    /** « Encadrant : #20 → #21 », « Département : #3 → #4 », « Type de stage : #7 → #8 »… → libellés lisibles. */
    private String withNames(List<String> changes) {
        Set<Long> users = new HashSet<>(), depts = new HashSet<>(), values = new HashSet<>();
        for (String c : changes) {
            Set<Long> target = kind(c, users, depts, values);
            if (target == null) continue;
            Matcher m = ID_REF.matcher(c);
            while (m.find()) target.add(Long.valueOf(m.group(1)));
        }
        Map<Long, String> u = users.isEmpty() ? Map.of() : lookups.userNames(users);
        Map<Long, String> d = depts.isEmpty() ? Map.of() : lookups.departmentLabels(depts);
        Map<Long, String> v = values.isEmpty() ? Map.of() : lookups.listLabels(values);
        List<String> out = new ArrayList<>();
        for (String c : changes) {
            Map<Long, String> names = kind(c, u, d, v);
            if (names == null) { out.add(c); continue; }
            Matcher m = ID_REF.matcher(c);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String name = names.get(Long.valueOf(m.group(1)));
                m.appendReplacement(sb, Matcher.quoteReplacement(name != null ? name : m.group()));
            }
            m.appendTail(sb);
            out.add(sb.toString());
        }
        return String.join(" ; ", out);
    }

    private static <T> T kind(String change, T users, T depts, T values) {
        if (change.startsWith("Encadrant")) return users;
        if (change.startsWith("Département")) return depts;
        if (change.startsWith("Type de stage") || change.startsWith("Établissement") || change.startsWith("Niveau d'études")) return values;
        return null;
    }

    private void touch(Internship s, Long callerId) {
        s.setUpdatedBy(callerId);
        s.setUpdatedAt(OffsetDateTime.now());
        internshipRepo.save(s);
    }

    private Intern lockIntern(Long id) { return internRepo.findByIdForUpdate(id).orElseThrow(() -> InternAccess.notFound(id)); }

    private void requireManage() { if (!access.has(InternAccess.MANAGE)) throw InternAccess.forbidden(); }

    private static AppException internshipNotFound(Long id) {
        return new AppException(ErrorCode.INTERNSHIP_NOT_FOUND, "Stage introuvable : id=" + id);
    }

    private static AppException transition(String action, InternshipStatus st) {
        return new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Impossible de " + action + " un stage au statut " + label(st));
    }

    static String label(InternshipStatus st) {
        return switch (st) {
            case PREPARATION -> "En préparation";
            case IN_PROGRESS -> "En cours";
            case COMPLETED -> "Terminé";
            case SUSPENDED -> "Suspendu";
            case CANCELLED -> "Annulé";
        };
    }
}
