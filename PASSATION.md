# GameCheck · Passation entre contributeurs et assistants IA

Ce fichier partage l'état du travail entre les personnes qui développent GameCheck et leurs outils, notamment Antigravity, Codex et Claude. Il peut être lu directement dans GitHub ou dans une copie locale du dépôt.

## Reprendre le travail

1. Lire la demande actuelle et [AGENTS.md](AGENTS.md). Le propriétaire demande de livrer systématiquement chaque développement applicatif terminé, sauf consigne contraire. Suivre la procédure jusqu'à la publication et à la vérification de l'APK sur GitHub Releases (ainsi que la mise à jour Web Apps Script lorsque nécessaire).
2. Vérifier la branche et les modifications locales avec `git status --short --branch` et `git log -8 --oneline`. Comparer les commits disponibles avec la référence applicative ci-dessous.
3. Choisir avec la demande en cours le périmètre à traiter. Si plusieurs personnes interviennent, indiquer ici le responsable, la branche et les fichiers concernés avant de travailler en parallèle.
4. En fin de session, mettre à jour l'état courant et ajouter une entrée au journal avec les résultats réellement observés. Conserver les points ouverts jusqu'à vérification. Ne copier ni secrets, ni clés, ni URL `/exec` personnelles, ni chemins propres à une machine.

## État au 21 décembre 2026

