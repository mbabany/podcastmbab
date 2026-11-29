# 06 — Chapitres

## Objectif
Naviguer dans un épisode par chapitres : voir où on est, sauter à un chapitre, et utiliser les timestamps écrits dans la description comme liens.

## User stories
- Dans le lecteur, je vois le titre (et l'image) du chapitre en cours.
- J'ouvre la liste des chapitres et je saute à « 3. L'interview ».
- Je passe au chapitre suivant / précédent d'un bouton.
- Dans la description, je tape sur « 00:42:10 — Questions » et l'épisode se lance à 42:10.

## Sources (ordre de priorité)
1. **JSON Podcasting 2.0** — `<podcast:chapters url="…" type="application/json+chapters">`.
   Format : `{ "chapters": [ { "startTime": 0, "endTime"?: 120, "title": "...", "img"?: "...", "url"?: "...", "toc"?: true } ] }`.
   Les entrées `toc:false` sont ignorées pour la liste (mais peuvent garder une image).
2. **ID3 CHAP/CTOC** dans le MP3 — lu depuis le fichier téléchargé ou les métadonnées Media3 (`ChapterFrame` : startTimeMs, endTimeMs, sous-frame `TIT2` = titre, `APIC` = image, `WXXX` = url).
3. **Timestamps de la description** — extraction regex :
   - motif : `(?<!\d)(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?!\d)` (H:MM:SS, HH:MM:SS, MM:SS)
   - titre = texte qui suit sur la même ligne, nettoyé des séparateurs (`-–—:|)` et espaces), sinon « Chapitre n ».
   - retenus comme chapitres seulement si ≥ 2 timestamps, strictement croissants, < durée.
- La 1re source disponible gagne ; pas de fusion en v1.
- `endMs` = début du chapitre suivant (ou durée de l'épisode pour le dernier) si absent.
- Chargement : à l'ouverture du détail ou au lancement de la lecture (paresseux), mis en cache en base ; JSON re-téléchargé si l'URL change.

## Comportement UI
- **Lecteur** :
  - Sous le titre : « § n · Titre du chapitre » (masqué s'il n'y a pas de chapitres).
  - Image du chapitre en remplacement de la pochette si disponible (fondu), sinon pochette.
  - Barre de progression : graduations aux débuts de chapitres ; segments de pub (phase 3) colorés.
  - Boutons ⏮§ / §⏭ : chapitre précédent (si > 3 s dans le chapitre courant → début du courant) / suivant.
  - Bouton « Chapitres » → bottom sheet : liste (index, titre, heure de début, durée), chapitre courant surligné, auto-scroll dessus, tap = `seekTo(startMs)` (+ lecture). Lien externe (icône 🔗) si `url`.
- **Détail d'épisode** :
  - Description HTML rendue (`AnnotatedString` depuis HTML : gras, italique, liens, paragraphes, listes).
  - Chaque timestamp détecté (même s'il ne forme pas une liste de chapitres valide) devient un lien stylé.
  - Tap sur un timestamp : si cet épisode est en cours de lecture → `seekTo` ; sinon → charge l'épisode et démarre à ce temps (la position sauvegardée est remplacée).
  - Onglet/section « Chapitres » sous la description si l'épisode en a.
- **Notification / Android Auto** : le titre du chapitre est affiché comme sous-titre des métadonnées média.
- Les chapitres dont le titre correspond à `(?i)\b(ad|ads|sponsor(s|ed)?|pub(s)?|publicité|partenaire)\b` sont marqués `isAd` (utilisé en spec 09).

## Cas limites
- Timestamp > durée → affiché comme lien mais clamp à durée − 1 s.
- Chapitres JSON non triés → triés par `startTime`.
- JSON injoignable → fallback ID3 puis description.
- Durée inconnue (0) → le dernier chapitre finit à la durée réelle une fois connue du lecteur.

## Modèle
`chapter(id, episodeId, idx, startMs, endMs, title, imageUrl?, url?, source, isAd)`

## Critères d'acceptation
- **AC1** Un JSON Podcasting 2.0 valide produit la liste de chapitres triée avec titres et images.
- **AC2** Un MP3 avec frames CHAP produit des chapitres corrects (début, fin, titre).
- **AC3** Une description contenant « 00:00 Intro / 12:34 Sujet / 1:02:03 Fin » produit 3 chapitres (0, 754 000 ms, 3 723 000 ms).
- **AC4** Taper sur un timestamp dans la description démarre la lecture à ce temps (±1 s), que l'épisode soit en cours ou non.
- **AC5** Le titre du chapitre courant se met à jour au franchissement d'une frontière (≤ 1 s).
- **AC6** « Chapitre suivant » saute au début du chapitre suivant ; « précédent » applique la règle des 3 s.
- **AC7** La bottom sheet surligne le chapitre courant et un tap y saute.
- **AC8** Les chapitres « Sponsor » / « Pub » sont marqués `isAd`.
