package com.daf360.rh.dto.requests;

import com.daf360.rh.domain.enums.RequestAction;
import com.daf360.rh.domain.enums.RequestCategory;
import lombok.Data;

import java.util.List;

@Data
public class RequestTypeResponseDto {
    private Long            id;
    private Long            paysId;
    private String          typeCode;
    private String          displayNameFr;
    private String          displayNameEn;
    private String          description;
    private String          descriptionEn;
    private RequestCategory category;
    private String          approvalLevel;
    private Integer         defaultSlaDays;
    private String          documentTemplateUrl;
    private Boolean         isActive;
    private RequestAction   acceptanceAction;
    /** Profile fields the type changes — the self-service form is built from them. */
    private List<String>    targetFields;
}
