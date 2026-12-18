package com.daf360.rh.internship;

import com.daf360.rh.domain.InternQuestionSet;
import com.daf360.rh.domain.enums.QuestionAudience;
import com.daf360.rh.domain.enums.QuestionKind;
import com.daf360.rh.dto.internship.AnswerRequest;
import com.daf360.rh.dto.internship.QuestionDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

class QuestionnaireRulesTest {
    static final long PFE = 7L, SUMMER = 8L, DEV = 3L, FIN = 4L;
    static InternQuestionSet set(long id, Long type, Long dept) {
        return InternQuestionSet.builder().id(id).audience(QuestionAudience.SUPERVISOR).typeValueId(type).departmentId(dept).active(true).build();
    }
    static final List<InternQuestionSet> SETS = List.of(set(1, null, null), set(2, null, DEV), set(3, PFE, null), set(4, PFE, DEV),
            set(5, SUMMER, FIN));

    @Test void mostSpecific_typeAndDepartment_thenType_thenDepartment_thenAll() {
        assertThat(QuestionnaireRules.mostSpecific(SETS, PFE, DEV)).get().extracting(InternQuestionSet::getId).isEqualTo(4L);
        assertThat(QuestionnaireRules.mostSpecific(SETS, PFE, FIN)).get().extracting(InternQuestionSet::getId).isEqualTo(3L);
        assertThat(QuestionnaireRules.mostSpecific(SETS, SUMMER, DEV)).get().extracting(InternQuestionSet::getId).isEqualTo(2L);
        assertThat(QuestionnaireRules.mostSpecific(SETS, 99L, 98L)).get().extracting(InternQuestionSet::getId).isEqualTo(1L);
    }
    @Test void mostSpecific_neverPicksASetOfAnotherTypeOrDepartment() {
        assertThat(QuestionnaireRules.mostSpecific(List.of(set(5, SUMMER, FIN)), PFE, FIN)).isEmpty();
    }

    static final QuestionDto TXT = new QuestionDto(10L, 1, "Points forts", QuestionKind.TEXT, List.of(), true);
    static final QuestionDto RATE = new QuestionDto(11L, 2, "Autonomie", QuestionKind.RATING_1_5, List.of(), true);
    static final QuestionDto YN = new QuestionDto(12L, 3, "Recommanderiez-vous ?", QuestionKind.YES_NO, List.of(), true);
    static final QuestionDto CH = new QuestionDto(13L, 4, "Suite", QuestionKind.CHOICE, List.of("Embauche", "Aucune"), false);
    static final List<QuestionDto> QS = List.of(TXT, RATE, YN, CH);

    @Test void validAnswers_areTrimmedAndOptionalEmptyOnesSkipped() {
        var out = QuestionnaireRules.validate(QS, List.of(new AnswerRequest(10L, "  rigoureux ", null),
                new AnswerRequest(11L, null, 4), new AnswerRequest(12L, null, 0)));
        assertThat(out).extracting(QuestionnaireRules.Validated::text).containsExactly("rigoureux", null, null);
        assertThat(out).extracting(QuestionnaireRules.Validated::number).containsExactly(null, 4, 0);
    }
    @Test void missingRequiredAnswers_areListedByLabel() {
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, List.of(new AnswerRequest(11L, null, 3))))
                .isInstanceOf(AppException.class).hasMessageContaining("Points forts").hasMessageContaining("Recommanderiez-vous ?")
                .extracting("errorCode").isEqualTo(ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE);
    }
    @Test void outOfRangeValues_areRefused() {
        var base = List.of(new AnswerRequest(10L, "x", null), new AnswerRequest(12L, null, 1));
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, plus(base, new AnswerRequest(11L, null, 6))))
                .isInstanceOf(AppException.class);
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, List.of(new AnswerRequest(10L, "x", null),
                new AnswerRequest(11L, null, 3), new AnswerRequest(12L, null, 2)))).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, plus(plus(base, new AnswerRequest(11L, null, 3)),
                new AnswerRequest(13L, "Peut-être", null)))).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, List.of(new AnswerRequest(10L, "x".repeat(2001), null),
                new AnswerRequest(11L, null, 3), new AnswerRequest(12L, null, 1)))).isInstanceOf(AppException.class);
    }
    @Test void answerToAnUnknownQuestion_isRefused() {
        assertThatThrownBy(() -> QuestionnaireRules.validate(List.of(CH), List.of(new AnswerRequest(99L, "x", null))))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE);
    }
    @Test void noQuestions_noAnswers_isFine() {
        assertThat(QuestionnaireRules.validate(List.of(), null)).isEmpty();
    }
    static List<AnswerRequest> plus(List<AnswerRequest> l, AnswerRequest a) {
        var x = new java.util.ArrayList<>(l); x.add(a); return x;
    }
}
