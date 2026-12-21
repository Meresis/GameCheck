/**
 * ============================================================================
 * GAMECHECK - BACKEND GOOGLE APPS SCRIPT (Code.gs)
 * Suivi de collection et d'avancement de jeux vidéo
 * MOTEUR MULTI-CANDIDATS & RECHERCHE APPROXIMATIVE (100% GRATUIT & SANS CLÉ)
 * ============================================================================
 */

// Version de l'application (Majeure : X.0 | Mineure : X.1, X.2, etc.)
const APP_VERSION = '5.4';

// Nom de l'onglet dans Google Sheets (créé automatiquement s'il n'existe pas)
const SHEET_NAME = 'Jeux';

// Clé PropertiesService pour stocker les listes personnalisées
const CATEGORIES_PROP_KEY = 'GAMECHECK_CUSTOM_CATEGORIES';

// Catégories par défaut issues de votre Google Keep
const DEFAULT_CATEGORIES = [
  'Jeux Switch à faire',
  'Jeux terminés Retroachievement',
  'Jeux Mario à faire !',
  'Jeux PC',
  'Jeux PS3'
];
const CATEGORIES = DEFAULT_CATEGORIES;

// Statuts disponibles
const STATUSES = ['À faire', 'En cours', 'Terminé'];

// En-têtes de colonnes du Google Sheet
const HEADERS = [
  'id',
  'title',
  'category',
  'status',
  'coverUrl',
  'synopsis',
  'releaseYear',
  'platforms',
  'rating',
  'notes',
  'createdAt',
  'updatedAt',
  'completedAt'
];

// Dictionnaire rapide des plateformes Wikidata les plus courantes
const COMMON_PLATFORMS_MAP = {
  'Q172742': 'NES',
  'Q183259': 'Super Nintendo (SNES)',
  'Q184839': 'Nintendo 64',
  'Q182172': 'GameCube',
  'Q170325': 'Wii',
  'Q56942': 'Wii U',
  'Q19610114': 'Nintendo Switch',
  'Q186437': 'Game Boy',
  'Q201652': 'Game Boy Color',
  'Q188642': 'Game Boy Advance',
  'Q170323': 'Nintendo DS',
  'Q203597': 'Nintendo 3DS',
  'Q10677': 'PlayStation',
  'Q10680': 'PlayStation 2',
  'Q10683': 'PlayStation 3',
  'Q5014725': 'PlayStation 4',
  'Q63184502': 'PlayStation 5',
  'Q170324': 'PSP',
  'Q188808': 'PS Vita',
  'Q16338': 'PC (Windows)',
  'Q1406': 'PC (Windows)',
  'Q132020': 'Xbox',
  'Q48263': 'Xbox 360',
  'Q13361286': 'Xbox One',
  'Q98973368': 'Xbox Series X/S',
  'Q10676': 'Mega Drive',
  'Q184198': 'Dreamcast',
  'Q200912': 'Sega Saturn',
  'Q209868': 'Master System',
  'Q75708': 'macOS',
  'Q388': 'Linux',
  'Q94': 'Android',
  'Q48493': 'iOS',
  'Q192851': 'Arcade'
};

/**
 * Point d'entrée de l'application Web (SPA) + API JSON pour l'application Android (.apk)
 */
function doGet(e) {
  ensureSheetInitialized_();
  if (e && e.parameter && e.parameter.api === '1') {
    return handleApiRequest_(e.parameter.action, e.parameter.payload ? JSON.parse(e.parameter.payload) : {});
  }
  return HtmlService.createHtmlOutputFromFile('Index')
    .setTitle('GameCheck v' + APP_VERSION + ' — Ma Collection Gaming')
    .setXFrameOptionsMode(HtmlService.XFrameOptionsMode.ALLOWALL)
    .addMetaTag('viewport', 'width=device-width, initial-scale=1');
}

/**
 * Point d'entrée POST pour la synchronisation avec l'application Android (.apk)
 */
function doPost(e) {
  ensureSheetInitialized_();
  try {
    const body = e && e.postData && e.postData.contents ? JSON.parse(e.postData.contents) : {};
    return handleApiRequest_(body.action, body.payload || {});
  } catch (err) {
    return ContentService.createTextOutput(JSON.stringify({ ok: false, error: err.message }))
      .setMimeType(ContentService.MimeType.JSON);
  }
}

function handleApiRequest_(action, payload) {
  try {
    let data = null;
    if (action === 'getInitialPayload') {
      data = getInitialPayload();
    } else if (action === 'addGame') {
      data = addGame(payload);
    } else if (action === 'updateGame') {
      data = updateGame(payload);
    } else if (action === 'updateGameStatus') {
      data = updateGameStatus(payload.id, payload.status);
    } else if (action === 'deleteGame') {
      data = deleteGame(payload.id);
    } else if (action === 'searchGameCandidates') {
      data = searchGameCandidates(payload.query);
    } else if (action === 'fetchGameMetadata') {
      data = fetchGameMetadata(payload.title);
    } else if (action === 'syncGames') {
      data = syncGames(payload);
    } else if (action === 'batchUpdateGames') {
      data = batchUpdateGames(payload);
    } else if (action === 'saveCategories') {
      data = saveCategories(payload.categories || payload);
    } else if (action === 'renameCategory') {
      data = renameCategory(payload.oldName, payload.newName);
    } else {
      throw new Error('Action API inconnue : ' + action);
    }
    return ContentService.createTextOutput(JSON.stringify({ ok: true, data: data }))
      .setMimeType(ContentService.MimeType.JSON);
  } catch (err) {
    return ContentService.createTextOutput(JSON.stringify({ ok: false, error: err.message }))
      .setMimeType(ContentService.MimeType.JSON);
  }
}

