# GameCheck

Application de suivi de collection et d'avancement de jeux vidéo synchronisée avec Google Sheets (**version Web Google Apps Script** + **application Android APK**).

**Version actuelle :** `v4.2`

## Architecture

- **`Code.gs`** : Backend Google Apps Script (CRUD Google Sheets, API JSON `doGet`/`doPost`, recherche multi-candidats Wikipédia/Wikidata/Steam, gestion des listes personnalisées, actions par lot).
- **`Index.html`** : Interface Web responsive (PC & smartphone) embarquée à la fois dans l'application Web Apps Script et dans l'APK Android (WebView).
- **`GameCheck-Launcher.html`** : Lanceur Web optionnel plein écran (masque le bandeau Google Apps Script).
- **`android-light/`** : Projet Android natif (Lightbuild + Kotlin + SQLite locale + synchronisation bidirectionnelle avec Google Sheets).

## Application Web (Google Apps Script)

URL de production (`/exec`) :
https://script.google.com/macros/s/AKfycbxPFdz-WwNLmW0_sRDjmTwqC4Ek0sHFU8IbPVLtM7kbDRCe3sy6wW5EidjhBb7U3HmT9Q/exec

À chaque mise à jour de `Code.gs` / `Index.html`, penser à redéployer l'application Web dans Google Apps Script (`Déployer > Gérer les déploiements > Modifier > Nouvelle version`).

## Build Android (Lightbuild)

```powershell
# Synchroniser Index.html vers les assets Android
Copy-Item -Path ".\Index.html" -Destination ".\android-light\app\src\main\assets\index.html" -Force
Copy-Item -Path ".\Index.html" -Destination ".\android-light\app-core\src\main\assets\index.html" -Force

# Compiler l'APK
& "$env:LOCALAPPDATA\Android\Sdk\build\lightbuild\0.0.30\cli\lightbuild.exe" --plain build app:app-debug.apk --project=".\android-light"
```

## Distribution des APK

Chaque nouveau build `GameCheck-vX.Y.apk` est publié à deux endroits :
1. **GitHub Releases** de ce dépôt.
2. **Google Drive** (dossier `GameCheck`).

## Téléchargement

Rendez-vous dans l'onglet **Releases** de ce dépôt GitHub pour télécharger la dernière version de l'APK.
