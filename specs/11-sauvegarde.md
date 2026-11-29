# 11 — Sauvegarde & mises à jour

## Objectif
Ne jamais perdre ses abonnements, sa progression d'écoute et ses réglages, que l'on installe une nouvelle version, désinstalle ou change de téléphone.

## User stories
- J'installe une nouvelle version de l'APK : je retrouve tout.
- Je désinstalle ou change de téléphone : j'exporte un fichier puis je le réimporte.
- L'app plante : au redémarrage je peux envoyer le rapport.

## Comportement
1. **Mise à jour par-dessus** : tous les builds sont signés avec la même clé (`app/signing/podcastmbab-debug.jks`, versionnée). Android accepte donc l'installation par-dessus la version précédente, ce qui conserve les données. `versionCode` augmente à chaque version livrée.
2. **Migrations Room** : chaque changement de schéma fournit une `Migration` testée (`MigrationTest`), jamais de `fallbackToDestructiveMigration`.
3. **Sauvegarde automatique Android** (`backup_rules.xml`, `data_extraction_rules.xml`) : base de données et réglages (DataStore) inclus, fichiers audio exclus. Restaurée par Android à la réinstallation si la sauvegarde Google est active sur l'appareil.
4. **Export / import manuel** (Réglages › Sauvegarde) : fichier JSON `podcastmbab-backup` v1 contenant
   - les réglages globaux ;
   - les abonnements avec leurs surcharges (vitesse, volume, intro/outro, auto-download) ;
   - les épisodes en cours ou écoutés (guid, titre, URL audio, position, statut, dates).

   L'import **fusionne** : abonnements manquants ajoutés, progression appliquée sauf si celle de l'appareil est plus récente, puis rafraîchissement des flux sans pastille « nouveau ».
5. **Rapport de plantage** : `CrashReporter` écrit `last_crash.txt`. Au lancement suivant, une fenêtre propose « Partager » ou « Ignorer ».

## Critères d'acceptation
- **AC1** Installer la version N+1 par-dessus la version N conserve abonnements, progression et réglages.
- **AC2** La migration v1 → v2 conserve positions et abonnements (`MigrationTest`).
- **AC3** Export puis import sur une installation vierge restaure abonnements, surcharges, progression et réglages, sans pastille « nouveau ».
- **AC4** Après un plantage, le rapport s'affiche au redémarrage et peut être partagé.