/**
 * Crée et formatte automatiquement l'onglet "Jeux" s'il n'existe pas encore
 */
function ensureSheetInitialized_() {
  const ss = SpreadsheetApp.getActiveSpreadsheet();
  let sheet = ss.getSheetByName(SHEET_NAME);

  if (!sheet) {
    sheet = ss.insertSheet(SHEET_NAME);
    sheet.getRange(1, 1, 1, HEADERS.length).setValues([HEADERS]);
    sheet.setFrozenRows(1);

    const headerRange = sheet.getRange(1, 1, 1, HEADERS.length);
    headerRange.setBackground('#0f172a');
    headerRange.setFontColor('#f8fafc');
    headerRange.setFontWeight('bold');
  } else {
    // Migration douce : ajouter la colonne completedAt si absente sur une feuille existante
    const lastCol = Math.max(sheet.getLastColumn(), 1);
    const currentHeaders = sheet.getRange(1, 1, 1, lastCol).getValues()[0];
    if (currentHeaders.length < HEADERS.length || String(currentHeaders[HEADERS.length - 1] || '') !== 'completedAt') {
      const colIdx = HEADERS.indexOf('completedAt') + 1;
      const cell = sheet.getRange(1, colIdx);
      cell.setValue('completedAt');
      cell.setBackground('#0f172a');
      cell.setFontColor('#f8fafc');
      cell.setFontWeight('bold');
    }
  }
  return sheet;
}

/**
 * ----------------------------------------------------------------------------
 * GESTION DES LISTES / CATÉGORIES PERSONNALISÉES
 * ----------------------------------------------------------------------------
 */
function getCategories_(gamesOptional) {
  let stored = [];
  try {
    const raw = PropertiesService.getDocumentProperties().getProperty(CATEGORIES_PROP_KEY);
    if (raw) {
      const parsed = JSON.parse(raw);
      if (Array.isArray(parsed) && parsed.length > 0) {
        stored = parsed.map(function(c) { return String(c || '').trim(); }).filter(Boolean);
      }
    }
  } catch (e) {
    Logger.log('Erreur lecture catégories : ' + e.message);
  }

  const base = stored.length > 0 ? stored.slice() : DEFAULT_CATEGORIES.slice();
  if (Array.isArray(gamesOptional)) {
    gamesOptional.forEach(function(g) {
      const cat = String(g && g.category || '').trim();
      if (cat && base.indexOf(cat) === -1) {
        base.push(cat);
      }
    });
  }
  return uniqueArray_(base);
}

function saveCategories(categoriesList) {
  if (!Array.isArray(categoriesList)) {
    throw new Error('Liste de catégories invalide.');
  }
  const cleaned = uniqueArray_(
    categoriesList.map(function(c) { return String(c || '').trim(); }).filter(Boolean)
  );
  if (cleaned.length === 0) {
    throw new Error('Vous devez conserver au moins une catégorie.');
  }
  PropertiesService.getDocumentProperties().setProperty(CATEGORIES_PROP_KEY, JSON.stringify(cleaned));
  return {
    success: true,
    categories: cleaned
  };
}

function renameCategory(oldName, newName) {
  const cleanOld = String(oldName || '').trim();
  const cleanNew = String(newName || '').trim();
  if (!cleanOld || !cleanNew || cleanOld === cleanNew) {
    throw new Error('Nom de liste invalide.');
  }

  const sheet = ensureSheetInitialized_();
  const lastRow = sheet.getLastRow();
  let affected = 0;
  if (lastRow > 1) {
    const range = sheet.getRange(2, 1, lastRow - 1, HEADERS.length);
    const rows = range.getValues();
    const nowIso = new Date().toISOString();
    for (let i = 0; i < rows.length; i++) {
      if (String(rows[i][2] || '').trim() === cleanOld) {
        rows[i][2] = cleanNew;
        rows[i][11] = nowIso;
        affected++;
      }
    }
    if (affected > 0) {
      range.setValues(rows);
    }
  }

  const cats = getCategories_().map(function(c) {
    return c === cleanOld ? cleanNew : c;
  });
  saveCategories(cats);

  return {
    success: true,
    affected: affected,
    categories: getCategories_(),
    games: getGames()
  };
}

/**
 * ----------------------------------------------------------------------------
 * CRUD : LECTURE DES JEUX ET CONFIGURATION INITIALE
 * ----------------------------------------------------------------------------
 */
function getInitialPayload() {
  ensureSheetInitialized_();
  const games = getGames();
  return {
    version: APP_VERSION,
    games: games,
    categories: getCategories_(games),
    statuses: STATUSES,
    spreadsheetUrl: SpreadsheetApp.getActiveSpreadsheet().getUrl()
  };
}

/**
 * Synchronisation bidirectionnelle complète entre la base SQLite interne de l'APK Android
 * et le Google Sheet partagé avec l'application Web.
 */
