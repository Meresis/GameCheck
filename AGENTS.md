# Règles du Projet GameCheck

## Consigne permanente de fin de développement

À la demande du propriétaire, **chaque développement applicatif terminé et validé inclut la publication d'une mise à jour sur GitHub Releases** (et la mise à jour de la version Web Google Apps Script lorsque nécessaire), sans redemander confirmation. Sauf consigne contraire pour la session, aller jusqu'à la vérification du téléchargement. Une série de lots livrés ensemble donne lieu à une seule release. Une discussion, une vérification seule ou une modification purement documentaire ne déclenche pas de nouvelle version.

1. Lire [PASSATION.md](PASSATION.md) et comparer les changements à la dernière release publiée sur `Meresis/GameCheck`. Appliquer les sections 1 et 2 ci-dessous et aligner la version dans `android-light/app/lightbuild.yaml`, `GameModels.kt`, `Index.html`, `Code.gs` et `README.md`.
2. Depuis la racine du dépôt avec JDK 17 et le SDK Android, exécuter `powershell -ExecutionPolicy Bypass -File .\scripts\Build-GameCheckRelease.ps1`. Le script synchronise Tailwind CSS statique, `gas-dist/Index.html`, compile le vrai APK release, le signe (v2+v3) avec le keystore permanent et exécute les contrôles locaux (`aapt`, permissions, `apksigner`). Son option `-VerifyOnly` sert uniquement à contrôler les sorties d'une compilation complète qui vient de réussir. Corriger tout échec avant de poursuivre. **Ne jamais substituer un APK debug.**
3. Mettre à jour [PASSATION.md](PASSATION.md). Contrôler le diff, committer uniquement les sources et documents concernés, puis pousser sur `origin main` sans forcer. Exclure les secrets, clés (`android-light/keystore/`), URL personnelles `/exec`, APK (`dist/`, `GameCheck-v*.apk`) et fichiers de travail locaux. Confirmer que le commit poussé correspond au code testé.
4. Publier le tag de version sur ce commit avec l'APK signé et les notes françaises :
   `gh release create v<versionName> dist/GameCheck-v<versionName>.apk --repo Meresis/GameCheck --target <SHA-du-commit> --title "GameCheck v<versionName>" --notes-file <notes-fr.md> --latest`
   Vérifier la dernière release, le tag, le nom du fichier et le **SHA-256** de l'APK téléchargé par rapport à la copie locale. Ne pas écraser une release existante.
5. Lorsque `Code.gs` ou `Index.html` a évolué, mettre à jour la version Web sur Google Apps Script à partir de `Code.gs` et `gas-dist/Index.html` en publiant une nouvelle version sur le déploiement `/exec` existant.
6. Communiquer le calcul de version, les résultats des contrôles, le lien GitHub et le lien direct de l'APK.

## 1. Algorithme strict de décision de versionning

Avant toute modification de version (`lightbuild.yaml`, `GameModels.kt`, `Index.html`, `Code.gs`), exécuter **obligatoirement** cet algorithme de décision :

### Étape 1 — Déclencheurs « Majeur Automatique »
Vérifier si la livraison en cours contient **au moins un** des éléments suivants :
- **[A]** Refonte visuelle complète de l'application (changement global de charte, de navigation et de tous les écrans principaux).
- **[B]** Changement d'architecture majeur (changement de stack technique, de moteur de base de données ou de paradigme global).
- **[C]** Rupture de compatibilité ascendante (changement de schéma de base de données ou de format de sauvegarde incompatible avec les versions précédentes sans migration transparente).

- **Si OUI à [A], [B] ou [C] :** Version **MAJEURE (`X+1.0`)**. Arrêter l'évaluation ici.
- **Si NON :** Passer à l'Étape 2.

### Étape 2 — Calcul du Score d'Impact
Additionner les points correspondant aux changements réellement effectués dans le build :
- Correction de bug, crash, API, parsing ou performance : **+1 point** (par lot de correctifs).
- Ajustement UI/UX, changement de logo, icône, texte ou couleur : **+1 point**.
- Évolution d'un écran ou d'un module existant (ex. ajout d'un filtre, amélioration de la fiche détail, évolution OTA) : **+2 points**.
- Ajout d'un nouvel écran, d'un nouvel onglet ou d'un nouveau module autonome (ex. Auto-Updater OTA, Filtres avancés, Bilan annuel) : **+3 points** par module.
- Évolution du schéma SQLite (nouvelle table ou nouvelles colonnes avec migration transparente) : **+2 points**.

### Étape 3 — Verdict
- **Score < 8 points** → Version **MINEURE** : incrémenter uniquement le deuxième chiffre (ex. `5.1` → `5.2`, `5.9` → `5.10`).
- **Score ≥ 8 points** → Version **MAJEURE** : incrémenter le premier chiffre et remettre le deuxième à zéro (ex. `5.4` → `6.0`).

---

## 2. Règles techniques & trace obligatoire
1. **`versionCode` :** Toujours incrémenté de **`+1`** à chaque build, que la version soit mineure ou majeure (ex. `10` → `11`).
2. **`versionName` :** Suit strictement le verdict `Majeur.Mineur` (`5.2`, `6.0`, etc.), affiché dans le badge d'en-tête (`Index.html`) et dans *Paramètres → Mise à jour (OTA)*.
3. **Trace obligatoire avant compilation :** Afficher systématiquement dans le résumé de fin de tâche :
   > **Calcul de versionning :** Déclencheur auto : Oui/Non | Score : X pts (détail) → **Version MINEURE/MAJEURE : `vA.B` → `vC.D`**

---

## 3. Invariants de build, OTA & distribution
- **Signature release constante obligatoire :** Signer chaque build release avec le keystore local fixe `android-light/keystore/gamecheck_release.jks` (v2 + v3, SHA-1 constant `88cd7d0710f111d8fca4086a783f91617942fc90`, exclu de Git) afin de préserver les mises à jour OTA sans perte de données.
- **OTA propre sans `REQUEST_INSTALL_PACKAGES` :** Le manifeste release ne doit jamais déclarer `android.permission.REQUEST_INSTALL_PACKAGES`. L'app détecte la dernière release via `https://api.github.com/repos/Meresis/GameCheck/releases/latest` (cache auto 2h, report 24h), valide l'hôte HTTPS GitHub (`AppUpdateManager.isAllowedDownloadUrl`) et ouvre le téléchargement signé dans le navigateur / gestionnaire Android.
- **Bundle 100 % hors-ligne :** Ne jamais réintroduire de CDN bloquant dans l'APK (`tailwind.min.css` statique compilé + `lucide.min.js` local synchronisés dans `app` et `app-core` par `scripts/sync_assets.ps1`).
- **Export, Git & GitHub Releases :** Exporter l'APK signé sous `dist/GameCheck-v<versionName>.apk`, committer et pousser uniquement les sources/documents sur `origin main`, puis publier l'APK signé sur GitHub Releases et vérifier le SHA-256 du fichier téléchargé.
