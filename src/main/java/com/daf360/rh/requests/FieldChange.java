package com.daf360.rh.requests;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * One profile field of a request, as stored in employee_requests.field_changes (V167): what the
 * employee had and asked for, then what HR kept. Requested and applied are both kept because HR
 * may correct a value before accepting it.
 *
 * @param submittedBefore value on the profile when the request was filed
 * @param requested       value asked for, as people read it
 * @param requestedRef    the same for a list value: its id (bank)
 * @param before          value on the profile at the decision
 * @param applied         value kept by HR (written to the profile at the final approval)
 * @param appliedRef      its id, for a list value
 */
public record FieldChange(String field, String submittedBefore, String requested, String requestedRef,
                          String before, String applied, String appliedRef) {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static List<FieldChange> parse(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return JSON.readValue(json, new TypeReference<List<FieldChange>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("employee_requests.field_changes illisible", e);
        }
    }

    public static String write(List<FieldChange> changes) {
        if (changes == null || changes.isEmpty()) return null;
        try {
            return JSON.writeValueAsString(changes);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