function syncGames(payload) {
  const sheet = ensureSheetInitialized_();
  const upserts = (payload && Array.isArray(payload.upserts)) ? payload.upserts : [];
  const deletedIds = (payload && Array.isArray(payload.deletedIds)) ? payload.deletedIds : [];

  // 1. Appliquer les suppressions éventuelles issues du téléphone
  if (deletedIds.length > 0 && sheet.getLastRow() > 1) {
    const values = sheet.getRange(2, 1, sheet.getLastRow() - 1, 1).getValues();
    for (let i = values.length - 1; i >= 0; i--) {
      const rowId = String(values[i][0] || '');
      if (deletedIds.indexOf(rowId) !== -1) {
        sheet.deleteRow(i + 2);
      }
    }
  }

  // 2. Mettre à jour ou insérer les jeux créés/modifiés sur le téléphone
  if (upserts.length > 0) {
    const lastRow = sheet.getLastRow();
    const existingRows = lastRow > 1 ? sheet.getRange(2, 1, lastRow - 1, HEADERS.length).getValues() : [];
    const idToRowIndex = {};
    for (let i = 0; i < existingRows.length; i++) {
      const rId = String(existingRows[i][0] || '');
      if (rId) idToRowIndex[rId] = i + 2;
    }

    const nowIso = new Date().toISOString();
    for (let u = 0; u < upserts.length; u++) {
      const g = upserts[u];
      if (!g || !g.title) continue;
      const gId = String(g.id || Utilities.getUuid());
      const gStatus = String(g.status || STATUSES[0]);
      const gCompletedAt = gStatus === 'Terminé' ? String(g.completedAt || nowIso) : '';
      const rowData = [
        gId,
        String(g.title || '').trim(),
        String(g.category || CATEGORIES[0]),
        gStatus,
        String(g.coverUrl || ''),
        String(g.synopsis || ''),
        String(g.releaseYear || 'N/A'),
        String(g.platforms || 'Non spécifié'),
        Number(g.rating || 0),
        String(g.notes || ''),
        String(g.createdAt || nowIso),
        String(g.updatedAt || nowIso),
        gCompletedAt
      ];

      if (idToRowIndex[gId]) {
        sheet.getRange(idToRowIndex[gId], 1, 1, HEADERS.length).setValues([rowData]);
      } else {
        sheet.appendRow(rowData);
      }
    }
  }

  return getInitialPayload();
}

/**
 * Récupère tous les jeux présents dans le Google Sheet
 */
function getGames() {
  const sheet = ensureSheetInitialized_();
  const lastRow = sheet.getLastRow();
  if (lastRow <= 1) return [];

  const values = sheet.getRange(2, 1, lastRow - 1, HEADERS.length).getValues();
  const games = [];

  for (let i = 0; i < values.length; i++) {
    const row = values[i];
    if (!row[0] && !row[1]) continue;

    games.push({
      id: String(row[0]),
      title: String(row[1] || ''),
      category: String(row[2] || CATEGORIES[0]),
      status: String(row[3] || STATUSES[0]),
      coverUrl: String(row[4] || ''),
      synopsis: String(row[5] || ''),
      releaseYear: String(row[6] || ''),
      platforms: String(row[7] || ''),
      rating: row[8] !== '' ? Number(row[8]) : 0,
      notes: String(row[9] || ''),
      createdAt: String(row[10] || ''),
      updatedAt: String(row[11] || ''),
      completedAt: String(row[12] || '')
    });
  }

  return games.reverse();
}

/**
 * ----------------------------------------------------------------------------
 * CRUD : AJOUT D'UN JEU (AVEC ENRICHISSEMENT AUTOMATIQUE SI NON PRÉ-REMPLI)
 * ----------------------------------------------------------------------------
 */
function addGame(payload) {
  if (!payload || !payload.title || !payload.title.trim()) {
    throw new Error('Le titre du jeu est obligatoire.');
  }

  const sheet = ensureSheetInitialized_();
  let cleanTitle = payload.title.trim();

  let enriched = {
    coverUrl: payload.coverUrl || '',
    synopsis: payload.synopsis || '',
    releaseYear: payload.releaseYear || '',
    platforms: payload.platforms || ''
  };

  const isPlaceholderCover = enriched.coverUrl.indexOf('placehold.co') !== -1;

  if (!enriched.coverUrl || isPlaceholderCover || !enriched.synopsis || !enriched.releaseYear || enriched.releaseYear === 'N/A') {
    const fetched = fetchGameMetadata(cleanTitle);
    if (fetched) {
      cleanTitle = fetched.matchedTitle || cleanTitle;
      if (!enriched.coverUrl || isPlaceholderCover) enriched.coverUrl = fetched.coverUrl;
      if (!enriched.synopsis || enriched.synopsis.indexOf('Aucune description') !== -1) enriched.synopsis = fetched.synopsis;
      if (!enriched.releaseYear || enriched.releaseYear === 'N/A') enriched.releaseYear = fetched.releaseYear;
      if (!enriched.platforms || enriched.platforms === 'Non spécifié') enriched.platforms = fetched.platforms;
    }
  }

  const now = new Date().toISOString();
  const gameId = (payload.id && String(payload.id).trim()) ? String(payload.id).trim() : Utilities.getUuid();
  const newStatus = payload.status || STATUSES[0];
  const newGame = {
    id: gameId,
    title: cleanTitle,
    category: payload.category || CATEGORIES[0],
    status: newStatus,
    coverUrl: enriched.coverUrl || getFallbackCover_(cleanTitle),
    synopsis: enriched.synopsis || 'Aucun synopsis disponible pour ce titre.',
    releaseYear: enriched.releaseYear || 'N/A',
    platforms: enriched.platforms || 'Non spécifié',
    rating: Number(payload.rating || 0),
    notes: payload.notes ? String(payload.notes).trim() : '',
    createdAt: payload.createdAt || now,
    updatedAt: now,
    completedAt: newStatus === 'Terminé' ? (payload.completedAt || now) : ''
  };

  const rowValues = HEADERS.map(function(h) { return newGame[h]; });

  // Si la catégorie est nouvelle, l'enregistrer automatiquement dans les listes personnalisées
  const currentCats = getCategories_();
  if (newGame.category && currentCats.indexOf(newGame.category) === -1) {
    currentCats.push(newGame.category);
    saveCategories(currentCats);
  }

  // Si l'ID existe déjà dans la feuille (ex: synchro Android), mettre à jour la ligne existante
  const lastRow = sheet.getLastRow();
  if (lastRow > 1) {
    const ids = sheet.getRange(2, 1, lastRow - 1, 1).getValues();
    for (let i = 0; i < ids.length; i++) {
      if (String(ids[i][0]) === gameId) {
        sheet.getRange(i + 2, 1, 1, HEADERS.length).setValues([rowValues]);
        return newGame;
      }
    }
  }

  sheet.appendRow(rowValues);

  return newGame;
}

