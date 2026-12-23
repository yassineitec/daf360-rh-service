package com.daf360.rh.dto.internship;

import com.fasterxml.jackson.annotation.JsonCreator;

/**
 * Blocs A + B + C : stagiaire + premier stage. {@code workEmail} (facultatif) : e-mail professionnel ;
 * rempli, le profil collaborateur (compte + fiche + contrat Stage conventionné) est créé avec le dossier.
 */
public record CreateInternRequest(InternIdentityRequest intern, InternshipRequest internship, String workEmail) {

    @JsonCreator
    public CreateInternRequest {}

    /** Sans profil collaborateur. */
    public CreateInternRequest(InternIdentityRequest intern, InternshipRequest internship) {
        this(intern, internship, null);
    }
}
