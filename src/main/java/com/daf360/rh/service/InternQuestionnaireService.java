package com.daf360.rh.service;

import com.daf360.rh.domain.*;
import com.daf360.rh.domain.enums.QuestionAudience;
import com.daf360.rh.domain.enums.QuestionKind;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.InternAccess;
import com.daf360.rh.internship.InternLookups;
import com.daf360.rh.internship.InternshipClock;
import com.daf360.rh.internship.QuestionnaireRules;
import com.daf360.rh.repository.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Questionnaires des stages (design V1.1 §3) : jeux de questions configurables par public (encadrant / RH), type de
 * stage et département (administration, ADMIN_LISTS vérifié par le contrôleur — les jeux sont globaux) ; choix du jeu
 * applicable (le plus spécifique) ; réponses de l'encadrant (PV de chaque réunion, réunion de clôture) et du RH (clôture du stage).
 * Libellé, type et ordre des questions sont copiés dans les réponses : modifier ou supprimer un jeu les garde lisibles.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class InternQuestionnaireService {

    public static final String TYPE_SQL = """
            SELECT COUNT(*) FROM dbo.configurable_list_values v
            JOIN dbo.configurable_list_types t ON t.id = v.list_type_id
            WHERE v.id = ? AND t.code = 'INTERNSHIP_TYPE'""";
    public static final String DEPT_SQL = "SELECT COUNT(*) FROM dbo.departments WHERE id = ?";
    /** « Département — Pays » pour l'administration (les départements sont par pays). */
    static final String DEPT_LABELS_SQL = """
            SELECT d.id, CONCAT(d.label_fr, ' — ', COALESCE(p.french_label, '?')) AS label
            FROM dbo.departments d LEFT JOIN dbo.pays p ON p.id = d.pays_id WHERE d.id IN (%s)""";
    static final int CHUNK = 1000;

    private final InternQuestionSetRepository setRepo;
    private final InternQuestionRepository questionRepo;
    private final InternQuestionAnswerRepository answerRepo;
    private final InternRepository internRepo;
    private final InternshipRepository internshipRepo;
    private final InternAccess access;
    private final InternLookups lookups;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final InternshipClock clock;

    // ── Administration ──────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<QuestionSetDto> listSets() {
        return toDtos(setRepo.findAllByOrderByAudienceAscLabelAscIdAsc());
    }

    public QuestionSetDto create(QuestionSetRequest req, Long callerId) {
        Clean c = clean(req);
        assertNoActiveTwin(c, null);
        InternQuestionSet set = saveSet(InternQuestionSet.builder().audience(c.audience()).typeValueId(c.typeId())
                .departmentId(c.departmentId()).label(c.label()).active(c.active()).createdBy(callerId).build());
        saveQuestions(set.getId(), c.questions());
        return one(set);
    }

    public QuestionSetDto update(Long id, QuestionSetRequest req, Long callerId) {
        InternQuestionSet set = setRepo.findById(id).orElseThrow(() -> setNotFound(id));
        Clean c = clean(req);
        assertNoActiveTwin(c, id);
        set.setAudience(c.audience());
        set.setTypeValueId(c.typeId());
        set.setDepartmentId(c.departmentId());
        set.setLabel(c.label());
        set.setActive(c.active());
        set.setUpdatedBy(callerId);
        set.setUpdatedAt(clock.now());
        saveSet(set);
        questionRepo.deleteBySetId(id);              // les réponses déjà données gardent leur copie (FK ON DELETE SET NULL)
        saveQuestions(id, c.questions());
        return one(set);
    }

    public void delete(Long id) {
        if (!setRepo.existsById(id)) throw setNotFound(id);
        setRepo.deleteById(id);                      // questions en cascade (V157), réponses conservées
    }

    // ── Questionnaire applicable ────────────────────────────────────────────

    @Transactional(readOnly = true)
    public QuestionnaireDto applicable(QuestionAudience audience, Long typeId, Long departmentId) {
        return QuestionnaireRules.mostSpecific(setRepo.findByAudienceAndActiveTrue(audience), typeId, departmentId)
                .map(s -> new QuestionnaireDto(s.getId(), s.getLabel(), audience, questions(s.getId())))
                .orElse(QuestionnaireDto.none(audience));
    }

    /** GET /internships/{id}/hr-questionnaire — RH_MANAGE_INTERNS + périmètre. */
    @Transactional(readOnly = true)
    public QuestionnaireDto hrQuestionnaire(Long internshipId) {
        Internship s = internshipRepo.findById(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern i = internRepo.findById(s.getInternId()).orElseThrow(() -> internshipNotFound(internshipId));
        access.require(i, InternAccess.MANAGE);
        return applicable(QuestionAudience.HR, s.getTypeValueId(), s.getDepartmentId());
    }

    /** Clôture : contrôle puis REMPLACE les réponses RH ; false = aucun questionnaire RH applicable (rien n'est touché). */
    public boolean saveHrAnswers(Internship s, List<AnswerRequest> answers, Long callerId) {
        QuestionnaireDto q = applicable(QuestionAudience.HR, s.getTypeValueId(), s.getDepartmentId());
        if (q.setId() == null) return false;
        List<QuestionnaireRules.Validated> ok = QuestionnaireRules.validate(q.questions(), answers);   // avant toute écriture
        answerRepo.deleteByInternshipIdAndAudience(s.getId(), QuestionAudience.HR);
        store(s.getId(), QuestionAudience.HR, null, ok, callerId);
        return true;
    }

    /**
     * Retour sur la réunion de clôture : questionnaire encadrant (s'il en existe un), rattaché à la réunion. Contrôle puis
     * REMPLACE les réponses encadrant du stage (jamais de doublon si la réunion de clôture a changé entre-temps).
     */
    public void saveSupervisorAnswers(Internship s, InternshipMeeting m, List<AnswerRequest> answers, Long callerId) {
        QuestionnaireDto q = applicable(QuestionAudience.SUPERVISOR, s.getTypeValueId(), s.getDepartmentId());
        if (q.setId() == null) return;
        List<QuestionnaireRules.Validated> ok = QuestionnaireRules.validate(q.questions(), answers);   // avant toute écriture
        answerRepo.deleteByInternshipIdAndAudience(s.getId(), QuestionAudience.SUPERVISOR);
        store(s.getId(), QuestionAudience.SUPERVISOR, m.getId(), ok, callerId);
    }

    /**
     * PV d'une réunion de suivi (V160) : questionnaire « PV de réunion » applicable (s'il en existe un), rattaché à la
     * réunion. Contrôle puis REMPLACE les réponses PV de cette réunion ; aucun questionnaire actif = rien à enregistrer.
     */
    public void saveMeetingAnswers(Internship s, InternshipMeeting m, List<AnswerRequest> answers, Long callerId) {
        QuestionnaireDto q = applicable(QuestionAudience.MEETING, s.getTypeValueId(), s.getDepartmentId());
        if (q.setId() == null) return;
        List<QuestionnaireRules.Validated> ok = QuestionnaireRules.validate(q.questions(), answers);   // avant toute écriture
        answerRepo.deleteByMeetingIdAndAudience(m.getId(), QuestionAudience.MEETING);
        store(s.getId(), QuestionAudience.MEETING, m.getId(), ok, callerId);
    }

    /** Réponses « PV de réunion » par réunion, pour MeetingDto.pvAnswers — une requête quel que soit le nombre de réunions. */
    @Transactional(readOnly = true)
    public Map<Long, List<AnswerDto>> meetingPvAnswers(Collection<Long> meetingIds) {
        if (meetingIds == null || meetingIds.isEmpty()) return Map.of();
        List<InternQuestionAnswer> all = answerRepo.findByMeetingIdInOrderBySortOrderAscIdAsc(meetingIds).stream()
                .filter(a -> a.getAudience() == QuestionAudience.MEETING).toList();
        if (all.isEmpty()) return Map.of();
        Map<Long, String> names = lookups.userNames(all.stream().map(InternQuestionAnswer::getAnsweredBy).filter(Objects::nonNull)
                .collect(Collectors.toSet()));
        Map<Long, List<AnswerDto>> out = new HashMap<>();
        for (InternQuestionAnswer a : all) out.computeIfAbsent(a.getMeetingId(), k -> new ArrayList<>()).add(answerDto(a, names));
        return out;
    }

    /** Pour le compte rendu PDF : réponses PV de la réunion, puis celles du questionnaire de clôture (même réunion). */
    @Transactional(readOnly = true)
    public List<InternQuestionAnswer> answersOfMeeting(Long meetingId) {
        List<InternQuestionAnswer> all = answerRepo.findByMeetingIdInOrderBySortOrderAscIdAsc(List.of(meetingId));
        List<InternQuestionAnswer> out = new ArrayList<>(all.stream().filter(a -> a.getAudience() == QuestionAudience.MEETING).toList());
        out.addAll(all.stream().filter(a -> a.getAudience() == QuestionAudience.SUPERVISOR).toList());
        return out;
    }

    /** Questionnaire encadrant dû et pas encore rempli pour ce stage (voir {@link #missingSupervisorAnswers}). */
    @Transactional(readOnly = true)
    public boolean supervisorAnswersMissing(Internship s) {
        return missingSupervisorAnswers(List.of(s)).contains(s.getId());
    }

    /**
     * Parmi ces stages, ceux dont le questionnaire encadrant applicable (le plus spécifique) a au moins une question
     * obligatoire et n'a encore aucune réponse. Trois requêtes quel que soit le nombre de stages.
     */
    @Transactional(readOnly = true)
    public Set<Long> missingSupervisorAnswers(Collection<Internship> internships) {
        if (internships == null || internships.isEmpty()) return Set.of();
        List<InternQuestionSet> sets = setRepo.findByAudienceAndActiveTrue(QuestionAudience.SUPERVISOR);
        if (sets.isEmpty()) return Set.of();
        Set<Long> withRequired = questionRepo.findBySetIdInOrderBySetIdAscSortOrderAscIdAsc(
                        sets.stream().map(InternQuestionSet::getId).toList()).stream()
                .filter(q -> Boolean.TRUE.equals(q.getRequired())).map(InternQuestion::getSetId).collect(Collectors.toSet());
        List<Internship> due = internships.stream().filter(s -> QuestionnaireRules.mostSpecific(sets, s.getTypeValueId(), s.getDepartmentId())
                .map(x -> withRequired.contains(x.getId())).orElse(false)).toList();
        if (due.isEmpty()) return Set.of();
        Set<Long> answered = new HashSet<>(answerRepo.findInternshipIdsWithAnswers(
                due.stream().map(Internship::getId).toList(), QuestionAudience.SUPERVISOR));
        return due.stream().map(Internship::getId).filter(id -> !answered.contains(id)).collect(Collectors.toSet());
    }

    /** GET /internships/{id}/questionnaires — lecture RH + périmètre : réponses encadrant puis RH. */
    @Transactional(readOnly = true)
    public InternshipQuestionnairesDto answers(Long internshipId) {
        Internship s = internshipRepo.findById(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern i = internRepo.findById(s.getInternId()).orElseThrow(() -> internshipNotFound(internshipId));
        access.requireRead(i);
        List<InternQuestionAnswer> all = answerRepo.findByInternshipIdOrderByAudienceAscSortOrderAscIdAsc(internshipId);
        Set<Long> ids = all.stream().map(InternQuestionAnswer::getAnsweredBy).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = ids.isEmpty() ? Map.of() : lookups.userNames(ids);
        Comparator<InternQuestionAnswer> order = Comparator.comparing(InternQuestionAnswer::getSortOrder)
                .thenComparing(InternQuestionAnswer::getId);
        return new InternshipQuestionnairesDto(
                all.stream().filter(a -> a.getAudience() == QuestionAudience.SUPERVISOR).sorted(order).map(a -> answerDto(a, names)).toList(),
                all.stream().filter(a -> a.getAudience() == QuestionAudience.HR).sorted(order).map(a -> answerDto(a, names)).toList());
    }

    // ── Internes ────────────────────────────────────────────────────────────

    record CleanQuestion(String label, QuestionKind kind, List<String> choices, boolean required) {}

    record Clean(QuestionAudience audience, Long typeId, Long departmentId, String label, boolean active,
                 List<CleanQuestion> questions) {}

    private Clean clean(QuestionSetRequest req) {
        if (req == null) throw invalid("Questionnaire obligatoire");
        if (req.audience() == null) throw invalid("Public du questionnaire obligatoire (PV de réunion, encadrant ou RH)");
        String label = trim(req.label());
        if (label == null) throw invalid("Libellé du questionnaire obligatoire");
        if (label.length() > QuestionnaireRules.SET_LABEL_MAX) {
            throw invalid("Libellé du questionnaire : " + QuestionnaireRules.SET_LABEL_MAX + " caractères au plus");
        }
        if (req.typeId() != null && count(TYPE_SQL, req.typeId()) == 0) throw invalid("Type de stage inconnu : id=" + req.typeId());
        if (req.departmentId() != null && count(DEPT_SQL, req.departmentId()) == 0) {
            throw invalid("Département inconnu : id=" + req.departmentId());
        }
        List<QuestionRequest> qs = req.questions() == null ? List.of() : req.questions();
        if (qs.isEmpty()) throw invalid("Au moins une question");
        if (qs.size() > QuestionnaireRules.MAX_QUESTIONS) throw invalid(QuestionnaireRules.MAX_QUESTIONS + " questions au plus");
        List<CleanQuestion> out = new ArrayList<>();
        for (int k = 0; k < qs.size(); k++) {
            String where = "Question " + (k + 1) + " : ";
            QuestionRequest q = qs.get(k);
            if (q == null) throw invalid(where + "vide");
            String ql = trim(q.label());
            if (ql == null) throw invalid(where + "libellé obligatoire");
            if (ql.length() > QuestionnaireRules.LABEL_MAX) throw invalid(where + QuestionnaireRules.LABEL_MAX + " caractères au plus");
            if (q.kind() == null) throw invalid(where + "type obligatoire");
            List<String> choices = null;
            if (q.kind() == QuestionKind.CHOICE) {
                List<String> raw = q.choices() == null ? List.of() : q.choices();
                if (raw.size() < 2 || raw.size() > QuestionnaireRules.MAX_CHOICES) {
                    throw invalid(where + "de 2 à " + QuestionnaireRules.MAX_CHOICES + " choix");
                }
                choices = new ArrayList<>();
                for (String c : raw) {
                    String t = trim(c);
                    if (t == null) throw invalid(where + "choix vide");
                    if (t.length() > QuestionnaireRules.CHOICE_MAX) throw invalid(where + "choix de " + QuestionnaireRules.CHOICE_MAX + " caractères au plus");
                    if (choices.contains(t)) throw invalid(where + "choix en double « " + t + " »");
                    choices.add(t);
                }
            }
            out.add(new CleanQuestion(ql, q.kind(), choices, q.required() == null || q.required()));
        }
        return new Clean(req.audience(), req.typeId(), req.departmentId(), label, req.active() == null || req.active(), out);
    }

    /** L'index unique filtré de V157 tranche les créations simultanées : sa violation devient un 409 métier. */
    private InternQuestionSet saveSet(InternQuestionSet set) {
        try {
            return setRepo.saveAndFlush(set);
        } catch (DataIntegrityViolationException e) {
            throw conflict();
        }
    }

    private static AppException conflict() {
        return new AppException(ErrorCode.INTERN_QUESTION_SET_CONFLICT,
                "Un questionnaire actif existe déjà pour ce public, ce type de stage et ce département : désactivez-le d'abord");
    }

    private void assertNoActiveTwin(Clean c, Long excludeId) {
        if (!c.active()) return;
        boolean twin = setRepo.findByAudienceAndActiveTrue(c.audience()).stream()
                .anyMatch(s -> !Objects.equals(s.getId(), excludeId)
                        && Objects.equals(s.getTypeValueId(), c.typeId()) && Objects.equals(s.getDepartmentId(), c.departmentId()));
        if (twin) throw conflict();
    }

    private void saveQuestions(Long setId, List<CleanQuestion> qs) {
        int order = 0;
        for (CleanQuestion q : qs) {
            questionRepo.save(InternQuestion.builder().setId(setId).sortOrder(++order).label(q.label()).kind(q.kind())
                    .choices(q.choices() == null ? null : toJson(q.choices())).required(q.required()).build());
        }
    }

    private void store(Long internshipId, QuestionAudience audience, Long meetingId, List<QuestionnaireRules.Validated> ok,
                       Long callerId) {
        for (QuestionnaireRules.Validated v : ok) {
            answerRepo.save(InternQuestionAnswer.builder().internshipId(internshipId).audience(audience).meetingId(meetingId)
                    .questionId(v.question().id()).questionLabel(v.question().label()).kind(v.question().kind())
                    .sortOrder(v.question().order()).answerText(v.text()).answerNumber(v.number()).answeredBy(callerId).build());
        }
    }

    private List<QuestionDto> questions(Long setId) {
        return questionRepo.findBySetIdOrderBySortOrderAscIdAsc(setId).stream().map(this::questionDto).toList();
    }

    private QuestionDto questionDto(InternQuestion q) {
        return new QuestionDto(q.getId(), q.getSortOrder() == null ? 0 : q.getSortOrder(), q.getLabel(), q.getKind(),
                fromJson(q.getChoices()), Boolean.TRUE.equals(q.getRequired()));
    }

    private QuestionSetDto one(InternQuestionSet set) { return toDtos(List.of(set)).get(0); }

    private List<QuestionSetDto> toDtos(List<InternQuestionSet> sets) {
        if (sets.isEmpty()) return List.of();
        List<Long> ids = sets.stream().map(InternQuestionSet::getId).toList();
        Map<Long, List<QuestionDto>> bySet = new HashMap<>();
        for (InternQuestion q : questionRepo.findBySetIdInOrderBySetIdAscSortOrderAscIdAsc(ids)) {
            bySet.computeIfAbsent(q.getSetId(), k -> new ArrayList<>()).add(questionDto(q));
        }
        Map<Long, String> types = lookups.listLabels(sets.stream().map(InternQuestionSet::getTypeValueId).filter(Objects::nonNull).toList());
        Map<Long, String> depts = departmentLabels(sets.stream().map(InternQuestionSet::getDepartmentId).filter(Objects::nonNull).toList());
        Map<Long, String> users = lookups.userNames(sets.stream().map(s -> s.getUpdatedBy() != null ? s.getUpdatedBy() : s.getCreatedBy())
                .filter(Objects::nonNull).toList());
        return sets.stream().map(s -> new QuestionSetDto(s.getId(), s.getAudience(), s.getTypeValueId(), get(types, s.getTypeValueId()),
                s.getDepartmentId(), get(depts, s.getDepartmentId()), s.getLabel(), Boolean.TRUE.equals(s.getActive()),
                bySet.getOrDefault(s.getId(), List.of()),
                get(users, s.getUpdatedBy() != null ? s.getUpdatedBy() : s.getCreatedBy()),
                s.getUpdatedAt() != null ? s.getUpdatedAt() : s.getCreatedAt())).toList();
    }

    private Map<Long, String> departmentLabels(List<Long> ids) {
        Map<Long, String> out = new HashMap<>();
        List<Long> all = ids.stream().distinct().toList();
        for (int k = 0; k < all.size(); k += CHUNK) {
            List<Long> chunk = all.subList(k, Math.min(k + CHUNK, all.size()));
            String marks = chunk.stream().map(x -> "?").collect(Collectors.joining(","));
            jdbc.query(DEPT_LABELS_SQL.formatted(marks),
                    (RowCallbackHandler) rs -> out.put(rs.getLong("id"), rs.getString("label")), chunk.toArray());
        }
        return out;
    }

    private static AnswerDto answerDto(InternQuestionAnswer a, Map<Long, String> names) {
        return new AnswerDto(a.getQuestionId(), a.getQuestionLabel(), a.getKind(), a.getSortOrder() == null ? 0 : a.getSortOrder(),
                a.getAnswerText(), a.getAnswerNumber(), a.getMeetingId(), get(names, a.getAnsweredBy()), a.getAnsweredAt());
    }

    private int count(String sql, Long id) {
        Integer n = jdbc.queryForObject(sql, Integer.class, id);
        return n == null ? 0 : n;
    }

    private String toJson(List<String> choices) {
        try { return json.writeValueAsString(choices); }
        catch (JsonProcessingException e) { throw new AppException(ErrorCode.INTERNAL_ERROR, "Choix illisibles"); }
    }

    private List<String> fromJson(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try { return json.readValue(raw, new TypeReference<List<String>>() {}); }
        catch (JsonProcessingException e) { return List.of(); }
    }

    private static String get(Map<Long, String> m, Long id) { return id == null ? null : m.get(id); }

    private static String trim(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    static AppException invalid(String message) { return new AppException(ErrorCode.INTERN_QUESTION_SET_INVALID, message); }
    static AppException setNotFound(Long id) { return new AppException(ErrorCode.INTERN_QUESTION_SET_NOT_FOUND, "Questionnaire introuvable : id=" + id); }
    static AppException internshipNotFound(Long id) { return new AppException(ErrorCode.INTERNSHIP_NOT_FOUND, "Stage introuvable : id=" + id); }
}
