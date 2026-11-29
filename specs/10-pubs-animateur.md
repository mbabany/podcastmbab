# 10 — Pubs lues par l'animateur (détection locale)

## Objectif
Détecter, **sur l'appareil**, les passages publicitaires lus par l'animateur et produire des segments `transcript`/`model` pour la spec 09.

## Pipeline
```
épisode téléchargé
  → décodage MediaExtractor/MediaCodec → PCM 16 kHz mono float
  → whisper.cpp (JNI), fenêtres 30 s, langue auto → segments horodatés (texte, t0, t1)
  → table transcript_segment
  → AdClassifier (heuristique v1 | TFLite v2)
  → ad_segment(source=transcript|model, confidence)
```
- `AdDetectionWorker` : contraintes selon `adDetectionWhen` (défaut : en charge + Wi-Fi + batterie non faible), unique par épisode, reprise possible (sauvegarde de la dernière fenêtre traitée).
- Modèle `ggml-tiny` (~75 Mo) ou `base` (~142 Mo), téléchargé au premier usage depuis Hugging Face, vérifié par SHA-256, stocké dans `filesDir/models/`.
- Performance cible : tiny ≈ 5–10× temps réel sur un téléphone récent (épisode 1 h ≈ 6–12 min).
- Option d'optimisation : ne transcrire que des zones candidates (début/milieu/fin, ou après silences/changements de niveau) — v2.

## Classifieur heuristique (v1)
- **Déclencheurs forts** (+5) FR : « sponsorisé par », « en partenariat avec », « cet épisode est soutenu par », « code promo », « utilisez le code », « avec le code », « lien en description », « essai gratuit », « % de réduction », « rendez-vous sur », « pause pub ».
  EN : « sponsored by », « brought to you by », « this episode is supported by », « promo code », « use code », « offer code », « free trial », « % off », « go to … dot com », « link in the show notes », « let's take a quick break », « word from our sponsor ».
- **Indices** (+2) : URL / « point com » / « .fr », marque connue du podcast (lexique appris), « offre », « abonnez-vous », « téléchargez l'app », prix (« € », « dollars »), « livraison gratuite ».
- **Retour au contenu** (fin) : « revenons à », « bon, », « reprenons », « back to the show », « anyway », « so, where were we », changement net de vocabulaire.
- Score par fenêtre glissante 15 s (pas 5 s). Début = segment de transcription contenant un déclencheur fort, reculé jusqu'à la phrase de transition (« mais d'abord », « avant de continuer »). Extension tant que score fenêtre ≥ 3. Fin = marqueur de retour ou score < 3 pendant 10 s.
- Bornes : durée 15–180 s ; confiance = min(1, score cumulé / 20).
- **Lexique appris par podcast** : n-grammes (2–3 mots) présents dans les segments pub de ≥ 2 épisodes et absents du reste du contenu → ajoutés comme indices (+3) pour ce podcast. Les marquages manuels alimentent ce lexique.

## Classifieur modèle (v2, « plus complexe »)
- Modèle TFLite de classification de phrases (MobileBERT/ distil multilingue quantifié int8, < 30 Mo), entrée = fenêtre de 3 segments, sortie = P(pub).
- Lissage temporel (HMM 2 états contenu/pub ou médiane glissante) pour obtenir des segments contigus.
- Entraînement hors appareil (script Python dans `tools/`) sur : exports manuels (spec 09), annotations heuristiques à haute confiance, jeux publics.
- Combinaison : `score = 0,6·modèle + 0,4·heuristique`, seuil réglable.

## UI
- Page épisode : état « Analyse : en attente / 34 % / terminée (3 pubs, 4 min 12) ».
- Transcription consultable (option), avec passages pub surlignés et tap = seek.
- Réglages : voir spec 07 (`skipDetectedAds`, `adDetectionWhen`, `whisperModel`).

## Cas limites
- Épisode non téléchargé : pas d'analyse (on n'analyse pas en streaming).
- Langue autre que FR/EN : transcription OK, heuristique limitée aux indices URL/codes.
- Faux positifs (l'animateur parle d'une marque dans le contenu) : mode « demander » par défaut, apprentissage via Annuler.

## Critères d'acceptation
- **AC1** Le décodage produit un PCM 16 kHz mono de durée égale à l'épisode (±0,5 s).
- **AC2** Sur la transcription de test FR fournie (`test/fixtures/transcript_fr.json`), l'heuristique détecte la pub [120 s, 185 s) à ±10 s.
- **AC3** Idem EN (`transcript_en.json`), pub [300 s, 360 s).
- **AC4** Aucun segment détecté sur une transcription sans pub (`transcript_clean.json`).
- **AC5** Une analyse interrompue reprend à la dernière fenêtre traitée.
- **AC6** Un n-gramme présent dans les pubs de 2 épisodes est ajouté au lexique du podcast.
