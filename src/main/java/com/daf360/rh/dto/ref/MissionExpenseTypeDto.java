package com.daf360.rh.dto.ref;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * A mission expense type with its sub-expenses (Admin › Listes de référence, V156/V157).
 * Same base fields as {@link RefDataItemDto}, so the generic reference screens read it as is.
 */
@Data
@Builder
public class MissionExpenseTypeDto {
    private Long id;
    private String code;
    private String labelFr;
    private String labelEn;
    private Integer sortOrder;
    private Boolean isActive;
    /** In display order; deactivated ones only when the list asked for them. */
    private List<Sub> subcategories;

    @Data
    @Builder
    public static class Sub {
        private Long id;
        private String code;
        private String labelFr;
        private String labelEn;
        private Integer sortOrder;
        private Boolean isActive;
    }
}