/**
 * ----------------------------------------------------------------------------
 * CRUD : MODIFICATION D'UN JEU
 * ----------------------------------------------------------------------------
 */
function updateGame(payload) {
  if (!payload || !payload.id) {
    throw new Error('Identifiant du jeu manquant.');
  }

  const sheet = ensureSheetInitialized_();
  const lastRow = sheet.getLastRow();
  if (lastRow <= 1) {
    throw new Error('Aucun jeu trouvé dans la base.');
  }

  const ids = sheet.getRange(2, 1, lastRow - 1, 1).getValues();
  let rowIndex = -1;

  for (let i = 0; i < ids.length; i++) {
    if (String(ids[i][0]) === String(payload.id)) {
      rowIndex = i + 2;
      break;
    }
  }

  if (rowIndex === -1) {
    throw new Error('Jeu introuvable (ID: ' + payload.id + ').');
  }

  const currentRow = sheet.getRange(rowIndex, 1, 1, HEADERS.length).getValues()[0];
  const currentObj = {};
  HEADERS.forEach(function(h, idx) {
    currentObj[h] = currentRow[idx];
  });

  const nextStatus = payload.status !== undefined ? String(payload.status) : String(currentObj.status);
  const nowIsoUpd = new Date().toISOString();
  const nextCompletedAt = nextStatus === 'Terminé'
    ? String(payload.completedAt || currentObj.completedAt || nowIsoUpd)
    : '';
  const updatedObj = {
    id: String(currentObj.id),
    title: payload.title !== undefined ? String(payload.title).trim() : String(currentObj.title),
    category: payload.category !== undefined ? String(payload.category) : String(currentObj.category),
    status: nextStatus,
    coverUrl: payload.coverUrl !== undefined ? String(payload.coverUrl) : String(currentObj.coverUrl),
    synopsis: payload.synopsis !== undefined ? String(payload.synopsis) : String(currentObj.synopsis),
    releaseYear: payload.releaseYear !== undefined ? String(payload.releaseYear) : String(currentObj.releaseYear),
    platforms: payload.platforms !== undefined ? String(payload.platforms) : String(currentObj.platforms),
    rating: payload.rating !== undefined ? Number(payload.rating) : Number(currentObj.rating || 0),
    notes: payload.notes !== undefined ? String(payload.notes) : String(currentObj.notes || ''),
    createdAt: String(currentObj.createdAt || nowIsoUpd),
    updatedAt: nowIsoUpd,
    completedAt: nextCompletedAt
  };

  const newRowValues = HEADERS.map(function(h) { return updatedObj[h]; });
  sheet.getRange(rowIndex, 1, 1, HEADERS.length).setValues([newRowValues]);

  // Si la catégorie modifiée est nouvelle, l'enregistrer automatiquement dans les listes personnalisées
  const currentCats = getCategories_();
  if (updatedObj.category && currentCats.indexOf(updatedObj.category) === -1) {
    currentCats.push(updatedObj.category);
    saveCategories(currentCats);
  }

  return updatedObj;
}

/**
 * Raccourci de mise à jour de statut (utilisé par l'API Android et le Web)
 */
function updateGameStatus(gameId, newStatus) {
  if (!gameId) throw new Error('Identifiant du jeu manquant.');
  if (STATUSES.indexOf(newStatus) === -1) {
    throw new Error('Statut invalide : ' + newStatus);
  }
  return updateGame({ id: gameId, status: newStatus });
}

/**
 * Actions par lot (statut, catégorie, suppression) en une seule opération Sheet
 */
function batchUpdateGames(payload) {
  if (!payload || !Array.isArray(payload.ids) || payload.ids.length === 0) {
    throw new Error('Aucun jeu sélectionné.');
  }
  const mode = String(payload.mode || '');
  const idSet = {};
  payload.ids.forEach(function(id) { idSet[String(id)] = true; });

  const sheet = ensureSheetInitialized_();
  const lastRow = sheet.getLastRow();
  if (lastRow <= 1) return { success: true, affected: 0, games: [] };

  let affected = 0;
  if (mode === 'delete') {
    const ids = sheet.getRange(2, 1, lastRow - 1, 1).getValues();
    for (let i = ids.length - 1; i >= 0; i--) {
      if (idSet[String(ids[i][0] || '')]) {
        sheet.deleteRow(i + 2);
        affected++;
      }
    }
  } else if (mode === 'status' || mode === 'category') {
    if (mode === 'status' && STATUSES.indexOf(payload.status) === -1) {
      throw new Error('Statut cible invalide.');
    }
    if (mode === 'category' && (!payload.category || !String(payload.category).trim())) {
      throw new Error('Catégorie cible invalide.');
    }
    const range = sheet.getRange(2, 1, lastRow - 1, HEADERS.length);
    const rows = range.getValues();
    const nowIso = new Date().toISOString();
    const targetCol = mode === 'status' ? 3 : 2;
    const targetVal = mode === 'status' ? String(payload.status) : String(payload.category).trim();

    for (let i = 0; i < rows.length; i++) {
      if (idSet[String(rows[i][0] || '')]) {
        rows[i][targetCol] = targetVal;
        rows[i][11] = nowIso;
        if (mode === 'status') {
          rows[i][12] = targetVal === 'Terminé' ? (rows[i][12] || nowIso) : '';
        }
        affected++;
      }
    }
    if (affected > 0) {
      range.setValues(rows);
    }
  } else {
    throw new Error('Mode de lot inconnu : ' + mode);
  }

  return {
    success: true,
    affected: affected,
    games: getGames()
  };
}

