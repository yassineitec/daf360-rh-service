# Compte rendu d'entretien (PDF) — modèle Word ARX 03

Date : 2026-12-15 · Branche `feature/hr-word-templates` (local, non poussée) dans les worktrees
`C:\Temp\rh-tpl` (daf360-rh-service), `C:\Temp\pdf-tpl` (pdf-service), `C:\Temp\rhf-tpl` (daf360-rh-frontend).
Suite de `2026-12-14-hr-word-templates-design.md` (même charte ARX : `services/charte.js`, en-tête/pied natifs).

Source visuelle : `03_*.docx` du zip des modèles (non versionné — il contient des noms réels ; aucun nom de
personne ne doit être recopié dans le code, les modèles ou les tests).

## Décisions utilisateur
1. **Un PDF par PV** (`candidate_interview_reports`), donc un par évaluateur.
2. Les grilles fixes du Word (sections 2 à 4 : compétences métier, potentiel, motivation) sont **remplacées par les
   questions définies** pour le type d'entretien (réponses du PV, `candidate_interview_report_answers`).
3. On garde **la structure du Word** (titre, sections numérotées, tableau 3 colonnes, synthèse, signatures), seul le
   contenu vient du système.
4. Le PDF est **disponible dès que le PV est soumis** ; le bloc de validation RH se remplit une fois l'entretien validé.

## Contenu du PDF
- **En-tête** (charte) : « Réf. : ARX-RH-REC-<année de l'entretien>-<id entretien sur 3 chiffres min.>-<rang du PV> »
  et « Direction des Ressources Humaines — ARX ». Rang du PV = position du PV par date de soumission (1, 2, …).
- **Pied** (charte) : « Document confidentiel — Propriété exclusive de ARX Smart Minds — <année> » (Word strict, pas de
  numéro de page ni de code de vérification).
- **Titre** : « COMPTE-RENDU D'ENTRETIEN & GRILLE D'ÉVALUATION », sous-titre « Processus de Recrutement & Sélection
  des Talents — ARX Smart Minds ».
- **1. Informations Générales** (tableau 2 colonnes comme le Word) :
  - Candidat(e) : prénom + nom ;
  - Poste visé : `appliedPosition` — Niveau : libellé de `appliedGrade` (ligne « Niveau » omise si absent) ;
  - Type d'entretien : nom FR du type ;
  - Évaluateur(s) : noms du panel (`effectivePanel`) ;
  - Date & Lieu / Modalité : « Le <jj/mm/aaaa à HH:mm> — <lieu> », « Visioconférence » si lien Teams et lieu vide.
- **2. Évaluation** : un seul tableau, colonnes « CRITÈRES D'ÉVALUATION | SCORE | OBSERVATIONS & FAITS
  MARQUANTS », une ligne par réponse du PV triée par `question_order` :
  - libellé = `question_label` (FR), aide non affichée ;
  - RATING → Score « <valeur> / <rating_max> » (valeur sans décimales inutiles), Observations vide ;
  - TEXT → Score « — », Observations = texte ;
  - SELECT / MULTI_SELECT → Score « — », Observations = option(s) choisie(s), séparées par des virgules ;
  - réponse vide → « — ».
  Aucune réponse → une ligne « Aucune question n'a été renseignée pour cet entretien. »
- **3. Synthèse & Décision du Recruteur** :
  - AVIS DU RECRUTEUR : ☐/☒ Retenir (FAVORABLE) · Dossier en attente (RESERVED) · Non retenu (UNFAVORABLE) ;
  - SCORE GLOBAL : somme des notes RATING / somme des `rating_max` (arrondi 1 décimale, sans décimale si entier) ;
    ligne masquée s'il n'y a aucune question notée ;
  - Commentaire synthétique & prochaines étapes : `summary` du PV.
- **Signatures** (2 colonnes, comme le Word) :
  - « Signature de l'Évaluateur / Consultant » : nom de l'auteur du PV ;
  - « Validation Direction Administrative & RH » : signataire `DG_NAME` / `DG_TITLE` du pays du candidat (écran
    « Signataires des documents », repli « ________ ») ; si l'entretien est validé, mention « Décision : Validé /
    Non validé — le <date> » et le commentaire de validation s'il existe ; sinon bloc vide à signer.

