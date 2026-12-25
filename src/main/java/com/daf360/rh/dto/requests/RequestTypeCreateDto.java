package com.daf360.rh.dto.requests;

import com.daf360.rh.domain.enums.RequestAction;
import com.daf360.rh.domain.enums.RequestCategory;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.util.List;

@Data
public class RequestTypeCreateDto {

    @NotNull  private Long   paysId;

    @NotBlank @Size(max = 100)
    private String typeCode;

    @NotBlank @Size(max = 255)
    private String displayNameFr;

    @NotBlank @Size(max = 255)
    private String displayNameEn;

    @Size(max = 500) private String description;

    /** Optional. On update: null = untouched, blank = cleared. */
    @Size(max = 500) private String descriptionEn;

    @NotNull  private RequestCategory category;

    @Pattern(regexp = "L1|L2", message = "approval_level must be L1 or L2")
    private String approvalLevel;      // null: L1 on create, untouched on update

    @Min(1) @Max(30)
    private Integer defaultSlaDays;    // null: 2 on create, untouched on update

    @Size(max = 500) private String documentTemplateUrl;

    /** What accepting does. Null: default of the category on create, untouched on update. */
    private RequestAction acceptanceAction;

    /** Profile fields of UPDATE_PROFILE (codes of RequestField). Null = untouched. */
    private List<String> targetFields;
}
