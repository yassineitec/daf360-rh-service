package com.daf360.rh.requests;

import com.daf360.rh.domain.RequestTypeCatalog;
import com.daf360.rh.domain.enums.RequestAction;
import com.daf360.rh.domain.enums.RequestCategory;
import com.daf360.rh.exception.AppException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

/** The administrator's settings: defaults, and the combinations refused. */
class RequestTypeRulesTest {

    private static RequestTypeCatalog type(String code, RequestCategory category, String level) {
        return RequestTypeCatalog.builder().typeCode(code).category(category).approvalLevel(level).build();
    }

    @Test
    void defaults_followCodeAndCategory() {
        assertThat(RequestTypeRules.fieldsOf(type("CHANGEMENT_TELEPHONE", RequestCategory.PERSONAL_DATA_CHANGE, "L1")))
                .containsExactly(RequestField.PERSONAL_PHONE);
        assertThat(RequestTypeRules.actionOf(type("ATTESTATION_CONGE", RequestCategory.DOCUMENT, "L1"))).isEqualTo(RequestAction.PROVIDE_DOCUMENT);
        assertThat(RequestTypeRules.actionOf(type("AUTRE", RequestCategory.OTHER, "L1"))).isEqualTo(RequestAction.REPLY);
        // Unknown personal-data type: nothing says which field, so HR answers.
        assertThat(RequestTypeRules.actionOf(type("PERSO", RequestCategory.PERSONAL_DATA_CHANGE, "L1"))).isEqualTo(RequestAction.REPLY);
    }

    @Test
    void bank_alwaysTwoApprovals() {
        assertThat(RequestTypeRules.needsSecondApproval(type("BANQUE", RequestCategory.BANK_DETAILS, "L1"))).isTrue();
        assertThatThrownBy(() -> RequestTypeRules.configure(type("BANQUE", RequestCategory.BANK_DETAILS, "L1"), null, null))
                .isInstanceOf(AppException.class).hasMessageContaining("deux validations");
    }

    @Test
    void configure_refusesUnknownEmptyOrMixedPhoto() {
        RequestTypeCatalog t = type("PERSO", RequestCategory.PERSONAL_DATA_CHANGE, "L1");
        for (List<String> fields : List.of(List.of("salaireNetRh"), List.<String>of(), List.of("photo"))) {
            assertThatThrownBy(() -> RequestTypeRules.configure(t, RequestAction.UPDATE_PROFILE, fields)).isInstanceOf(AppException.class);
        }
        assertThat(t.getAcceptanceAction()).isNull();
    }

    @Test
    void configure_storesTheChoice_andClearsFieldsOfOtherActions() {
        RequestTypeCatalog t = type("PERSO", RequestCategory.PERSONAL_DATA_CHANGE, "L1");
        RequestTypeRules.configure(t, RequestAction.UPDATE_PROFILE, List.of("personalPhone", "personalEmail"));
        assertThat(t.getTargetFields()).isEqualTo("personalPhone,personalEmail");
        RequestTypeRules.configure(t, null, null);   // an update that does not mention them
        assertThat(t.getTargetFields()).isEqualTo("personalPhone,personalEmail");
        RequestTypeRules.configure(t, RequestAction.REPLY, null);
        assertThat(t.getTargetFields()).isNull();
    }
}
