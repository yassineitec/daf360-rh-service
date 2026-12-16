package com.daf360.rh.dto.mission;

import com.daf360.rh.domain.enums.MissionExpenseCategory;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One expense line as the screens read it. The stored file path is never exposed. */
@Data
public class MissionExpenseLineDto {
    private Long                   id;
    private MissionExpenseCategory category;
    private String                 description;
    private BigDecimal             amount;
    private LocalDate              expenseDate;
    private String                 comment;
    private String                 attachmentName;
    private boolean                hasAttachment;
}