/**
 * ----------------------------------------------------------------------------
 * CRUD : SUPPRESSION D'UN JEU
 * ----------------------------------------------------------------------------
 */
function deleteGame(gameId) {
  if (!gameId) throw new Error('Identifiant du jeu manquant.');

  const sheet = ensureSheetInitialized_();
  const lastRow = sheet.getLastRow();
  if (lastRow <= 1) return { success: false };

  const ids = sheet.getRange(2, 1, lastRow - 1, 1).getValues();
  for (let i = 0; i < ids.length; i++) {
    if (String(ids[i][0]) === String(gameId)) {
      sheet.deleteRow(i + 2);
      return { success: true, deletedId: gameId };
    }
  }

  throw new Error('Jeu introuvable pour la suppression.');
}

/**
 * ============================================================================
 * RECHERCHE APPROXIMATIVE & LISTE DE POSSIBILITÉS (MULTI-CANDIDATS)
 * ============================================================================
 */
function searchGameCandidates(rawQuery) {
  if (!rawQuery || !rawQuery.trim()) {
    return { query: '', candidates: [] };
  }

  const query = rawQuery.trim().replace(/\s*:\s*/g, ': ').replace(/\s+/g, ' ');
  const candidatesByQid = {};
  const candidatesList = [];
  const qidsToResolve = [];
  const enTitlesToFetchCovers = [];

  // 1. Recherche sur Wikipedia FR (uniquement les articles ayant l'Infobox Jeu vidéo)
  const frSearchQuery = query + ' hastemplate:"Infobox Jeu vidéo"';
  const frUrl = 'https://fr.wikipedia.org/w/api.php?action=query' +
    '&generator=search&gsrsearch=' + encodeURIComponent(frSearchQuery) +
    '&gsrlimit=8&prop=pageimages%7Cextracts%7Cpageprops%7Clanglinks' +
    '&lllang=en&lllimit=50&exintro=1&explaintext=1&exlimit=max' +
    '&pilicense=any&pithumbsize=600&format=json';

  const frData = safeFetchJson_(frUrl);
  if (frData && frData.query && frData.query.pages) {
    const pages = objectValuesSortedByIndex_(frData.query.pages);
    pages.forEach(function(p) {
      const qid = (p.pageprops && p.pageprops.wikibase_item) ? String(p.pageprops.wikibase_item) : ('FR_' + p.pageid);
      const cleanTitle = cleanWikiTitle_(p.title);
      const enTitle = (p.langlinks && p.langlinks.length > 0) ? p.langlinks[0]['*'] : '';
      const thumb = (p.thumbnail && p.thumbnail.source) ? p.thumbnail.source : '';
      const extract = cleanSynopsisText_(p.extract || '');

      const candidate = {
        id: qid,
        qid: qid.indexOf('Q') === 0 ? qid : '',
        matchedTitle: cleanTitle,
        enTitle: enTitle,
        coverUrl: isGenericLogo_(thumb) ? '' : thumb,
        synopsis: truncateText_(extract, 380),
        releaseYear: extractYearFromText_(extract),
        platforms: '',
        lang: 'fr',
        score: computeTitleSimilarity_(query, cleanTitle)
      };

      candidatesByQid[qid] = candidate;
      candidatesList.push(candidate);
      if (candidate.qid) qidsToResolve.push(candidate.qid);
      if (enTitle) enTitlesToFetchCovers.push(enTitle);
    });
  }

  // 2. Recherche sur Wikipedia EN (Infobox video game + pilicense=any pour récupérer les vraies jaquettes Box Art !)
  const enSearchQuery = query + ' hastemplate:"Infobox video game"';
  const enUrl = 'https://en.wikipedia.org/w/api.php?action=query' +
    '&generator=search&gsrsearch=' + encodeURIComponent(enSearchQuery) +
    '&gsrlimit=8&prop=pageimages%7Cextracts%7Cpageprops%7Cdescription' +
    '&exintro=1&explaintext=1&exlimit=max' +
    '&pilicense=any&pithumbsize=600&format=json';

  const enData = safeFetchJson_(enUrl);
  if (enData && enData.query && enData.query.pages) {
    const enPages = objectValuesSortedByIndex_(enData.query.pages);
    enPages.forEach(function(ep) {
      const qid = (ep.pageprops && ep.pageprops.wikibase_item) ? String(ep.pageprops.wikibase_item) : ('EN_' + ep.pageid);
      const cleanTitle = cleanWikiTitle_(ep.title);
      const thumb = (ep.thumbnail && ep.thumbnail.source) ? ep.thumbnail.source : '';
      const extractEn = cleanSynopsisText_(ep.extract || '');
      const yearFromDesc = extractYearFromText_(ep.description || '') || extractYearFromText_(extractEn);

      if (candidatesByQid[qid]) {
        if (thumb && !candidatesByQid[qid].coverUrl) {
          candidatesByQid[qid].coverUrl = thumb;
        }
        if (yearFromDesc && !candidatesByQid[qid].releaseYear) {
          candidatesByQid[qid].releaseYear = yearFromDesc;
        }
      } else {
        const candidate = {
          id: qid,
          qid: qid.indexOf('Q') === 0 ? qid : '',
          matchedTitle: cleanTitle,
          enTitle: ep.title,
          coverUrl: thumb,
          synopsis: truncateText_(extractEn, 380),
          releaseYear: yearFromDesc,
          platforms: extractPlatformsFromEnText_(extractEn),
          lang: 'en',
          score: computeTitleSimilarity_(query, cleanTitle)
        };
        candidatesByQid[qid] = candidate;
        candidatesList.push(candidate);
        if (candidate.qid) qidsToResolve.push(candidate.qid);
      }
    });
  }

  // 3. Si certains candidats FR n'ont pas encore leur jaquette Box Art EN, on les récupère en 1 appel groupé
  const missingCoverEnTitles = [];
  candidatesList.forEach(function(c) {
    if (!c.coverUrl && c.enTitle) {
      missingCoverEnTitles.push(c.enTitle);
    }
  });

  if (missingCoverEnTitles.length > 0) {
    const encodedTitles = missingCoverEnTitles.slice(0, 8).map(function(t) {
      return encodeURIComponent(t);
    }).join('%7C');

    const batchEnCoverUrl = 'https://en.wikipedia.org/w/api.php?action=query' +
      '&titles=' + encodedTitles +
      '&prop=pageimages%7Cpageprops&pilicense=any&pithumbsize=600&redirects=1&format=json';

    const batchCoverData = safeFetchJson_(batchEnCoverUrl);
    if (batchCoverData && batchCoverData.query && batchCoverData.query.pages) {
      Object.keys(batchCoverData.query.pages).forEach(function(k) {
        const p = batchCoverData.query.pages[k];
        const qid = p.pageprops && p.pageprops.wikibase_item;
        const src = p.thumbnail && p.thumbnail.source;
        if (qid && src && candidatesByQid[qid] && !candidatesByQid[qid].coverUrl) {
          candidatesByQid[qid].coverUrl = src;
        }
      });
    }
  }

  // 4. Appel groupé Wikidata (Année P577 + Plateformes P400 + Titre FR de tous les candidats)
  const uniqueQids = uniqueArray_(qidsToResolve).slice(0, 10);
  if (uniqueQids.length > 0) {
    enrichCandidatesWithWikidataBatch_(uniqueQids, candidatesByQid);
  }

  // 5. Recherche complémentaire sur Steam Store FR
  try {
    const steamItems = searchSteamCandidates_(query);
    steamItems.forEach(function(st) {
      const existing = candidatesList.find(function(c) {
        return normalizeTitle_(c.matchedTitle) === normalizeTitle_(st.matchedTitle);
      });
      if (existing) {
        if (!existing.coverUrl) existing.coverUrl = st.coverUrl;
        if (!existing.platforms) existing.platforms = st.platforms;
      } else if (candidatesList.length < 10) {
        candidatesList.push(st);
      }
    });
  } catch (e) {
    Logger.log('Steam search info: ' + e.message);
  }

  // 6. Tri intelligent par pertinence avec la recherche de l'utilisateur
  candidatesList.sort(function(a, b) {
    return (b.score || 0) - (a.score || 0);
  });

  const topCandidates = candidatesList.slice(0, 7);

  // 7. Traduction automatique FR des synopsis qui proviendraient uniquement de Wikipedia EN
  topCandidates.forEach(function(c) {
    if (c.lang === 'en' && c.synopsis) {
      try {
        c.synopsis = LanguageApp.translate(c.synopsis, 'en', 'fr');
        c.lang = 'fr';
      } catch (e) {}
    }
    if (!c.coverUrl) {
      c.coverUrl = getFallbackCover_(c.matchedTitle);
    }
    if (!c.releaseYear) {
      c.releaseYear = 'N/A';
    }
    if (!c.platforms) {
      c.platforms = 'Non spécifié';
    }
  });

  return {
    query: query,
    candidates: topCandidates
  };
}

