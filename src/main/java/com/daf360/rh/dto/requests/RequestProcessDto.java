package com.daf360.rh.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.Map;

@Data
public class RequestProcessDto {

    /** Accepted for older clients and ignored: the officer is the signed-in user. */
    private Long officerId;

    @NotBlank
    @Pattern(regexp = "APPROVED|REJECTED", message = "decision must be APPROVED or REJECTED")
    private String decision;

    /** Required to refuse, and to accept a request whose answer is written (REPLY). */
    @Size(max = 500)
    private String comment;

    /**
     * Values to write on the profile, by field code. Null = the values the employee asked for.
     * For the bank, the value is the bank's id.
     */
    private Map<String, String> changes;

    /** Language of a generated document: fr (default) or en. */
    @Pattern(regexp = "fr|en", message = "lang must be fr or en")
    private String lang;
}
