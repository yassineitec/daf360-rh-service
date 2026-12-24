package com.daf360.rh.dto.requests;

/**
 * One profile field of a request, for the « ancienne valeur → nouvelle valeur » window (V167).
 * Bank values are masked for whoever may not read them ({@code masked}).
 *
 * @param current      value on the profile now — once decided, the value it had at the decision
 * @param requested    value the employee asked for; null when they only wrote a message
 * @param requestedRef its id when the field is a list (bank)
 * @param applied      value kept by HR; null until the first approval
 */
public record RequestFieldDto(String field, String current, String requested, String requestedRef,
                              String applied, String appliedRef, int maxLength, boolean sensitive,
                              boolean masked) {}
