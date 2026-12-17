package com.daf360.rh.dto.internship;

/** Blocs A + B + C : stagiaire + premier stage. */
public record CreateInternRequest(InternIdentityRequest intern, InternshipRequest internship) {}
