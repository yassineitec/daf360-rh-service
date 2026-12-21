package com.daf360.rh.service;

import com.daf360.rh.domain.*;
import com.daf360.rh.domain.enums.*;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.*;
import com.daf360.rh.repository.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Réunions de suivi encadrant (design V1.1 §3). RH (droit RH_MANAGE_INTERN_MEETINGS, périmètre pays, dossier non archivé) :
 * planifier / replanifier, ajouter, annuler une réunion pas encore commencée, relancer la synchronisation. Encadrant (Task 5) :
 * reporter (borne : avant la suivante), donner son retour (+ questionnaire à la réunion de clôture). Job (Task 6) : DONE et relances.
 *
 * Verrous, toujours dans cet ordre : stagiaire, stage, réunion. Les appels Graph et les notifications partent APRÈS le commit
 * (MeetingSync, MeetingNotifier) ; les méthodes d'écriture ne renvoient donc rien : le contrôleur relit la liste ensuite.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class InternMeetingService {

    static final DateTimeFormatter DATE_FR = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final DateTimeFormatter DATE_TIME_FR = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm");

    private final InternRepository internRepo;
    private final InternshipRepository internshipRepo;
    private final InternshipMeetingRepository meetingRepo;
    private final InternshipMeetingPlanRepository planRepo;
    private final InternAccess access;
    private final InternshipClock clock;
    private final InternHistoryWriter history;
    private final MeetingSync sync;
    private final MeetingNotifier notifier;
    private final MeetingMapper mapper;
    private final ObjectMapper json;
    private final InternQuestionnaireService questionnaires;
    private final JdbcTemplate jdbc;

    // ── Lecture RH ──────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<MeetingDto> list(Long internshipId) {
        Internship s = internshipRepo.findById(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern intern = internRepo.findById(s.getInternId()).orElseThrow(() -> internshipNotFound(internshipId));
        if (!access.canRead()) throw InternAccess.forbidden();
        if (!access.inScope(intern.getPaysId())) throw internshipNotFound(internshipId);
        return dtos(s, intern);
    }

    // ── Planifier / replanifier ─────────────────────────────────────────────

    public void plan(Long internshipId, PlanMeetingsRequest req, Long callerId) {
        Ctx c = lockForWrite(internshipId);
        requirePlannable(c.s());
        if (req == null || req.frequency() == null) throw invalid("Fréquence des réunions obligatoire");
        int duration = duration(req.durationMinutes());
        ZoneId zone = clock.zone(c.intern().getPaysId());
        Instant now = clock.now().toInstant();
        LocalDate until = c.s().effectiveEndDate();

        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId);
        // Replanification : les réunions futures non commencées sont remplacées ; les nouvelles sont dans le futur,
        // donc forcément après toute réunion tenue ou en cours (conservée).
        List<InternshipMeeting> replaced = all.stream().filter(m -> MeetingRules.upcoming(m, now)).toList();

        if (req.frequency() != MeetingFrequency.CUSTOM && req.firstStartAt() == null) {
            throw invalid("Date et heure de la première réunion obligatoires");
        }
        if (req.frequency() == MeetingFrequency.CUSTOM && (req.customStarts() == null || req.customStarts().isEmpty())) {
            throw invalid("Dates libres : au moins une date et heure");
        }
        List<ZonedDateTime> starts = MeetingSchedule.generate(req.frequency(),
                req.firstStartAt() == null ? null : req.firstStartAt().atZoneSameInstant(zone), until,
                req.customStarts() == null ? List.of()
                        : req.customStarts().stream().filter(Objects::nonNull).map(o -> o.atZoneSameInstant(zone)).toList());
        if (starts.isEmpty()) throw invalid("Aucune réunion entre la première date et la fin du stage (" + until.format(DATE_FR) + ")");
        for (ZonedDateTime z : starts) checkSlot(z, c.s(), until, now);

        List<MeetingSync.GraphRef> refs = new ArrayList<>();
        for (InternshipMeeting m : replaced) refs.addAll(cancelOne(m, callerId, "Replanification des réunions de suivi"));

        InternshipMeetingPlan plan = planRepo.save(InternshipMeetingPlan.builder().internshipId(internshipId)
                .frequency(req.frequency()).firstStartAt(starts.get(0).toOffsetDateTime()).durationMinutes(duration)
                .customStarts(req.frequency() == MeetingFrequency.CUSTOM ? toJson(starts) : null).untilDate(until)
                .timeZone(zone.getId()).meetingsCreated(starts.size()).meetingsReplaced(replaced.size()).createdBy(callerId).build());

        List<InternshipMeeting> created = create(internshipId, plan.getId(), starts, duration, callerId);
        List<Long> push = new ArrayList<>(created.stream().map(InternshipMeeting::getId).toList());
        push.addAll(recomputeFinal(internshipId, callerId));

        history.write(c.intern().getId(), internshipId, InternshipEvent.MEETINGS_PLANNED,
                starts.size() + " réunion(s) de suivi planifiée(s) (" + frequencyLabel(req.frequency()) + ", " + duration + " min) du "
                        + starts.get(0).format(DATE_TIME_FR) + " au " + starts.get(starts.size() - 1).format(DATE_TIME_FR)
                        + (replaced.isEmpty() ? "" : " ; " + replaced.size() + " réunion(s) future(s) remplacée(s)"), callerId);
        notifier.planned(c.intern(), c.s(), created, callerId);
        sync.cancelAfterCommit(refs, "Réunion de suivi remplacée par une nouvelle planification.");
        sync.pushAfterCommit(push);
    }

    // ── Ajout ponctuel ──────────────────────────────────────────────────────

    public void add(Long internshipId, AddMeetingRequest req, Long callerId) {
        Ctx c = lockForWrite(internshipId);
        requirePlannable(c.s());
        if (req == null || req.startAt() == null) throw invalid("Date et heure de la réunion obligatoires");
        int duration = duration(req.durationMinutes());
        ZoneId zone = clock.zone(c.intern().getPaysId());
        Instant now = clock.now().toInstant();
        ZonedDateTime z = req.startAt().atZoneSameInstant(zone);
        checkSlot(z, c.s(), c.s().effectiveEndDate(), now);
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId);
        if (all.stream().anyMatch(m -> m.getStatus() != MeetingStatus.CANCELLED && m.getStartAt().toInstant().equals(z.toInstant()))) {
            throw invalid("Une réunion existe déjà le " + z.format(DATE_TIME_FR));
        }
        List<InternshipMeeting> created = create(internshipId, null, List.of(z), duration, callerId);
        List<Long> push = new ArrayList<>(List.of(created.get(0).getId()));
        push.addAll(recomputeFinal(internshipId, callerId));
        history.write(c.intern().getId(), internshipId, InternshipEvent.MEETING_ADDED,
                "Réunion de suivi n° " + created.get(0).getSeq() + " ajoutée le " + z.format(DATE_TIME_FR), callerId);
        notifier.planned(c.intern(), c.s(), created, callerId);
        sync.pushAfterCommit(push);
    }

    // ── Annulation (RH) ─────────────────────────────────────────────────────

    public Long cancel(Long meetingId, String reason, Long callerId) {
        Long internshipId = meetingRepo.findInternshipIdById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Ctx c = lockForWrite(internshipId);
        InternshipMeeting m = meetingRepo.findByIdForUpdate(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Instant now = clock.now().toInstant();
        if (!MeetingRules.upcoming(m, now)) throw transition("Seule une réunion pas encore commencée peut être annulée");
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId);
        if (Boolean.TRUE.equals(m.getIsFinal())) {
            boolean previousHeld = all.stream().anyMatch(x -> !x.getId().equals(m.getId())
                    && x.getStatus() != MeetingStatus.CANCELLED && !x.getStartAt().toInstant().isAfter(now));
            boolean otherUpcoming = all.stream().anyMatch(x -> !x.getId().equals(m.getId()) && MeetingRules.upcoming(x, now));
            if (previousHeld && !otherUpcoming) {
                throw transition("La réunion de clôture ne peut pas être annulée : la réunion précédente a déjà eu lieu. "
                        + "Ajoutez d'abord une autre réunion (elle deviendra la réunion de clôture).");
            }
        }
        String why = reason == null || reason.isBlank() ? null : InternRules.reason(reason);
        List<MeetingSync.GraphRef> refs = cancelOne(m, callerId, why);
        List<Long> push = recomputeFinal(internshipId, callerId);
        history.write(c.intern().getId(), internshipId, InternshipEvent.MEETING_CANCELLED,
                "Réunion de suivi n° " + m.getSeq() + " du " + local(m.getStartAt(), c.intern()) + " annulée"
                        + (why == null ? "" : " — " + why), callerId);
        sync.cancelAfterCommit(refs, "Réunion de suivi de stage annulée.");
        sync.pushAfterCommit(push);
        return internshipId;
    }

    public Long resync(Long meetingId, Long callerId) {
        Long internshipId = meetingRepo.findInternshipIdById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        lockForWrite(internshipId);
        InternshipMeeting m = meetingRepo.findByIdForUpdate(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        if (m.getStatus() == MeetingStatus.CANCELLED) throw transition("Réunion annulée : rien à synchroniser");
        if (!m.getEndAt().toInstant().isAfter(clock.now().toInstant())) {
            throw transition("Réunion terminée : la synchronisation Teams n'est plus utile");
        }
        sync.pushAfterCommit(List.of(meetingId));
        return internshipId;
    }

    // ── Appelés par InternshipService (même transaction, verrous déjà pris) ─

    /** Stage annulé ou clôturé : ses réunions futures non commencées sont annulées (Teams compris). */
    public void cancelFuture(Internship s, Long callerId, String reason) {
        Instant now = clock.now().toInstant();
        List<MeetingSync.GraphRef> refs = new ArrayList<>();
        int n = 0;
        for (InternshipMeeting m : meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(s.getId())) {
            if (MeetingRules.upcoming(m, now)) { refs.addAll(cancelOne(m, callerId, reason)); n++; }
        }
        if (n == 0) return;
        List<Long> push = recomputeFinal(s.getId(), callerId);
        history.write(s.getInternId(), s.getId(), InternshipEvent.MEETING_CANCELLED,
                n + " réunion(s) de suivi future(s) annulée(s) — " + reason, callerId);
        sync.cancelAfterCommit(refs, "Réunion de suivi de stage annulée (" + reason + ").");
        sync.pushAfterCommit(push);
    }

    /**
     * Encadrant changé : les invitations Teams des réunions futures sont refaites (nouveau participant) et le nouvel
     * encadrant reçoit INTERN_MEETING_PLANNED pour ces réunions.
     */
    public void supervisorChanged(Intern intern, Internship s, Long callerId) {
        Instant now = clock.now().toInstant();
        List<InternshipMeeting> upcoming = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(s.getId()).stream()
                .filter(m -> MeetingRules.upcoming(m, now)).toList();
        if (upcoming.isEmpty()) return;
        sync.pushAfterCommit(upcoming.stream().map(InternshipMeeting::getId).toList());
        notifier.planned(intern, s, upcoming, callerId);
    }

    /**
     * Période du stage modifiée (début, fin prévue, fin effective) : les réunions futures non tenues hors de la nouvelle
     * période sont annulées (Teams compris), puis la réunion de clôture est recalculée.
     */
    public void periodChanged(Intern intern, Internship s, Long callerId) {
        Instant now = clock.now().toInstant();
        ZoneId zone = clock.zone(intern.getPaysId());
        LocalDate start = s.getStartDate(), end = s.effectiveEndDate();
        List<MeetingSync.GraphRef> refs = new ArrayList<>();
        int n = 0;
        for (InternshipMeeting m : meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(s.getId())) {
            if (!MeetingRules.upcoming(m, now)) continue;
            LocalDate day = m.getStartAt().atZoneSameInstant(zone).toLocalDate();
            if ((start != null && day.isBefore(start)) || (end != null && day.isAfter(end))) {
                refs.addAll(cancelOne(m, callerId, "Hors de la nouvelle période du stage"));
                n++;
            }
        }
        if (n == 0) return;
        List<Long> push = recomputeFinal(s.getId(), callerId);
        history.write(intern.getId(), s.getId(), InternshipEvent.MEETING_CANCELLED,
                n + " réunion(s) de suivi future(s) annulée(s) : hors de la nouvelle période du stage ("
                        + (start == null ? "?" : start.format(DATE_FR)) + " – " + (end == null ? "?" : end.format(DATE_FR)) + ")", callerId);
        sync.cancelAfterCommit(refs, "Réunion de suivi de stage annulée (période du stage modifiée).");
        sync.pushAfterCommit(push);
    }

    // ── Encadrant (aucune permission : l'affectation au stage suffit ; sinon « n'existe pas ») ──

    @Transactional(readOnly = true)
    public List<MeetingDto> myMeetings(Long internshipId, Long callerId) {
        Internship s = internshipRepo.findById(internshipId)
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId))
                .orElseThrow(() -> internshipNotFound(internshipId));
        Intern intern = internRepo.findById(s.getInternId()).orElseThrow(() -> internshipNotFound(internshipId));
        return dtos(s, intern);
    }

    public Long postpone(Long meetingId, PostponeRequest req, Long callerId) {
        SCtx c = lockForSupervisor(meetingId, callerId);
        return doPostpone(c, req, callerId, false);
    }

    /**
     * Report d'UNE réunion par le RH (onglet Réunions du dossier) : mêmes règles que l'encadrant (pas commencée, entre la
     * réunion précédente et la suivante, au plus tard le dernier jour du stage, durée conservée, motif obligatoire) ;
     * l'encadrant est prévenu. Droit MEETINGS + périmètre, comme l'annulation.
     */
    public Long postponeByHr(Long meetingId, PostponeRequest req, Long callerId) {
        Long internshipId = meetingRepo.findInternshipIdById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Ctx w = lockForWrite(internshipId);
        InternshipMeeting m = meetingRepo.findByIdForUpdate(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        if (Boolean.TRUE.equals(w.s().getClosed())) throw transition("Stage clôturé : report impossible");
        return doPostpone(new SCtx(w.intern(), w.s(), m), req, callerId, true);
    }

    private Long doPostpone(SCtx c, PostponeRequest req, Long callerId, boolean byHr) {
        InternshipMeeting m = c.m();
        Instant now = clock.now().toInstant();
        if (!MeetingRules.upcoming(m, now)) throw transition("Seule une réunion pas encore commencée peut être reportée");
        if (c.s().getManualStatus() == InternshipManualStatus.CANCELLED) throw transition("Stage annulé : report impossible");
        if (req == null || req.startAt() == null) throw invalid("Nouvelle date et heure obligatoires");
        String reason = req.reason() == null ? "" : req.reason().trim();
        if (reason.isEmpty()) throw invalid("Motif du report obligatoire");
        if (reason.length() > MeetingRules.REASON_MAX) throw invalid("Motif : " + MeetingRules.REASON_MAX + " caractères au plus");
        ZoneId zone = clock.zone(c.intern().getPaysId());
        OffsetDateTime start = req.startAt();
        if (!start.toInstant().isAfter(now)) throw invalid("La nouvelle date doit être dans le futur");
        if (start.toInstant().equals(m.getStartAt().toInstant())) throw invalid("La nouvelle date est identique à l'actuelle");
        if (start.atZoneSameInstant(zone).toLocalDate().isBefore(c.s().getStartDate())) {
            throw invalid("La nouvelle date précède le début du stage (" + c.s().getStartDate().format(DATE_FR) + ")");
        }
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(c.s().getId());
        OffsetDateTime floor = MeetingRules.postponeLowerBound(m, all);
        if (floor != null && !start.isAfter(floor)) {
            throw invalid("La nouvelle date doit suivre la fin de la réunion précédente (le "
                    + floor.atZoneSameInstant(zone).format(DATE_TIME_FR) + ")");
        }
        OffsetDateTime limit = MeetingRules.postponeLimit(m, all, c.s().effectiveEndDate(), zone);
        if (!start.isBefore(limit)) {
            boolean last = all.stream().noneMatch(x -> x.getStatus() != MeetingStatus.CANCELLED && !x.getId().equals(m.getId())
                    && x.getStartAt().isAfter(m.getStartAt()));
            throw invalid(last
                    ? "La dernière réunion ne peut pas dépasser la fin du stage (" + c.s().effectiveEndDate().format(DATE_FR) + ")"
                    : "La nouvelle date doit précéder la réunion suivante (le " + limit.atZoneSameInstant(zone).format(DATE_TIME_FR) + ")");
        }
        OffsetDateTime old = m.getStartAt();
        long minutes = m.durationMinutes();
        m.setPostponedFrom(old);
        m.setStartAt(start);
        m.setEndAt(start.plusMinutes(minutes));
        m.setStatus(MeetingStatus.POSTPONED);
        m.setPostponeReason(reason);
        m.setPostponedBy(callerId);
        m.setPostponedAt(clock.now());
        m.setUpdatedBy(callerId);
        m.setUpdatedAt(clock.now());
        meetingRepo.save(m);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.MEETING_POSTPONED,
                "Réunion de suivi n° " + m.getSeq() + " reportée du " + old.atZoneSameInstant(zone).format(DATE_TIME_FR)
                        + " au " + start.atZoneSameInstant(zone).format(DATE_TIME_FR) + " — " + reason, callerId);
        if (byHr) notifier.postponedByHr(c.intern(), c.s(), m, old, callerId);
        else notifier.postponed(c.intern(), c.s(), m, old, callerId);
        sync.pushAfterCommit(List.of(m.getId()));
        return c.s().getId();
    }

    public Long feedback(Long meetingId, FeedbackRequest req, Long callerId) {
        SCtx c = lockForSupervisor(meetingId, callerId);
        InternshipMeeting m = c.m();
        if (m.getStatus() == MeetingStatus.CANCELLED) throw transition("Réunion annulée : pas de retour à donner");
        if (m.getFeedbackAt() != null) {
            // Réunion de clôture déjà commentée (elle l'est devenue après coup) : seul le questionnaire manquant est accepté.
            if (Boolean.TRUE.equals(m.getIsFinal()) && questionnaires.supervisorAnswersMissing(c.s())) {
                questionnaires.saveSupervisorAnswers(c.s(), m, req == null ? null : req.answers(), callerId);
                m.setUpdatedBy(callerId);
                m.setUpdatedAt(clock.now());
                meetingRepo.save(m);
                history.write(c.intern().getId(), c.s().getId(), InternshipEvent.MEETING_FEEDBACK,
                        "Questionnaire de clôture rempli par l'encadrant (" + MeetingNotifier.label(m) + ")", callerId);
                notifier.feedbackGiven(c.intern(), c.s(), m, callerId);
                return c.s().getId();
            }
            throw transition("Retour déjà donné pour cette réunion");
        }
        if (m.getEndAt().toInstant().isAfter(clock.now().toInstant())) throw transition("La réunion n'est pas encore terminée");
        String text = req == null || req.text() == null ? "" : req.text().trim();
        if (text.isEmpty()) throw invalid("Votre retour est obligatoire");
        if (text.length() > MeetingRules.FEEDBACK_MAX) throw invalid("Retour : " + MeetingRules.FEEDBACK_MAX + " caractères au plus");
        if (Boolean.TRUE.equals(m.getIsFinal())) {
            questionnaires.saveSupervisorAnswers(c.s(), m, req.answers(), callerId);   // refuse AVANT d'écrire le retour
        }
        questionnaires.saveMeetingAnswers(c.s(), m, req.pvAnswers(), callerId);      // PV de réunion (V160), même règle
        m.setFeedbackText(text);
        m.setFeedbackBy(callerId);
        m.setFeedbackAt(clock.now());
        m.setStatus(MeetingStatus.DONE);
        m.setUpdatedBy(callerId);
        m.setUpdatedAt(clock.now());
        meetingRepo.save(m);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.MEETING_FEEDBACK,
                "PV de l'encadrant sur la " + MeetingNotifier.label(m) + (Boolean.TRUE.equals(m.getIsFinal()) ? " (questionnaire de clôture rempli)" : ""),
                callerId);
        notifier.feedbackGiven(c.intern(), c.s(), m, callerId);
        return c.s().getId();
    }

    @Transactional(readOnly = true)
    public QuestionnaireDto myQuestionnaire(Long meetingId, Long callerId) {
        InternshipMeeting m = meetingRepo.findById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Internship s = internshipRepo.findById(m.getInternshipId())
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId)).orElseThrow(() -> meetingNotFound(meetingId));
        return Boolean.TRUE.equals(m.getIsFinal())
                ? questionnaires.applicable(QuestionAudience.SUPERVISOR, s.getTypeValueId(), s.getDepartmentId())
                : QuestionnaireDto.none(QuestionAudience.SUPERVISOR);
    }

    /** Questionnaire « PV de réunion » (V160) applicable à cette réunion, quelle qu'elle soit ; aucun = synthèse seule. */
    @Transactional(readOnly = true)
    public QuestionnaireDto myPvQuestionnaire(Long meetingId, Long callerId) {
        InternshipMeeting m = meetingRepo.findById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Internship s = internshipRepo.findById(m.getInternshipId())
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId)).orElseThrow(() -> meetingNotFound(meetingId));
        return questionnaires.applicable(QuestionAudience.MEETING, s.getTypeValueId(), s.getDepartmentId());
    }

    record SCtx(Intern intern, Internship s, InternshipMeeting m) {}

    /** Encadrant : stagiaire, stage, réunion verrouillés dans cet ordre ; pas son stage = 404 ; dossier archivé = 409. */
    private SCtx lockForSupervisor(Long meetingId, Long callerId) {
        Long internshipId = meetingRepo.findInternshipIdById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        // Lecture simple d'abord : quelqu'un d'autre que l'encadrant ne prend aucun verrou.
        internshipRepo.findById(internshipId).filter(x -> Objects.equals(x.getSupervisorUserId(), callerId))
                .orElseThrow(() -> meetingNotFound(meetingId));
        Long internId = internshipRepo.findInternIdById(internshipId).orElseThrow(() -> meetingNotFound(meetingId));
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> meetingNotFound(meetingId));
        Internship s = internshipRepo.findByIdForUpdate(internshipId)
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId)).orElseThrow(() -> meetingNotFound(meetingId));
        InternshipMeeting m = meetingRepo.findByIdForUpdate(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        if (Boolean.TRUE.equals(intern.getArchived())) {
            throw new AppException(ErrorCode.INTERN_ARCHIVED, "Dossier archivé : lecture seule");
        }
        return new SCtx(intern, s, m);
    }

    // ── Job (InternMeetingReminderJob) : une transaction par appel ──

    public int markDone() { return meetingRepo.markDone(clock.now()); }

    /** Une réunion à relancer peut-être ; {@code questionnaireOnly} : retour donné, questionnaire de clôture manquant. */
    public record ReminderCandidate(Long meetingId, Long internshipId, Long internId, boolean questionnaireOnly) {}

    /**
     * Candidats aux relances, en une requête : terminées avant maintenant − 1 h, non annulées, stage non annulé, dossier non
     * archivé, encadrant encore actif ; sans retour, OU réunion de clôture commentée dont le questionnaire encadrant
     * manque (un jeu actif peut s'appliquer et aucune réponse encadrant). Le « une par jour à partir de 9 h » et le
     * questionnaire exact (jeu le plus spécifique) sont vérifiés dans {@link #remind}.
     */
    public static final String REMINDER_SQL = """
            SELECT m.id, m.internship_id, s.intern_id, CASE WHEN m.feedback_at IS NULL THEN 0 ELSE 1 END AS questionnaire_only
            FROM dbo.internship_meetings m
            JOIN dbo.internships s ON s.id = m.internship_id
            JOIN dbo.interns i ON i.id = s.intern_id
            JOIN dbo.Users u ON u.id = s.supervisor_user_id AND u.isActive = 1
            WHERE m.status <> 'CANCELLED' AND m.end_at <= ?
              AND i.archived = 0 AND (s.manual_status IS NULL OR s.manual_status <> 'CANCELLED')
              AND (m.feedback_at IS NULL
                   OR (m.is_final = 1
                       AND NOT EXISTS (SELECT 1 FROM dbo.intern_question_answers a
                                       WHERE a.internship_id = m.internship_id AND a.audience = 'SUPERVISOR')
                       AND EXISTS (SELECT 1 FROM dbo.intern_question_sets q
                                   WHERE q.audience = 'SUPERVISOR' AND q.active = 1
                                     AND (q.type_value_id IS NULL OR q.type_value_id = s.type_value_id)
                                     AND (q.department_id IS NULL OR q.department_id = s.department_id))))
            ORDER BY m.end_at, m.id""";

    @Transactional(readOnly = true)
    public List<ReminderCandidate> reminderCandidates() {
        return jdbc.query(REMINDER_SQL, (rs, n) -> new ReminderCandidate(rs.getLong("id"), rs.getLong("internship_id"),
                rs.getLong("intern_id"), rs.getInt("questionnaire_only") == 1), clock.now().minusHours(1));
    }

    /**
     * Relance l'encadrant si elle est due (MeetingRules.reminderDue, heure du pays du stagiaire). Stage et dossier lus SANS
     * verrou d'abord, puis seule la réunion est verrouillée : le job ne prend qu'un verrou, il ne peut pas s'interbloquer avec
     * un retour (stagiaire → stage → réunion). Chaque tentative est notée, livrée ou non (l'échec se retente le lendemain).
     */
    public boolean remind(ReminderCandidate c) {
        Internship s = internshipRepo.findById(c.internshipId()).orElse(null);
        Intern intern = s == null ? null : internRepo.findById(c.internId()).orElse(null);
        if (intern == null || Boolean.TRUE.equals(intern.getArchived()) || s.getManualStatus() == InternshipManualStatus.CANCELLED) {
            return false;
        }
        InternshipMeeting m = meetingRepo.findByIdForUpdate(c.meetingId()).orElse(null);
        OffsetDateTime now = clock.now();
        if (m == null) return false;
        boolean questionnaireMissing = m.getFeedbackAt() != null && Boolean.TRUE.equals(m.getIsFinal())
                && questionnaires.supervisorAnswersMissing(s);
        if (!MeetingRules.reminderDue(m, now.toInstant(), clock.zone(intern.getPaysId()), questionnaireMissing)) return false;
        m.setLastReminderAt(now);
        m.setReminderCount(m.getReminderCount() == null ? 1 : m.getReminderCount() + 1);
        meetingRepo.save(m);
        notifier.reminder(intern, s, m);
        return true;
    }

    // ── Badge « retours attendus » de Mes stagiaires (batch, sans N+1) ──

    /**
     * Par stage : réunions terminées sans retour (non annulées), plus 1 si la réunion de clôture est commentée mais que le
     * questionnaire encadrant manque. Deux requêtes SQL + le contrôle groupé des questionnaires, quel que soit le nombre de stages.
     */
    @Transactional(readOnly = true)
    public Map<Long, Integer> pendingFeedbackCounts(List<Internship> internships) {
        if (internships == null || internships.isEmpty()) return Map.of();
        String ids = internships.stream().map(Internship::getId).filter(Objects::nonNull).distinct()
                .map(String::valueOf).collect(java.util.stream.Collectors.joining(","));   // identifiants Long seulement
        if (ids.isEmpty()) return Map.of();
        Map<Long, Integer> out = new HashMap<>();
        jdbc.query("SELECT internship_id, COUNT(*) AS n FROM dbo.internship_meetings WHERE internship_id IN (" + ids + ")"
                        + " AND status <> 'CANCELLED' AND feedback_at IS NULL AND end_at <= ? GROUP BY internship_id",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> out.merge(rs.getLong("internship_id"), rs.getInt("n"), Integer::sum),
                clock.now());
        Set<Long> finalCommented = new HashSet<>(jdbc.queryForList("SELECT DISTINCT internship_id FROM dbo.internship_meetings"
                + " WHERE internship_id IN (" + ids + ") AND is_final = 1 AND status <> 'CANCELLED' AND feedback_at IS NOT NULL", Long.class));
        if (!finalCommented.isEmpty()) {
            for (Long id : questionnaires.missingSupervisorAnswers(
                    internships.stream().filter(x -> finalCommented.contains(x.getId())).toList())) {
                out.merge(id, 1, Integer::sum);
            }
        }
        return out;
    }

    public static final String CALENDAR_SQL = """
            SELECT m.id, m.internship_id, m.start_at, m.end_at, m.is_final, m.status, m.join_url, s.reference,
                   CONCAT(i.first_name, ' ', i.last_name) AS intern_name, s.supervisor_user_id
            FROM dbo.internship_meetings m
            JOIN dbo.internships s ON s.id = m.internship_id
            JOIN dbo.interns i ON i.id = s.intern_id
            WHERE m.status <> 'CANCELLED' AND i.archived = 0
              AND (s.supervisor_user_id = ? OR m.organizer_user_id = ?)
              AND m.start_at < ? AND m.end_at > ?
            ORDER BY m.start_at, m.id""";

    /** Calendrier d'accueil du shell : les réunions où l'utilisateur est encadrant ou organisateur. Aucune permission. */
    @Transactional(readOnly = true)
    public List<MeetingCalendarItemDto> calendar(Long callerId, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) throw invalid("Période du calendrier invalide");
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > 62) throw invalid("Période du calendrier : 62 jours au plus");
        Instant now = clock.now().toInstant();
        OffsetDateTime upper = to.plusDays(2).atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime lower = from.minusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        return jdbc.query(CALENDAR_SQL, (rs, n) -> {
            InternshipMeeting m = InternshipMeeting.builder().status(MeetingStatus.valueOf(rs.getString("status")))
                    .startAt(rs.getObject("start_at", OffsetDateTime.class)).endAt(rs.getObject("end_at", OffsetDateTime.class)).build();
            return new MeetingCalendarItemDto(rs.getLong("id"), rs.getLong("internship_id"), rs.getString("intern_name"),
                    rs.getString("reference"), m.getStartAt(), m.getEndAt(), rs.getBoolean("is_final"),
                    MeetingRules.effectiveStatus(m, now), rs.getString("join_url"),
                    rs.getLong("supervisor_user_id") == callerId ? "SUPERVISOR" : "ORGANIZER");
        }, callerId, callerId, upper, lower);
    }

    // ── Internes ────────────────────────────────────────────────────────────

    record Ctx(Intern intern, Internship s) {}

    /** Stagiaire verrouillé PUIS stage verrouillé (même ordre que InternshipService), périmètre, droit, non archivé. */
    private Ctx lockForWrite(Long internshipId) {
        Long internId = internshipRepo.findInternIdById(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> internshipNotFound(internshipId));
        if (!access.inScope(intern.getPaysId())) throw internshipNotFound(internshipId);
        Internship s = internshipRepo.findByIdForUpdate(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        access.require(intern, InternAccess.MEETINGS);
        access.requireWritable(intern);
        return new Ctx(intern, s);
    }

    private static void requirePlannable(Internship s) {
        if (s.getManualStatus() == InternshipManualStatus.CANCELLED) throw transition("Stage annulé : aucune réunion ne peut être planifiée");
        if (Boolean.TRUE.equals(s.getClosed())) throw transition("Stage clôturé : aucune réunion ne peut être planifiée");
    }

    private static void checkSlot(ZonedDateTime z, Internship s, LocalDate until, Instant now) {
        String when = z.format(DATE_TIME_FR);
        if (!z.toInstant().isAfter(now)) throw invalid("La réunion du " + when + " est dans le passé");
        if (z.toLocalDate().isBefore(s.getStartDate())) {
            throw invalid("La réunion du " + when + " précède le début du stage (" + s.getStartDate().format(DATE_FR) + ")");
        }
        if (z.toLocalDate().isAfter(until)) {
            throw invalid("La réunion du " + when + " dépasse la fin du stage (" + until.format(DATE_FR) + ")");
        }
    }

    private List<InternshipMeeting> create(Long internshipId, Long planId, List<ZonedDateTime> starts, int duration, Long callerId) {
        int seq = meetingRepo.maxSeq(internshipId);
        List<InternshipMeeting> out = new ArrayList<>();
        for (ZonedDateTime z : starts) {
            OffsetDateTime start = z.toOffsetDateTime();
            out.add(meetingRepo.save(InternshipMeeting.builder().internshipId(internshipId).planId(planId).seq(++seq)
                    .startAt(start).endAt(start.plusMinutes(duration)).isFinal(false).status(MeetingStatus.PLANNED)
                    .organizerUserId(callerId).reminderCount(0).createdBy(callerId).build()));
        }
        return out;
    }

    private List<MeetingSync.GraphRef> cancelOne(InternshipMeeting m, Long callerId, String reason) {
        OffsetDateTime now = clock.now();
        m.setStatus(MeetingStatus.CANCELLED);
        m.setCancelledBy(callerId);
        m.setCancelledAt(now);
        m.setCancelReason(reason);
        m.setIsFinal(false);
        m.setUpdatedBy(callerId);
        m.setUpdatedAt(now);
        meetingRepo.save(m);
        return currentGraphRef(m.getId());
    }

    /**
     * Identifiant d'événement Teams ACTUEL, relu en base (jamais celui de l'entité, peut-être chargée avant la réponse
     * de Graph). UPDLOCK : si une poussée est en cours sur cette réunion, on attend qu'elle ait écrit son identifiant
     * — et une poussée qui suit verra la réunion annulée et ne créera rien.
     */
    public static final String GRAPH_REF_SQL =
            "SELECT graph_organizer_email, graph_event_id FROM dbo.internship_meetings WITH (UPDLOCK, ROWLOCK) WHERE id = ?";

    private List<MeetingSync.GraphRef> currentGraphRef(Long meetingId) {
        return jdbc.query(GRAPH_REF_SQL, (rs, n) -> new MeetingSync.GraphRef(rs.getString("graph_organizer_email"),
                        rs.getString("graph_event_id")), meetingId).stream()
                .filter(r -> r.eventId() != null && r.organizerEmail() != null).toList();
    }

    /** is_final = la dernière non annulée ; renvoie les réunions dont le drapeau a changé (titre Teams à refaire). */
    private List<Long> recomputeFinal(Long internshipId, Long callerId) {
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId);
        Long finalId = MeetingRules.finalId(all);
        List<Long> changed = new ArrayList<>();
        for (InternshipMeeting m : all) {
            boolean should = m.getId().equals(finalId);
            if (should != Boolean.TRUE.equals(m.getIsFinal())) {
                m.setIsFinal(should);
                m.setUpdatedBy(callerId);
                m.setUpdatedAt(clock.now());
                meetingRepo.save(m);
                if (m.getStatus() != MeetingStatus.CANCELLED) changed.add(m.getId());
            }
        }
        return changed;
    }

    private List<MeetingDto> dtos(Internship s, Intern intern) {
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(s.getId());
        boolean finalCommented = all.stream().anyMatch(m -> Boolean.TRUE.equals(m.getIsFinal()) && m.getFeedbackAt() != null);
        Map<Long, List<AnswerDto>> pv = questionnaires.meetingPvAnswers(all.stream().map(InternshipMeeting::getId).toList());
        return mapper.toDtos(all, s.effectiveEndDate(), clock.zone(intern.getPaysId()), clock.now().toInstant(),
                finalCommented && questionnaires.supervisorAnswersMissing(s), pv == null ? Map.of() : pv);
    }

    private String local(OffsetDateTime t, Intern intern) { return t.atZoneSameInstant(clock.zone(intern.getPaysId())).format(DATE_TIME_FR); }

    private static int duration(Integer minutes) {
        if (minutes == null || minutes < MeetingRules.MIN_DURATION || minutes > MeetingRules.MAX_DURATION) {
            throw invalid("Durée de la réunion : de " + MeetingRules.MIN_DURATION + " à " + MeetingRules.MAX_DURATION + " minutes");
        }
        return minutes;
    }

    private String toJson(List<ZonedDateTime> starts) {
        try { return json.writeValueAsString(starts.stream().map(z -> z.toOffsetDateTime().toString()).toList()); }
        catch (JsonProcessingException e) { throw new AppException(ErrorCode.INTERNAL_ERROR, "Dates libres illisibles"); }
    }

    private static String frequencyLabel(MeetingFrequency f) {
        return switch (f) {
            case WEEKLY -> "hebdomadaire"; case BIWEEKLY -> "toutes les deux semaines";
            case MONTHLY -> "mensuelle"; case CUSTOM -> "dates libres";
        };
    }

    static AppException invalid(String message) { return new AppException(ErrorCode.INTERN_MEETING_INVALID, message); }
    static AppException transition(String message) { return new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, message); }
    static AppException meetingNotFound(Long id) { return new AppException(ErrorCode.INTERN_MEETING_NOT_FOUND, "Réunion de suivi introuvable : id=" + id); }
    static AppException internshipNotFound(Long id) { return new AppException(ErrorCode.INTERNSHIP_NOT_FOUND, "Stage introuvable : id=" + id); }
}