/**
 * Fonction appelée lors de l'ajout direct d'un jeu (retourne le meilleur candidat)
 */
function fetchGameMetadata(gameTitle) {
  if (!gameTitle || !gameTitle.trim()) return null;
  const query = gameTitle.trim();

  const searchRes = searchGameCandidates(query);
  if (searchRes && searchRes.candidates && searchRes.candidates.length > 0) {
    return searchRes.candidates[0];
  }

  return {
    matchedTitle: query,
    coverUrl: getFallbackCover_(query),
    synopsis: 'Aucune description trouvée automatiquement. Vous pouvez saisir un court résumé.',
    releaseYear: 'N/A',
    platforms: 'Non spécifié',
    rating: 0
  };
}

/**
 * Enrichit tous les candidats d'un coup via Wikidata (P577 = Année, P400 = Plateformes)
 */
function enrichCandidatesWithWikidataBatch_(qids, candidatesByQid) {
  if (!qids || qids.length === 0) return;

  const idsParam = qids.map(function(id) { return encodeURIComponent(id); }).join('%7C');
  const wdUrl = 'https://www.wikidata.org/w/api.php?action=wbgetentities' +
    '&ids=' + idsParam +
    '&props=claims%7Clabels&languages=fr%7Cen&format=json';

  const wdData = safeFetchJson_(wdUrl);
  if (!wdData || !wdData.entities) return;

  const unknownPlatformQids = [];
  const candidatePlatformQids = {};

  qids.forEach(function(qid) {
    const entity = wdData.entities[qid];
    const candidate = candidatesByQid[qid];
    if (!entity || !candidate) return;

    if (candidate.lang === 'en' && entity.labels && entity.labels.fr && entity.labels.fr.value) {
      candidate.matchedTitle = cleanWikiTitle_(entity.labels.fr.value);
    }

    const claims = entity.claims || {};

    if (claims.P577 && claims.P577.length > 0) {
      const wdYear = resolveBestWikidataYear_(claims.P577);
      if (wdYear) {
        candidate.releaseYear = wdYear;
      }
    }

    if (claims.P400 && claims.P400.length > 0) {
      const pList = [];
      for (let j = 0; j < Math.min(6, claims.P400.length); j++) {
        const pSnak = claims.P400[j].mainsnak;
        if (pSnak && pSnak.datavalue && pSnak.datavalue.value && pSnak.datavalue.value.id) {
          const pid = pSnak.datavalue.value.id;
          pList.push(pid);
          if (!COMMON_PLATFORMS_MAP[pid]) {
            unknownPlatformQids.push(pid);
          }
        }
      }
      candidatePlatformQids[qid] = pList;
    }
  });

  const extraPlatformNames = {};
  const uniqueUnknownPids = uniqueArray_(unknownPlatformQids).slice(0, 15);
  if (uniqueUnknownPids.length > 0) {
    const pIdsParam = uniqueUnknownPids.join('%7C');
    const pUrl = 'https://www.wikidata.org/w/api.php?action=wbgetentities' +
      '&ids=' + pIdsParam + '&props=labels&languages=fr%7Cen&format=json';
    const pData = safeFetchJson_(pUrl);
    if (pData && pData.entities) {
      uniqueUnknownPids.forEach(function(pid) {
        const ent = pData.entities[pid];
        if (ent && ent.labels) {
          const lbl = (ent.labels.fr && ent.labels.fr.value) || (ent.labels.en && ent.labels.en.value);
          if (lbl) extraPlatformNames[pid] = lbl;
        }
      });
    }
  }

  Object.keys(candidatePlatformQids).forEach(function(qid) {
    const candidate = candidatesByQid[qid];
    const pids = candidatePlatformQids[qid] || [];
    const names = [];
    pids.forEach(function(pid) {
      const name = COMMON_PLATFORMS_MAP[pid] || extraPlatformNames[pid];
      if (name && names.indexOf(name) === -1) {
        names.push(name);
      }
    });
    if (names.length > 0) {
      candidate.platforms = names.join(', ');
    }
  });
}

