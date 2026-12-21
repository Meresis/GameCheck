# GameCheck

Application de suivi de collection et d'avancement de jeux vidéo synchronisée avec Google Sheets (**version Web Google Apps Script** + **application Android APK**).

**Version actuelle :** `v5.3`

## Architecture

- **`Code.gs`** : Backend Google Apps Script (CRUD Google Sheets, API JSON `doGet`/`doPost`, recherche multi-candidats Wikipédia/Wikidata/Steam, gestion des listes personnalisées, renommage en lot, suivi `completedAt`, actions par lot).
- **`Index.html`** : Interface Web & mobile responsive (thème clair/sombre/système, filtres avancés, bilan annuel, Undo Snackbar, 100 % hors-ligne dans l'APK Android via Tailwind CSS statique + Lucide local).
- **`GameCheck-Launcher.html`** : Lanceur Web optionnel plein écran (masque le bandeau Google Apps Script).
- **`android-light/`** : Projet Android natif (API 35 edge-to-edge, Lightbuild + Kotlin + SQLite v2 + synchro bidirectionnelle Google Sheets + **mises à jour OTA via GitHub Releases**).

## Application Web (Google Apps Script)

Collez votre URL personnelle de déploiement (`/exec`) dans les **Paramètres** de l'application Android pour activer la synchronisation bidirectionnelle avec Google Sheets.

À chaque mise à jour de `Code.gs` / `Index.html`, générez `gas-dist/Index.html` via `scripts/sync_assets.ps1` puis redéployez l'application Web dans Google Apps Script (`Déployer > Gérer les déploiements > Modifier > Nouvelle version`).

## Build Android Release (Lightbuild)

```powershell
# Synchroniser Tailwind CSS + assets + gas-dist/Index.html, compiler l'APK release signé et vérifier
powershell -ExecutionPolicy Bypass -File ".\scripts\Build-GameCheckRelease.ps1"
```

## Mises à jour OTA & Distribution des APK

L'application Android vérifie automatiquement les nouvelles versions publiées dans l'onglet **Releases** de ce dépôt GitHub (`GameCheck-vX.Y.apk`) et propose le téléchargement vérifié (SHA-256 + package + `versionCode`) et l'installation directe.

## Téléchargement

Rendez-vous dans l'onglet **Releases** de ce dépôt GitHub pour télécharger la dernière version de l'APK.
