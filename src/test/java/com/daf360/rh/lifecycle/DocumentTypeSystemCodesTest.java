package com.daf360.rh.lifecycle;

import com.daf360.rh.exception.BusinessRuleException;
import com.daf360.rh.service.document.DocumentTypeService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The document types the application files with cannot be deactivated. */
class DocumentTypeSystemCodesTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DocumentTypeService service = new DocumentTypeService(jdbc);

    @Test
    void signedContractType_cannotBeDeactivated() {
        when(jdbc.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(List.of("CONTRACT_SIGNED"));

        assertThatThrownBy(() -> service.deactivate(5L, 1L)).isInstanceOf(BusinessRuleException.class);
        assertThat(service.save(179L, "contract_signed", "Contrat signé", null, false, 1, 1L))
                .containsExactly("DOC_TYPE.SYSTEM");
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        // Labels stay editable.
        assertThat(service.save(179L, "CONTRACT_SIGNED", "Contrat signé (PDF)", null, true, 1, 1L)).isEmpty();
    }

    @Test
    void otherTypes_canBeDeactivated() {
        when(jdbc.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(List.of("CNSS"));
        service.deactivate(6L, 1L);
        assertThat(service.save(179L, "CNSS", "CNSS", null, false, 1, 1L)).isEmpty();
    }
}