/**
 * Recherche des candidats sur l'API Steam Store FR
 */
function searchSteamCandidates_(query) {
  const url = 'https://store.steampowered.com/api/storesearch/?term=' +
    encodeURIComponent(query) + '&l=french&cc=FR';
  const data = safeFetchJson_(url);
  if (!data || !data.items || data.items.length === 0) return [];

  const wantsExtra = /\b(soundtrack|ost|artbook|dlc|demo)\b/i.test(query);
  const filtered = data.items.filter(function(item) {
    if (!item || !item.name) return false;
    if (!wantsExtra && /\b(soundtrack|ost|artbook|demo|dlc|season pass)\b/i.test(item.name)) {
      return false;
    }
    return true;
  });

  return filtered.slice(0, 3).map(function(item) {
    const appId = item.id;
    const hdCover = 'https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/' + appId + '/header.jpg';
    const steamYear = fetchSteamReleaseYear_(appId);
    return {
      id: 'STEAM_' + appId,
      qid: '',
      matchedTitle: item.name,
      coverUrl: hdCover,
      synopsis: 'Jeu disponible sur Steam (' + item.name + ').',
      releaseYear: steamYear,
      platforms: 'PC (Steam)',
      lang: 'fr',
      score: computeTitleSimilarity_(query, item.name) - 5
    };
  });
}

function resolveBestWikidataYear_(p577Claims) {
  const prefExact = [];
  const prefAny = [];
  const normExact = [];
  const normAny = [];
  for (let i = 0; i < p577Claims.length; i++) {
    const claim = p577Claims[i];
    if (!claim || claim.rank === 'deprecated') continue;
    const val = claim.mainsnak && claim.mainsnak.datavalue && claim.mainsnak.datavalue.value;
    if (!val || !val.time) continue;
    const m = String(val.time).match(/([12]\d{3})/);
    if (!m) continue;
    const yr = parseInt(m[1], 10);
    if (yr < 1970 || yr > 2035) continue;
    const precision = Number(val.precision || 9);
    const isExact = precision >= 11 && String(val.time).indexOf('-00-00') === -1;
    if (claim.rank === 'preferred') {
      prefAny.push(yr);
      if (isExact) prefExact.push(yr);
    } else {
      normAny.push(yr);
      if (isExact) normExact.push(yr);
    }
  }
  const pickMin = function(arr) { return arr.length ? String(Math.min.apply(null, arr)) : ''; };
  return pickMin(prefExact) || pickMin(prefAny) || pickMin(normExact) || pickMin(normAny);
}

function fetchSteamReleaseYear_(appId) {
  if (!appId) return '';
  const data = safeFetchJson_('https://store.steampowered.com/api/appdetails?appids=' + appId + '&filters=release_date&l=english');
  const app = data && data[String(appId)];
  if (!app || !app.success || !app.data || !app.data.release_date) return '';
  return extractYearFromText_(app.data.release_date.date || '');
}

