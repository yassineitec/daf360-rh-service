package com.daf360.rh.internship;

import com.daf360.rh.domain.InternQuestionSet;
import com.daf360.rh.dto.internship.AnswerRequest;
import com.daf360.rh.dto.internship.QuestionDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;

import java.util.*;

/**
 * Questionnaires (design V1.1 §3) — règles pures. Choix du jeu applicable : le plus spécifique (type + département,
 * puis type seul, puis département seul, puis « tous ») parmi les jeux actifs du public. Contrôle des réponses :
 * obligatoires présentes, note 1..5, oui / non = 1 / 0, choix dans la liste, texte ≤ {@value #TEXT_MAX}.
 */
public final class QuestionnaireRules {

    public static final int TEXT_MAX = 2000, LABEL_MAX = 500, SET_LABEL_MAX = 255, MAX_QUESTIONS = 50,
            MAX_CHOICES = 20, CHOICE_MAX = 200;

    private QuestionnaireRules() {}

    public record Validated(QuestionDto question, String text, Integer number) {}

    public static Optional<InternQuestionSet> mostSpecific(List<InternQuestionSet> activeSets, Long typeId, Long departmentId) {
        return activeSets.stream().filter(s -> rank(s, typeId, departmentId) >= 0)
                .max(Comparator.comparingInt((InternQuestionSet s) -> rank(s, typeId, departmentId))
                        .thenComparing(InternQuestionSet::getId));
    }

    /** 3 = type et département, 2 = type, 1 = département, 0 = tous ; -1 = ne s'applique pas. */
    static int rank(InternQuestionSet s, Long typeId, Long departmentId) {
        boolean typeOk = s.getTypeValueId() == null || s.getTypeValueId().equals(typeId);
        boolean deptOk = s.getDepartmentId() == null || s.getDepartmentId().equals(departmentId);
        if (!typeOk || !deptOk) return -1;
        return (s.getTypeValueId() != null ? 2 : 0) + (s.getDepartmentId() != null ? 1 : 0);
    }

    public static List<Validated> validate(List<QuestionDto> questions, List<AnswerRequest> answers) {
        Map<Long, QuestionDto> byId = new HashMap<>();
        questions.forEach(q -> byId.put(q.id(), q));
        Map<Long, AnswerRequest> given = new HashMap<>();
        for (AnswerRequest a : answers == null ? List.<AnswerRequest>of() : answers) {
            if (a == null) continue;
            if (a.questionId() == null || !byId.containsKey(a.questionId())) {
                throw incomplete("Réponse à une question qui n'appartient pas à ce questionnaire");
            }
            given.put(a.questionId(), a);
        }
        List<Validated> out = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (QuestionDto q : questions) {
            AnswerRequest a = given.get(q.id());
            String text = null;
            Integer number = null;
            if (a != null) {
                switch (q.kind()) {
                    case TEXT -> {
                        text = trim(a.text());
                        if (text != null && text.length() > TEXT_MAX) throw incomplete("« " + q.label() + " » : " + TEXT_MAX + " caractères au plus");
                    }
                    case CHOICE -> {
                        text = trim(a.text());
                        if (text != null && !q.choices().contains(text)) throw incomplete("« " + q.label() + " » : choix invalide");
                    }
                    case RATING_1_5 -> {
                        number = a.number();
                        if (number != null && (number < 1 || number > 5)) throw incomplete("« " + q.label() + " » : note de 1 à 5");
                    }
                    case YES_NO -> {
                        number = a.number();
                        if (number != null && number != 0 && number != 1) throw incomplete("« " + q.label() + " » : oui ou non");
                    }
                }
            }
            if (text == null && number == null) {
                if (q.required()) missing.add(q.label());
                continue;
            }
            out.add(new Validated(q, text, number));
        }
        if (!missing.isEmpty()) throw incomplete("Réponses obligatoires manquantes : " + String.join(" ; ", missing));
        return out;
    }

    private static String trim(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private static AppException incomplete(String m) { return new AppException(ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE, m); }
}
