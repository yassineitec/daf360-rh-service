package com.daf360.rh.dto.internship;

/** Pays proposable à la création, avec la devise de la gratification (InternshipCurrency, null si aucune). */
public record PaysOptionDto(Long id, String label, String currency) {}
