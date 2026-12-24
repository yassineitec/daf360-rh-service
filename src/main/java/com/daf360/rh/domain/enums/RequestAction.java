package com.daf360.rh.domain.enums;

/**
 * What accepting a request does (request_type_catalog.acceptance_action, V167). Chosen per
 * country and type in Administration RH › Types de demande.
 */
public enum RequestAction {
    /** The accepted values are written to the employee's profile. */
    UPDATE_PROFILE,
    /** A PDF is generated or uploaded: the request closes only once it exists. */
    PROVIDE_DOCUMENT,
    /** A written answer, with an optional PDF. */
    REPLY
}
