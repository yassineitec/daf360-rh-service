package com.daf360.rh.dto.mission;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One expense line as the screens read it. The stored file path is never exposed. */
@Data
public class MissionExpenseLineDto {
    private Long                   id;
    /** Code of the expense type (Admin › Listes de référence › Types de dépense mission). */
    private String                 category;
    /** Labels of that type, so every screen shows a type added after its release. */
    private String                 categoryLabelFr;
    private String                 categoryLabelEn;
    /** Optional sub-expense (Hébergement › Hôtel…) and its labels (V157). */
    private Long                   subcategoryId;
    private String                 subcategoryLabelFr;
    private String                 subcategoryLabelEn;
    private String                 description;
    private BigDecimal             amount;
    private LocalDate              expenseDate;
    private String                 comment;
    private String                 attachmentName;
    private boolean                hasAttachment;
}
