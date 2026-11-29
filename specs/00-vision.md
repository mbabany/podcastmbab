# 00 — Vision

## Objectif
Un lecteur de podcasts Android simple, rapide, **sans pubs** : il saute automatiquement les génériques, les pubs insérées et, à terme, les pubs lues par l'animateur — entièrement **sur l'appareil** (aucun serveur, aucune donnée envoyée).

## Utilisateurs cibles
Auditeurs réguliers (FR/EN) abonnés à 5–50 podcasts, écoutant en déplacement, souvent en accéléré.

## Périmètre par phase
| Phase | Contenu |
|-------|---------|
| 1 | Recherche, abonnements, téléchargement, lecture (reprise, ±X/Y s, vitesse, boost), chapitres |
| 2 | Écran Réglages, skip des N premières / dernières secondes |
| 3 | Skip de segments connus : chapitres « sponsor », marquage manuel, (exp.) DAI par comparaison |
| 4 | Détection locale des pubs lues par l'animateur : whisper.cpp + heuristique, puis modèle TFLite |

## Non-objectifs (v1)
- Pas de compte utilisateur, pas de synchro cloud.
- Pas de vidéo.
- Pas de backend : aucun appel réseau hors iTunes Search, flux RSS, fichiers audio/chapitres, et téléchargement du modèle Whisper.
- Pas de recommandations / découverte éditoriale.

## Principes
- **Local-first & privé.**
- **Toujours annulable** : chaque saut automatique peut être annulé en un geste.
- **Prévisible** : l'utilisateur voit les segments qui seront sautés (barre de progression).

## Glossaire
| Terme | Définition |
|-------|-----------|
| Épisode entamé | `positionMs > 0` et non terminé |
| Épisode terminé | position ≥ durée − 30 s, ou marqué lu |
| Segment | Intervalle `[startMs, endMs)` d'un épisode (pub, intro…) |
| DAI | Dynamic Ad Insertion : pub insérée côté serveur au téléchargement |
| Host-read ad | Pub lue par l'animateur, intégrée au contenu |
| Chapitre | Section nommée d'un épisode avec un début (et éventuellement image/URL) |
