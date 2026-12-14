# Modèles PDF RH alignés sur les modèles Word ARX

Date : 2026-12-14 · Branche `feature/hr-word-templates` (local, non poussée) dans 3 worktrees :
`C:\Temp\rh-tpl` (daf360-rh-service), `C:\Temp\pdf-tpl` (pdf-service), `C:\Temp\sql-tpl` (daf360-sql).

Source : modèles Word fournis par l'utilisateur, extraits (non versionnés — ils contiennent des noms et
numéros de CIN réels) dans
`C:\Users\ITEC2\AppData\Local\Temp\claude\7c0d6717f464a694\2510d266-f6aa-4f79-aaa7-8670d205f18b\scratchpad\tpl_zip\Templates\`.

## Périmètre (décisions utilisateur)
| Word | Document de l'application | Stockage | Action |
|---|---|---|---|
| 07_Attestation_Non_Benefice_Pret_ARX | Attestation de non-bénéfice de prêt | `document_templates` (base RH, admin) | texte + mise en page du Word |
| 08_Attestation_de_Travail_ARX | Attestation de travail | `document_templates` | idem |
| 12_Attestation_de_Salaire_ARX | Attestation de salaire | `document_templates` | idem |
| 09_Contrat_Pret_Avance_Salaire_ARX_v7 | Contrat d'avance sur salaire (FR id 10015, EN id 10014) | `document_templates` | FR = Word v7 ; EN = traduction fidèle |
| 05_Solde_de_Tout_Compte_ARX | Reçu pour solde de tout compte | pdf-service `templates/arx/recu-solde-tout-compte.html` | refait selon le Word |
| 06_Certificat_de_Travail_ARX | **nouveau** Certificat de travail | pdf-service (nouveau template + route) | généré **en plus** de l'attestation de fin de contrat à la clôture du départ |

Hors périmètre : ordre de mission FR/EN, compte-rendu d'entretien, bordereau de transmission, contrat CDI
(plus tard), attestations de domiciliation / titularisation / lettre d'invitation (inchangées).

## Règles
- **Aucun nom de personne ni numéro de CIN en dur** dans les modèles, le code ou les scripts : les
  passages « Je soussigné(e) <nom>, CIN … délivrée à … le …, <fonction> » utilisent les variables de
  signataire. Les mentions de société (raison sociale, forme, capital, siège, RNE, activité) peuvent rester
  en texte dans les modèles Tunisie (pays 179) comme aujourd'hui, ou passer par des variables `company.*`
  si elles existent déjà.
- **Signataires configurables par pays** (table des paramètres clé/valeur lue par
  `PdfDocumentService.loadDgParameters`, requête `DG_SQL`) :
  - attestations (07, 08, 12), solde de tout compte (05), contrat d'avance (09) : signataire actuel `DG_*`
    (l'utilisateur y mettra la Responsable Administrative et Financière) ;
  - certificat de travail (06) : nouveau signataire `GERANT_NAME`, `GERANT_CIN`, `GERANT_CIN_CITY`,
    `GERANT_CIN_DATE`, `GERANT_TITLE` ; repli sur `DG_*` si une clé est vide/absente. Ces clés sont créées
    vides par script (pour les pays qui ont déjà des `DG_*`), à remplir par l'utilisateur dans l'admin.
- **Nouvelles variables** disponibles pour les modèles (dans `DocumentTemplateService` : liste des
  variables, contexte de rendu, contexte d'aperçu avec valeurs fictives entre crochets ; et dans les données
  envoyées à pdf-service par `PdfDocumentService` pour les modèles intégrés) :
  - `employee.nationality` (libellé FR de l'enum `Nationality` du profil),
  - `employee.address` (`EmployeeProfile.personalAddress`),
  - `employee.birthCity` / `employee.birthDate` (vérifier qu'elles sont bien remplies ; les ajouter au
    rendu des attestations si absentes),
  - `employee.salaireNetAnnuelEnLettres` (mêmes règles que `salaireBrutAnnuelEnLettres`, NumberToWordsFr),
  - `employee.contractDurationLabel` = « indéterminée » / « déterminée » selon le type de contrat,
  - solde / certificat (données du départ, déjà dans `OffboardingPdfData`) : date de début, date de fin,
    motif de fin (libellé FR : démission / licenciement / fin de contrat / …), montant net en chiffres et en
    lettres (NumberToWordsFr, « dinars tunisiens »), lignes du détail (libellé + montant).
- Les champs Word entre crochets (« [Nom et Prénom du Salarié] », « [Monsieur / Madame] », « [de / d’] »…)
  deviennent des variables ; « [de / d’] » se calcule (élision devant voyelle/h muet) ; la civilité vient de
  `employee.civilite`. Le Word 05 liste des lignes indicatives (congés, salaire du mois, prime) : le PDF
  affiche les **lignes réelles** du solde (`SettlementLine`).
- Mise en page : reprendre l'ordre, les titres, les tableaux et les blocs de signature du Word dans le
  gabarit existant du service PDF (en-tête/logo ARX, pied de page avec code de vérification) — ne pas
  dupliquer le pied de page société s'il est déjà fourni par le gabarit.
- Langue : FR. Le contrat d'avance a aussi sa version EN (id 10014).

## SQL (daf360-sql, `db-rh/migration/V152__hr_word_templates.sql`, ré-exécutable)
- Sauvegarde unique des lignes modifiées (`zz_bak_20261214_document_templates`).
- Mise à jour `html_content` + `variables` des modèles résolus par **pays + catégorie + nom** (jamais par id
  codé en dur ; `pays_id` résolu par `iso_code`), versions archivées dans `document_template_versions` si le
  service le fait déjà à chaque modification (reproduire ce comportement).
- Insertion des clés `GERANT_*` vides pour chaque pays ayant des clés `DG_*`.
- Appliqué en local avec `apply.ps1 -Db hr -Only V152__hr_word_templates.sql -EnvFile
  C:\Users\ITEC2\OneDrive\Documents\projects\.env.dev`.

## Code
- rh-service : variables (ci-dessus), `GERANT_*` + repli, génération du certificat de travail à la clôture
  du départ (même transaction/robustesse que l'attestation de fin de contrat : un échec du service PDF ne
  bloque pas la clôture), document enregistré comme les autres (`saveGeneratedDocument`, type
  `OFFBOARDING_WORK_CERTIFICATE`), visible là où l'attestation de fin de contrat l'est.
- pdf-service : `recu-solde-tout-compte.html` refait ; nouveau `certificat-travail.html` + route
  (même conventions que `attestation-fin-contrat`).

## Tests / vérification
- Tests unitaires rh-service (variables nouvelles, repli GERANT→DG, génération du certificat à la clôture).
- Rendu réel : générer chaque PDF (07, 08, 12, 09 FR/EN, 05, 06) pour un collaborateur de test en local
  (conteneurs reconstruits), convertir en images et comparer visuellement avec les Word.
