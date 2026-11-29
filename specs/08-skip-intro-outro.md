# 08 — Skip intro / outro

## Objectif
Ne jamais réentendre le générique ou les pubs de début / fin d'épisode.

## Comportement
- N = `skipIntroSecOverride ?? skipIntroSec`, M = `skipOutroSecOverride ?? skipOutroSec`.
- **Intro** : au chargement d'un épisode **non entamé** (`positionMs == 0`) avec N > 0 et N < durée → `seekTo(N*1000)` avant le démarrage audible. Toast « Intro sautée (N s) · Annuler ».
- **Outro** : quand `position ≥ durée − M` (M > 0) → épisode marqué terminé, puis épisode suivant si `autoPlayNext`, sinon pause.
- Reprise d'un épisode déjà entamé : aucun saut d'intro.
- Taper sur un timestamp/chapitre (spec 06) désactive le saut d'intro pour ce lancement.
- **Annuler** : revient à la position d'avant le saut et désactive le saut pour cet épisode (session).

## Cas limites
- Durée inconnue : outro désactivé jusqu'à connaissance de la durée.
- N ≥ durée : ignoré.
- Seek manuel de l'utilisateur dans la zone outro : pas de saut tant qu'il n'a pas relancé la lecture 2 s.

## Critères d'acceptation
- **AC1** Épisode neuf, N=30 → lecture démarre à 0:30.
- **AC2** Épisode entamé à 10:00, N=30 → reprise à 10:00.
- **AC3** M=20 → à durée−20 s l'épisode est marqué terminé et le suivant démarre.
- **AC4** « Annuler » revient à 0:00 et la lecture continue sans nouveau saut.
- **AC5** La surcharge podcast est respectée.
