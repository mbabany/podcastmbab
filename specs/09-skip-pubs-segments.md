# 09 — Skip des pubs par segments

## Objectif
Moteur générique de saut de segments, alimenté par plusieurs sources (chapitres, manuel, DAI, détection P4).

## Comportement
- `SkipEngine` (dans le service) observe la position toutes les 250 ms (et sur chaque `onPositionDiscontinuity`).
- Si la position entre dans un segment `enabled` et que la politique le permet → `seekTo(endMs)` ; affiche une snackbar / notification « Pub sautée (0:47) · Annuler » 5 s.
- Politique selon la source :
  | Source | Comportement |
  |--------|-------------|
  | `chapter` (chapitre `isAd`) | auto si `skipAdChapters` |
  | `manual` | toujours auto |
  | `dai` | auto si confiance ≥ 0,8 |
  | `transcript`/`model` | selon `skipDetectedAds` : auto, ou bouton « Passer la pub ▶▶ » visible pendant le segment |
- Un segment n'est sauté qu'une fois par session de lecture ; si l'utilisateur seek manuellement à l'intérieur, on ne le re-saute pas.
- **Annuler** : revient à `startMs` et marque le segment ignoré pour cette session ; 3 annulations sur une source pour un podcast → proposition de désactiver cette source pour ce podcast.
- Segments contigus (écart < 2 s) fusionnés.

### Marquage manuel
- Dans le lecteur, menu ⋮ → « Marquer une pub » : bouton « Début ici » puis « Fin ici » (avec ±5 s d'ajustement fin), ou édition dans la liste des segments.
- Les segments manuels sont exportables (JSON) pour constituer le jeu d'entraînement (spec 10).

### DAI (expérimental, désactivé par défaut)
- Deuxième téléchargement de l'épisode, à ≥ 1 h d'écart avec un autre User-Agent.
- Empreintes audio (énergie par bandes, fenêtres 1 s, hash) ; alignement des deux fichiers ; les zones présentes dans un seul fichier ou différentes = pubs insérées.
- Confiance = proportion de fenêtres divergentes cohérentes.

## UI
- Barre de progression : segments colorés (orange = auto, jaune pointillé = à confirmer).
- Liste « Segments » de l'épisode : début, fin, source, confiance, interrupteur, supprimer.

## Critères d'acceptation
- **AC1** Un segment manuel [60 s, 120 s) est sauté : la lecture passe de 60 s à 120 s.
- **AC2** « Annuler » revient à 60 s et le segment n'est plus sauté dans cette session.
- **AC3** Un chapitre « Sponsor » est sauté si `skipAdChapters`, ignoré sinon.
- **AC4** Un seek manuel dans un segment ne déclenche pas de saut.
- **AC5** Segments à 1 s d'écart fusionnés.
- **AC6** En mode « demander », le bouton « Passer la pub » apparaît pendant le segment et saute à sa fin.