/**
 * Appel HTTP JSON sécurisé pour Google Apps Script :
 * Encode systématiquement les caractères '|' en '%7C' (obligatoire pour UrlFetchApp)
 */
function safeFetchJson_(url) {
  try {
    const safeUrl = String(url).replace(/\|/g, '%7C');
    const resp = UrlFetchApp.fetch(safeUrl, {
      headers: {
        'User-Agent': 'GameCheckSPA/' + APP_VERSION + ' (https://script.google.com; contact@gamecheck.local)',
        'Accept': 'application/json'
      },
      muteHttpExceptions: true
    });
    if (resp.getResponseCode() === 200) {
      return JSON.parse(resp.getContentText());
    }
  } catch (e) {
    Logger.log('Erreur safeFetchJson_ (' + url + ') : ' + e.message);
  }
  return null;
}

function objectValuesSortedByIndex_(pagesObj) {
  return Object.keys(pagesObj)
    .map(function(k) { return pagesObj[k]; })
    .sort(function(a, b) { return (a.index || 99) - (b.index || 99); });
}

function cleanWikiTitle_(title) {
  if (!title) return '';
  const remakeYearMatch = String(title).match(/\((\d{4})\s+(?:video game|jeu vidéo)\)/i);
  if (remakeYearMatch) {
    return String(title).replace(/\s*\((\d{4})\s+(?:video game|jeu vidéo)\)/i, ' (' + remakeYearMatch[1] + ')').trim();
  }
  return String(title)
    .replace(/\s*\((?:jeu vidéo|video game).*?\)/gi, '')
    .trim();
}

function cleanSynopsisText_(text) {
  if (!text) return '';
  return String(text)
    .replace(/\s*\([^()]*[\u3000-\u30ff\u4e00-\u9faf][^()]*\)/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function isGenericLogo_(url) {
  if (!url) return true;
  const lower = url.toLowerCase();
  return lower.indexOf('logo') !== -1 && lower.indexOf('.svg') !== -1;
}

function extractYearFromText_(text) {
  if (!text) return '';
  const m = String(text).match(/\b(19[7-9]\d|20[0-2]\d)\b/);
  return m ? m[1] : '';
}

function extractPlatformsFromEnText_(text) {
  if (!text) return '';
  const found = [];
  const checks = [
    ['Nintendo Switch', /Nintendo Switch/i],
    ['Nintendo DS', /Nintendo DS/i],
    ['Nintendo 3DS', /Nintendo 3DS/i],
    ['Wii U', /Wii U/i],
    ['Wii', /\bWii\b/i],
    ['GameCube', /GameCube/i],
    ['Nintendo 64', /Nintendo 64/i],
    ['Super Nintendo', /Super Nintendo|SNES/i],
    ['NES', /Nintendo Entertainment System|\bNES\b/i],
    ['Game Boy Advance', /Game Boy Advance/i],
    ['Game Boy Color', /Game Boy Color/i],
    ['Game Boy', /\bGame Boy\b/i],
    ['PlayStation 5', /PlayStation 5|PS5/i],
    ['PlayStation 4', /PlayStation 4|PS4/i],
    ['PlayStation 3', /PlayStation 3|PS3/i],
    ['PlayStation 2', /PlayStation 2|PS2/i],
    ['PlayStation', /\bPlayStation\b/i],
    ['PC', /Microsoft Windows|\bWindows\b|\bPC\b/i],
    ['Xbox Series', /Xbox Series/i],
    ['Xbox One', /Xbox One/i],
    ['Xbox 360', /Xbox 360/i]
  ];
  checks.forEach(function(pair) {
    if (pair[1].test(text)) found.push(pair[0]);
  });
  return found.slice(0, 5).join(', ');
}

function normalizeTitle_(str) {
  return String(str || '')
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function computeTitleSimilarity_(query, candidateTitle) {
  const qNorm = normalizeTitle_(query);
  const cNorm = normalizeTitle_(candidateTitle);
  if (!qNorm || !cNorm) return 0;
  if (qNorm === cNorm) return 100;

  let score = 0;
  if (cNorm.indexOf(qNorm) === 0) score += 65;
  else if (cNorm.indexOf(qNorm) !== -1) score += 45;

  const qWords = qNorm.split(' ').filter(Boolean);
  const cWords = cNorm.split(' ').filter(Boolean);
  let matchedWords = 0;

  qWords.forEach(function(w) {
    if (cWords.indexOf(w) !== -1) {
      matchedWords++;
      score += 12;
    } else if (cNorm.indexOf(w) !== -1) {
      score += 6;
    }
  });

  if (matchedWords === qWords.length) score += 20;
  score -= Math.abs(cWords.length - qWords.length) * 2;
  return score;
}

function uniqueArray_(arr) {
  const seen = {};
  const out = [];
  arr.forEach(function(item) {
    if (item && !seen[item]) {
      seen[item] = true;
      out.push(item);
    }
  });
  return out;
}

function truncateText_(text, maxLen) {
  if (!text) return '';
  const clean = text.replace(/\s+/g, ' ').trim();
  if (clean.length <= maxLen) return clean;
  const cut = clean.substring(0, maxLen).replace(/\s+\S*$/, '').replace(/[\s.,;:!?…-]+$/, '');
  return cut + '…';
}

function getFallbackCover_(title) {
  const encoded = encodeURIComponent(title || 'GameCheck');
  return 'https://placehold.co/600x360/1e1b4b/a78bfa?font=montserrat&text=' + encoded;
}
