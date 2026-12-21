package com.daf360.rh.dto.internship;

/**
 * Réglages des stages. En écriture (PUT), un champ null n'est pas modifié.
 * teamsConfigured : lecture seule — identifiants Microsoft Graph présents sur le serveur.
 */
public record InternshipSettingsDto(Integer upcomingDays, Boolean teamsEnabled, Boolean teamsConfigured) {}
