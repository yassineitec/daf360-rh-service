package com.daf360.rh.common;

import java.util.List;

/**
 * Static catalog of all resolvable {{variable}} tokens for HR document templates.
 * Add new variables here and handle them in DocumentTemplateService.resolveContext().
 */
public final class DocumentVariableCatalog {

    private DocumentVariableCatalog() {}

    public record VariableDef(String key, String labelFr, String group) {}

    public static final List<VariableDef> ALL = List.of(
        // ── Employé ──────────────────────────────────────────────────────────
        new VariableDef("employee.fullName",                   "Nom complet",                       "Employé"),
        new VariableDef("employee.firstName",                  "Prénom",                            "Employé"),
        new VariableDef("employee.lastName",                   "Nom de famille",                    "Employé"),
        new VariableDef("employee.civilite",                   "Civilité (M. / Mme)",               "Employé"),
        new VariableDef("employee.cin",                        "N° CIN",                            "Employé"),
        new VariableDef("employee.cinCity",                    "Ville délivrance CIN",              "Employé"),
        new VariableDef("employee.cinDate",                    "Date délivrance CIN",               "Employé"),
        new VariableDef("employee.grade",                      "Grade",                             "Employé"),
        new VariableDef("employee.position",                   "Poste / Fonction",                  "Employé"),
        new VariableDef("employee.startDate",                  "Date d'embauche (jj mois aaaa)",    "Employé"),
        new VariableDef("employee.startDateMoisAn",            "Date d'embauche (mois + année)",    "Employé"),
        new VariableDef("employee.titularisationDate",         "Date de titularisation",            "Employé"),
        new VariableDef("employee.contractType",               "Type de contrat (code)",            "Employé"),
        new VariableDef("employee.contractDuration",           "Durée du contrat (libellé)",        "Employé"),
        new VariableDef("employee.salary",                     "Salaire net mensuel",               "Employé"),
        // "Brut" en apparence seulement : aucune donnee de salaire brut n'existe en base
        // (V24 a retire les tables de simulation paie), donc cette valeur EST le salaire
        // net annuel (salaire_net_rh x 12) -- ne pas l'utiliser pour afficher un montant
        // "brut" dans un nouveau modele. Preferer employee.salaireNetAnnuel.
        new VariableDef("employee.salaireBrutAnnuel",          "Salaire annuel estime (= net, historique)", "Employé"),
        new VariableDef("employee.salaireBrutAnnuelEnLettres", "Salaire annuel estimé (en lettres)", "Employé"),
        new VariableDef("employee.salaireNetAnnuel",           "Salaire net annuel",                "Employé"),
        new VariableDef("employee.bank",                       "Banque",                            "Employé"),
        new VariableDef("employee.rib",                        "RIB",                               "Employé"),
        new VariableDef("employee.iban",                       "IBAN",                              "Employé"),
        new VariableDef("employee.city",                       "Ville de l'entité",                 "Employé"),
        new VariableDef("employee.email",                      "Email MS365",                       "Employé"),
        // Modèles Word ARX (rh V152)
        new VariableDef("employee.civiliteLongue",             "Civilité (Monsieur / Madame)",      "Employé"),
        new VariableDef("employee.dePosition",                 "« de / d’ » + poste (élision)",     "Employé"),
        new VariableDef("employee.nationality",                "Nationalité",                       "Employé"),
        new VariableDef("employee.address",                    "Adresse personnelle",               "Employé"),
        new VariableDef("employee.birthDate",                  "Date de naissance",                 "Employé"),
        // Aucune colonne « lieu de naissance » dans le profil : reste « ________ » (à compléter).
        new VariableDef("employee.birthCity",                  "Lieu de naissance (non renseigné)", "Employé"),
        new VariableDef("employee.contractDurationLabel",      "Durée du contrat (indéterminée / déterminée)", "Employé"),
        new VariableDef("employee.salaireNetAnnuelEnLettres",  "Salaire net annuel (en lettres)",   "Employé"),

        // ── Entreprise / DG ───────────────────────────────────────────────────
        new VariableDef("company.name",                        "Nom de l'entreprise",               "Entreprise"),
        new VariableDef("company.dgName",                      "Nom du Directeur Général",          "Entreprise"),
        new VariableDef("company.dgTitle",                     "Titre du DG",                       "Entreprise"),
        new VariableDef("company.dgCin",                       "CIN du DG",                         "Entreprise"),
        new VariableDef("company.dgCinDate",                   "Date CIN du DG",                    "Entreprise"),
        new VariableDef("company.dgCinCity",                   "Ville CIN du DG",                   "Entreprise"),
        // Signataire du certificat de travail : clés GERANT_*, repli clé par clé sur DG_*.
        new VariableDef("company.gerantName",                  "Nom du gérant (repli DG)",          "Entreprise"),
        new VariableDef("company.gerantTitle",                 "Titre du gérant (repli DG)",        "Entreprise"),
        new VariableDef("company.gerantCin",                   "CIN du gérant (repli DG)",          "Entreprise"),
        new VariableDef("company.gerantCinDate",               "Date CIN du gérant (repli DG)",     "Entreprise"),
        new VariableDef("company.gerantCinCity",               "Ville CIN du gérant (repli DG)",    "Entreprise"),

        // ── Document ──────────────────────────────────────────────────────────
        new VariableDef("document.ref",                        "Référence du document",             "Document"),
        new VariableDef("document.verificationCode",           "Code de vérification",              "Document"),
        new VariableDef("document.date",                       "Date du document (jj mois aaaa)",   "Document"),

        // ── Avance sur salaire (contrat de dette, rh V128) ─────────────────────
        // Filled only when the contract is generated from an approved advance; the admin
        // preview shows sample values.
        new VariableDef("advance.grantedAmount",               "Montant accordé",                   "Avance sur salaire"),
        new VariableDef("advance.grantedAmountInWords",        "Montant accordé (en lettres)",      "Avance sur salaire"),
        new VariableDef("advance.currency",                    "Devise",                            "Avance sur salaire"),
        new VariableDef("advance.effectiveDate",               "Date d'effet",                      "Avance sur salaire"),
        new VariableDef("advance.installments",                "Nombre de mensualités",             "Avance sur salaire"),
        new VariableDef("advance.monthlyAmount",               "Montant d'une mensualité",          "Avance sur salaire"),
        new VariableDef("advance.firstDeductionMonth",         "Début du prélèvement (mois)",       "Avance sur salaire"),
        new VariableDef("advance.lastDeductionMonth",          "Dernière mensualité (mois)",        "Avance sur salaire"),
        new VariableDef("advance.scheduleTable",               "Échéancier (tableau)",              "Avance sur salaire"),

        // ── Compte rendu d'entretien (maquettes de catégorie ENTRETIEN, une par PV) ──
        // rows / avis / globalScore / validation arrivent déjà mis en forme (HTML) : le moteur
        // ne connaît ni boucle ni condition. company.dgName / dgTitle = signataire du pays.
        new VariableDef("interview.reference",                 "Référence (ARX-RH-REC-…)",          "Entretien"),
        new VariableDef("interview.year",                      "Année de l'entretien",              "Entretien"),
        new VariableDef("interview.candidate",                 "Candidat(e)",                       "Entretien"),
        new VariableDef("interview.posteVise",                 "Poste visé — niveau",               "Entretien"),
        new VariableDef("interview.type",                      "Type d'entretien",                  "Entretien"),
        new VariableDef("interview.evaluators",                "Évaluateur(s)",                     "Entretien"),
        new VariableDef("interview.dateLieu",                  "Date & lieu / modalité",            "Entretien"),
        new VariableDef("interview.rows",                      "Lignes du tableau d'évaluation (<tr>)", "Entretien"),
        new VariableDef("interview.avis",                      "Avis (3 cases, une cochée)",        "Entretien"),
        new VariableDef("interview.globalScore",               "Score global (vide sans note)",     "Entretien"),
        new VariableDef("interview.summary",                   "Synthèse du PV",                    "Entretien"),
        new VariableDef("interview.author",                    "Évaluateur auteur du PV",           "Entretien"),
        new VariableDef("interview.validation",                "Décision RH (vide si non validé)",  "Entretien"),

        // ── Date ──────────────────────────────────────────────────────────────
        new VariableDef("date.today",                          "Date du jour (jj/mm/aaaa)",         "Date"),
        new VariableDef("date.day",                            "Jour (numérique)",                  "Date"),
        new VariableDef("date.month",                          "Mois (numérique)",                  "Date"),
        new VariableDef("date.monthLabel",                     "Mois (libellé fr)",                 "Date"),
        new VariableDef("date.year",                           "Année",                             "Date")
    );
}
