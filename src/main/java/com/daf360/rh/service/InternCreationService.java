package com.daf360.rh.service;

import com.daf360.rh.dto.internship.CreateInternRequest;
import com.daf360.rh.dto.internship.InternDossierDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * « Nouveau dossier stagiaire » : le dossier + son premier stage, puis — si l'e-mail professionnel est
 * saisi dans l'assistant — le profil collaborateur, sans passer par le bouton « Créer son profil ».
 *
 * Une seule transaction : un e-mail invalide ou déjà utilisé annule TOUT (pas de dossier créé à moitié
 * que la RH recréerait en doublon en corrigeant l'adresse). Sans e-mail, rien ne change : le bouton
 * reste dans le dossier pour plus tard.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class InternCreationService {

    private final InternshipService internships;
    private final InternProfileService profiles;

    public InternDossierDto create(CreateInternRequest req, Long callerId) {
        InternDossierDto dossier = internships.create(req, callerId);
        String email = req == null ? null : req.workEmail();
        if (email == null || email.isBlank()) return dossier;
        return profiles.createProfile(dossier.id(), email, callerId);
    }
}