## Accès et déclenchement
- `GET /api/hr/candidates/{candidateId}/interviews/{interviewId}/reports/{reportId}/pdf` → `application/pdf`
  (nom de fichier `compte-rendu-entretien-<interviewId>-<rang>.pdf`).
- Contrôles (mêmes règles que l'écran) : candidat du pays de l'utilisateur (contrôle tenant existant), entretien du
  candidat, PV de l'entretien ; autorisé si l'utilisateur est **l'auteur du PV** ou **peut lire tous les PV**
  (`InterviewAccess.canReadAllReports()`), sinon 403. Entretien annulé : PV conservé, PDF autorisé.
- Généré à la demande, **non archivé** (`generated_documents` est rattaché à un collaborateur ; le candidat n'en est
  pas encore un). Pas de SQL.
- Front : bouton « Télécharger le compte rendu (PDF) » (composant `app-pdf-download-button` existant, méthode GET)
  sur chaque PV visible dans `candidate-interviews.component.ts`. Libellés FR/EN/AR.

## Composants
- **pdf-service** : `templates/arx/compte-rendu-entretien.html` (charte ARX) + route
  `POST /pdf/api/arx/compte-rendu-entretien` (mêmes conventions que `certificat-travail`). Les données arrivent déjà
  mises en forme (libellés, scores formatés, cases cochées) ; le modèle ne calcule rien.
- **rh-service** : un service dédié (ex. `InterviewReportPdfService`) qui charge entretien, type, panel, PV,
  réponses, signataire, calcule rang/score/libellés et appelle pdf-service via le client existant ; endpoint dans
  `CandidateInterviewController`.
- **rh-frontend** : bouton + i18n.

## Erreurs
- PV / entretien / candidat introuvable ou incohérent → 404 ; droits → 403 ; pdf-service indisponible → 503 avec
  message clair (comportement existant des autres documents).

## Tests / vérification
- rh-service : tests unitaires du service (mise en forme des réponses par type, score global, avis → case, rang,
  repli signataire) et des contrôles d'accès (auteur, lecteur RH, autre membre du panel → 403).
- Front : spec du bouton (visible pour chaque PV visible).
- Rendu réel en local (conteneurs reconstruits) d'un PV de test, converti en image et comparé au rendu du Word 03.

## Révision 2 (2026-12-15) — maquette modifiable dans « Maquettes documents »
Décision utilisateur : le compte rendu doit apparaître dans l'admin « Maquettes documents ».
- Nouvelle catégorie de maquette **ENTRETIEN** ; maquette « Compte rendu d'entretien » créée par
  `db-rh/migration/V153__interview_report_template.sql` pour chaque pays ayant des types d'entretien
  (contenu = mise en page du modèle intégré, charte Word 03).
- Rendu : maquette ENTRETIEN active du pays du candidat (`DocumentTemplateService.renderInterviewReport`) ;
  absente/inactive → repli sur le modèle intégré pdf-service.
- Le moteur des maquettes ne fait que remplacer des `{{variables}}` : les parties dynamiques arrivent
  pré-rendues (HTML échappé) — `interview.rows` (lignes `<tr>` 3 colonnes), `interview.avis` (3 cases,
  classes `box` / `box on`), `interview.globalScore` (vide sans note), `interview.validation` (vide si non
  validé). Variables simples : `interview.reference|year|candidate|posteVise|type|evaluators|dateLieu|summary|author`,
  signataire `company.dgName` / `company.dgTitle`. Listées dans le catalogue des variables (groupe « Entretien »),
  valeurs fictives dans les aperçus de l'admin.
- Limite : le style à l'intérieur des lignes et des cases est fixé par le code (classes CSS c1/c2/c3/empty,
  box/on, dec/muted à définir dans la maquette).
- Front : catégorie « Entretien » dans la liste des catégories (FR/EN).
