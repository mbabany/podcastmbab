# 02 — Recherche

## Objectif
Trouver un podcast par nom/auteur et s'y abonner.

## User stories
- En tant qu'auditeur, je tape « code a changé » et vois le podcast avec sa pochette pour m'y abonner.
- Je peux coller directement l'URL d'un flux RSS.

## Comportement
- Requête : `GET https://itunes.apple.com/search?media=podcast&entity=podcast&limit=50&term={q}&country={pays de l'appareil}`.
- Champs utilisés : `collectionName`, `artistName`, `artworkUrl600`, `feedUrl`, `trackCount`, `primaryGenreName`.
- Debounce 400 ms après la dernière frappe ; requête minimale 2 caractères.
- Si l'entrée commence par `http(s)://`, on tente directement de parser comme flux RSS.
- Chaque résultat : pochette, titre, auteur, bouton **S'abonner** / **Abonné ✓**.
- Tap sur le résultat → aperçu (description + 10 derniers épisodes, chargé depuis le RSS) avant abonnement.

## Cas limites
- Résultat sans `feedUrl` → masqué.
- Hors ligne → message « Pas de connexion » + bouton Réessayer.
- Flux RSS invalide → toast « Flux illisible ».

## Écran
```
┌──────────────────────────────┐
│ 🔍 [ code a changé        ✕] │
├──────────────────────────────┤
│ ▣  Le Code a changé          │
│    France Inter    [S'abonner]│
│ ▣  Code Story                │
│    ...             [Abonné ✓]│
└──────────────────────────────┘
```

## Critères d'acceptation
- **AC1** Une recherche de ≥ 2 caractères affiche les résultats iTunes en < 2 s sur réseau normal.
- **AC2** Les résultats sans `feedUrl` ne sont pas affichés.
- **AC3** S'abonner crée le podcast et ses épisodes en base et le bouton passe à « Abonné ✓ ».
- **AC4** Coller une URL RSS valide permet de s'abonner sans passer par iTunes.
- **AC5** Un podcast déjà abonné apparaît « Abonné ✓ » dans les résultats.