| Repère | État vérifié |
| --- | --- |
| Code testé | `main` (`v5.4`) — explorateur **Mes déploiements `/exec`** (Google Apps Script via Chrome Custom Tab + capture auto au retour + liste persistante de déploiements `/exec` nommés + réception `ACTION_VIEW`/`ACTION_SEND`) |
| Application Android | GameCheck `5.4` (13), `com.gamecheck.app`, SQLite v2 (`completedAt`), API 35 Edge-to-Edge, Kotlin + WebView 100 % hors-ligne |
| Livraison GitHub | [GameCheck v5.4](https://github.com/Meresis/GameCheck/releases/tag/v5.4) · `GameCheck-v5.4.apk` (release signée v2+v3) · la dernière release GitHub fait foi pour les mises à jour OTA |
| Version Web | Google Apps Script alignée sur `v5.4` (`Code.gs` + `gas-dist/Index.html`) |
| Prochaine étape proposée | Tester sur appareil physique le parcours **Paramètres → Parcourir → Ouvrir mes projets Apps Script** (copie de l'URL `/exec` puis fermeture de l'onglet Chrome `✕` pour capture et synchronisation automatiques). |

## Journal

### 21 décembre 2026 · Antigravity · Livraison v5.4 (Explorateur Mes déploiements /exec & Google Apps Script)

- **Calcul de version** — Déclencheur auto : Non | Score : 3 pts (évolution du module Paramètres & Synchronisation : nouvelle feuille `#execPickerModal`, ouverture directe de `script.google.com/home/my` en Chrome Custom Tab sans blocage WebView, capture automatique du lien `/exec` au retour via `onWindowFocusChanged`, répertoire persistant des déploiements `/exec` nommés dans `GoogleSheetSyncService`, et `intent-filter` `ACTION_VIEW` sur `https://script.google.com/macros/s/` +2 ; ajustement UI barre 3 actions sur 1 ligne `Parcourir / Coller / Sauver` +1) → **Version MINEURE : `v5.3` (12) → `v5.4` (13)**.
- **Décisions** — Remplacement du raccourci fichier local sur le bouton **Parcourir** par une feuille dédiée **Mes déploiements `/exec`** qui ouvre directement les projets Google Apps Script de l'utilisateur dans un Chrome Custom Tab (déjà authentifié sur son compte Google, évitant le blocage `403 disallowed_useragent` des WebViews) et capture automatiquement le lien `/exec` dès la fermeture de l'onglet. L'historique persistant des déploiements `/exec` permet ensuite de renommer, basculer ou reconnecter un déploiement en 1 tap, tout en conservant l'extraction depuis un fichier en option secondaire.
- **Validation** — Build release officiel vérifié par `Build-GameCheckRelease.ps1` (`versionCode: 13`, `versionName: 5.4`, v2+v3 SHA-1 constant, zéro `REQUEST_INSTALL_PACKAGES`). Installation en place (`adb install -r`) vérifiée sur émulateur Android 15 par-dessus la `v5.3`, rendu visuel de `#settingsModal` et `#execPickerModal` contrôlé par captures, réception `ACTION_VIEW` vérifiée en direct, publication GitHub Releases avec contrôle SHA-256 et déploiement Web Apps Script.

### 21 décembre 2026 · Antigravity · Livraison v5.3 (Sélecteur de fichiers /exec, Sauver lien & Partage Android)

- **Calcul de version** — Déclencheur auto : Non | Score : 3 pts (évolution module Paramètres & Synchronisation : sélecteur natif `OpenDocument`, extraction auto `/exec` / Sheets, réception `ACTION_SEND`, sauvegarde `GameCheck-lien-exec.txt` et inclusion dans l'export/import JSON +2 ; ajustement UI barre 3 actions `Parcourir / Coller / Sauver lien` +1) → **Version MINEURE : `v5.2` (11) → `v5.3` (12)**.
- **Décisions** — Ajout d'un bouton **Parcourir** (`AndroidBridge.pickSyncUrlFile()` → `ActivityResultContracts.OpenDocument`) ouvrant le sélecteur Android (téléphone + Google Drive), lisant le fichier sélectionné (plafonné à 512 Ko UTF-8), extrayant automatiquement l'URL `/exec` (ou Google Sheets) depuis `.txt`, `.html`, `.json`, `.md`, `.url` et lançant directement la synchronisation. Ajout du bouton **Sauver lien** (`GameCheck-lien-exec.txt` dans `Téléchargements`), inclusion de `webAppUrl` dans les backups JSON, et ajout d'un `intent-filter` `ACTION_SEND` (`text/plain`) pour partager un lien vers GameCheck.
- **Validation** — Build release officiel vérifié par `Build-GameCheckRelease.ps1` (`versionCode: 12`, `versionName: 5.3`, v2+v3 SHA-1 constant, zéro `REQUEST_INSTALL_PACKAGES`). Installation en place (`adb install -r`) vérifiée sur émulateur Android 15 par-dessus la `v5.2` release signée, ouverture du sélecteur natif et extraction automatique vérifiées sur fichier de test, publication GitHub Releases avec contrôle SHA-256 et déploiement Web Apps Script.

### 21 décembre 2026 · Antigravity · Livraison v5.2 (Alignement OTA, signature release & passation Litera)

- **Calcul de version** — Déclencheur auto : Non | Score : 4 pts (évolution module OTA sans `REQUEST_INSTALL_PACKAGES` +2, pipeline release officiel signé v2+v3 + `Build-GameCheckRelease.ps1` +2) → **Version MINEURE : `v5.1` (10) → `v5.2` (11)**.
- **Décisions** — Suppression de `REQUEST_INSTALL_PACKAGES` et `FileProvider` pour suivre exactement le flux OTA de Litera (détection GitHub Releases + validation stricte d'hôte HTTPS + téléchargement navigateur natif). Création du script `scripts/Build-GameCheckRelease.ps1` vérifiant la cohérence des versions, l'absence de `application-debuggable`, l'absence de `REQUEST_INSTALL_PACKAGES` et la signature officielle constante v2+v3. Ajout de `AGENTS.md` et `PASSATION.md` à la racine du dépôt.
- **Validation** — Build release officiel vérifié par `Build-GameCheckRelease.ps1`, installation et test sur émulateur Android 15 (API 35), vérification SHA-256 après publication sur GitHub Releases et mise à jour de la version Web Apps Script.

### 21 décembre 2026 · Antigravity · Livraison v5.1 (Optimisation espace écran mobile)

- **Commit** — `1431d2d`.
- **Décisions** — Retour `WindowInsetsCompat.CONSUMED` dans `MainActivity.kt` + classe `html.android-apk` supprimant le double padding `env(safe-area-inset-*)` haut/bas. Barre basse compactée (`h-12`, bouton `+` aligné, fond opaque `.modal-sticky-footer`), en-tête/KPI/filtres resserrés.
- **Livraison** — Release GitHub `v5.1`, copie Drive, version Web Apps Script Version 20.

### 20 et 21 décembre 2026 · Antigravity · Livraison v5.0 (Audit Lots 1 à 4 + OTA GitHub Releases)

- **Commits** — `dca278a` (Lot 1), `b7dbf30` (Lot 2), `494be8c` (Lot 3), `2c75fb2` (Lot 4), `fed142b` (QA post-remédiation), `21355ad` (OTA + README public), fusionnés sur `main` (`efb4ef4`).
- **Contenu** — Bundle 100 % hors-ligne (`tailwind.min.css` statique + `lucide.min.js` local), mode paysage, export/import natif `MediaStore`/`OpenDocument`, scoring de pertinence Kotlin + année Wikidata `P577` + fallback Steam `appdetails`, Onboarding Welcome Card + bouton Coller, fiche détail interactive 1 tap, Undo Snackbar 5s, API 35 Edge-to-Edge & accessibilité (`font_scale`, `aria-label`), filtres avancés, renommage/réordonnancement de listes, migration SQLite v2 (`completedAt`) + Bilan annuel, thème Clair/Sombre/Système, et module OTA GitHub Releases.
- **Livraison** — Dépôt passé en public après retrait de l'URL `/exec` du README, Release GitHub `v5.0`, version Web Apps Script Version 19.

## Vérifications pour la prochaine session

Avec JDK 17 et le SDK Android, depuis la racine sous PowerShell, vérifier `$LASTEXITCODE` après chaque étape :

```powershell
git status --short --branch
powershell -ExecutionPolicy Bypass -File .\scripts\Build-GameCheckRelease.ps1
adb devices -l
```

Pour contrôler un build release sur un émulateur dédié (`$serial`) :

```powershell
adb -s $serial install -r dist/GameCheck-v<version>.apk
```

En fin de développement, suivre le calcul de version, la signature release constante, la publication GitHub Releases avec vérification SHA-256 et la mise à jour Web Apps Script décrits dans [AGENTS.md](AGENTS.md).

## Modèle à copier dans le journal

### AAAA-MM-JJ · Responsable ou outil · Sujet

- **Demande et périmètre** — objectif et exclusions.
- **État Git** — branche, base, commits, fichiers encore en cours et éventuelle PR.
- **Décisions** — changements, raisons, effet sur les données et la compatibilité.
- **Vérifications** — environnement, commandes, résultats mesurés et tests non exécutés.
- **Suite** — anomalies, étapes pour les reproduire, action suivante et responsable éventuel.
- **Livraison** — version, publication effective ou en attente et lien si disponible.
