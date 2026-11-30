# 07 — Réglages

## Objectif
Centraliser tous les réglages ; certains peuvent être surchargés par podcast.

## Réglages globaux (DataStore)
| Clé | Libellé | Type / plage | Défaut |
|-----|---------|--------------|--------|
| `skipForwardSec` | Avancer de | 5–90 s | 30 |
| `skipBackSec` | Reculer de | 5–90 s | 15 |
| `headsetNextPrevAsSkip` | Boutons écouteurs suivant/précédent = avancer/reculer | bool | true |
| `defaultSpeed` | Vitesse par défaut | 0,5–3,0 | 1,0 |
| `volumeDb` (clé `boostDb`) | Volume | −15 à +15 dB | 0 |
| `normalizeVoices` | Normaliser les voix | bool | false |
| `rewindOnResumeSec` | Reculer à la reprise (pause > 5 min) | 0–10 s | 3 |
| `skipIntroSec` | Sauter les N premières secondes | 0–300 s | 0 |
| `skipOutroSec` | Sauter les N dernières secondes | 0–300 s | 0 |
| `autoPlayNext` | Enchaîner l'épisode suivant | bool | true |
| `wifiOnlyDownloads` | Télécharger en Wi-Fi uniquement | bool | true |
| `autoDeletePlayed` | Supprimer les épisodes terminés | bool | true |
| `refreshIntervalH` | Fréquence de rafraîchissement | 1/3/6/12/24/48 h | 24 |
| `stripInsertedAds` | Version sans pubs insérées (Simplecast) | bool | true |
| `skipTrackingPrefixes` | Contourner les intermédiaires de mesure | bool | true |
| `compareSecondDownload` | Comparer avec un second téléchargement | bool | true |
| `compareOnMobileData` | Autoriser en données mobiles (comparaison, analyse à l'abonnement) | bool | true |
| `keepForAnalysis` | Garder les 2 derniers épisodes supprimés par podcast pour l'analyse | bool | true |
| `adSkipSound` | Petit son au saut d'une pub | bool | true |
| `analyzeWhileStreaming` | Streaming analysé (capture de l'épisode pendant l'écoute) | bool | true |
| `sharedAdMinSec` | Bloc commun entre épisodes = pub à partir de | 5–90 s | 20 |
| `skipAdChapters` | Sauter les chapitres « pub » | bool | true |
| `skipDetectedAds` | Sauter les pubs détectées (P4) | off / demander / auto | demander |
| `adDetectionWhen` | Analyse des épisodes (P4) | jamais / en charge + Wi-Fi / toujours | en charge + Wi-Fi |
| `whisperModel` | Modèle de transcription (P4) | tiny / base | tiny |

## Surcharges par podcast (colonnes `podcast`)
`speedOverride`, `volumeDbOverride`, `skipIntroSecOverride`, `skipOutroSecOverride`, `autoDownload`, `adDetectionEnabled`. Valeur `NULL` = utiliser le global.

## Écrans
- Réglages globaux : sections « Lecture », « Saut automatique », « Téléchargements », « Pubs », « À propos ».
- Réglages podcast : accessibles via ⚙ sur la page du podcast ; chaque ligne a un interrupteur « Utiliser le réglage global ».

## Critères d'acceptation
- **AC1** Toute modification est persistée et appliquée sans redémarrer l'app (lecture en cours incluse).
- **AC2** Une surcharge podcast prime sur le global ; la remettre à « global » rétablit la valeur globale.
- **AC3** Les valeurs hors plage sont refusées par l'UI (sliders/sélecteurs bornés).
