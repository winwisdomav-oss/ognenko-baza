'use strict';

(function () {
  const N = window.OgnenkoNative || null;

  const state = {
    tab: 'home',
    config: {
      activeVault: 'pbase',
      theme: 'light',
      paired: false,
      gdriveConfigured: false,
      lastSyncPbase: 0,
      lastSyncOgnenko: 0,
    },
    bundle: {},
    manifest: { files: {} },
    outboxCount: 0,
    syncing: false,
    syncPhase: '',
    appVersion: { versionName: '1.3.0', versionCode: 4 },
    updateInfo: null,
    updateProgress: null,
    // Filters & UI state
    homeQuery: '',
    taskSeg: 'today', // today | all | project
    taskQuickFilter: 'all', // all | overdue | today | week
    taskProjectFilter: '',
    collapsedGroups: { later: true, nodate: false },
    completedLocal: {},
    justCompleted: null,
    projQuery: '',
    projUnit: 'all',
    projStatus: 'active', // active | done
    contactQuery: '',
    contactKind: 'all', // all | contractor | employee
    // Sheet & audio
    sheetOpen: false,
    sheetStack: [],
    audioRecording: false,
    audioSec: 0,
    audioTimer: null,
  };

  const $main = document.getElementById('main');
  const $fab = document.getElementById('fab');
  const $nav = document.getElementById('bottomNav');
  const $backdrop = document.getElementById('sheetBackdrop');
  const $sheet = document.getElementById('sheet');
  const $toast = document.getElementById('toast');

  let toastTimer = null;
  let undoTimer = null;

  // ---- SVG Icons ----
  const ICO = {
    home: '<svg class="nav-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 10.5L12 3l9 7.5"/><path d="M5 9.5V20a1 1 0 001 1h12a1 1 0 001-1V9.5"/></svg>',
    tasks: '<svg class="nav-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="3"/><path d="M8 12l2.5 2.5L16 9"/></svg>',
    projects: '<svg class="nav-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 7a2 2 0 012-2h4l2 2h8a2 2 0 012 2v8a2 2 0 01-2 2H5a2 2 0 01-2-2V7z"/></svg>',
    contacts: '<svg class="nav-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="8" r="4"/><path d="M4 20c0-3.5 3.6-6 8-6s8 2.5 8 6"/></svg>',
    sync: '<svg class="nav-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21 12a9 9 0 01-15.4 6.4L3 16"/><path d="M3 12a9 9 0 0115.4-6.4L21 8"/><path d="M3 20v-4h4"/><path d="M21 4v4h-4"/></svg>',
    search: '<svg class="search-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/></svg>',
    camera: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M23 19a2 2 0 01-2 2H3a2 2 0 01-2-2V8a2 2 0 012-2h4l2-3h6l2 3h4a2 2 0 012 2z"/><circle cx="12" cy="13" r="4"/></svg>',
    mic: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="2" width="6" height="12" rx="3"/><path d="M5 10a7 7 0 0014 0"/><path d="M12 19v3"/></svg>',
    note: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20h9"/><path d="M16.5 3.5a2.1 2.1 0 013 3L7 19l-4 1 1-4z"/></svg>',
    phone: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M22 16.9v3a2 2 0 01-2.2 2 19.8 19.8 0 01-8.6-3.1 19.5 19.5 0 01-6-6A19.8 19.8 0 012.1 4.2 2 2 0 014.1 2h3a2 2 0 012 1.7c.1 1 .4 1.9.7 2.8a2 2 0 01-.5 2.1L8.1 9.9a16 16 0 006 6l1.3-1.2a2 2 0 012.1-.5c.9.3 1.8.6 2.8.7a2 2 0 011.7 2z"/></svg>',
    mail: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="4" width="20" height="16" rx="2"/><path d="M22 6l-10 7L2 6"/></svg>',
  };

  // ---- Helpers ----
  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  function safeJson(raw, fallback) {
    try {
      return raw ? JSON.parse(raw) : fallback;
    } catch (_) {
      return fallback;
    }
  }

  function nativeCall(method, ...args) {
    if (!N || typeof N[method] !== 'function') return null;
    try {
      return N[method](...args);
    } catch (_) {
      return null;
    }
  }

  function showToast(msg) {
    if (!msg) return;
    $toast.textContent = msg;
    $toast.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => $toast.classList.remove('show'), 2600);
  }

  function vaultId() {
    return state.config.activeVault === 'ognenko' ? 'ognenko' : 'pbase';
  }

  function vaultLabel(v) {
    return (v || vaultId()) === 'ognenko' ? 'Личная база' : 'ПримАгро';
  }

  function vaultShortLabel(v) {
    return (v || vaultId()) === 'ognenko' ? 'Личная' : 'ПримАгро';
  }

  function isConnected() {
    return Boolean(state.config.paired || state.config.gdriveConfigured);
  }

  function todayIso() {
    const d = new Date();
    const y = d.getFullYear();
    const m = String(d.getMonth() + 1).padStart(2, '0');
    const day = String(d.getDate()).padStart(2, '0');
    return `${y}-${m}-${day}`;
  }

  function addDaysIso(baseIso, delta) {
    const parts = (baseIso || todayIso()).split('-').map(Number);
    const d = new Date(parts[0], (parts[1] || 1) - 1, parts[2] || 1);
    d.setDate(d.getDate() + delta);
    const y = d.getFullYear();
    const m = String(d.getMonth() + 1).padStart(2, '0');
    const day = String(d.getDate()).padStart(2, '0');
    return `${y}-${m}-${day}`;
  }

  function formatRuDateLong() {
    try {
      return new Date().toLocaleDateString('ru-RU', {
        weekday: 'long',
        day: 'numeric',
        month: 'long',
      });
    } catch (_) {
      return todayIso();
    }
  }

  function formatShortDue(iso) {
    if (!iso) return '';
    const t = todayIso();
    if (iso === t) return 'Сегодня';
    if (iso === addDaysIso(t, -1)) return 'Вчера';
    if (iso === addDaysIso(t, 1)) return 'Завтра';
    const m = iso.match(/^(\d{4})-(\d{2})-(\d{2})$/);
    if (!m) return iso;
    const months = ['янв', 'фев', 'мар', 'апр', 'мая', 'июн', 'июл', 'авг', 'сен', 'окт', 'ноя', 'дек'];
    return `${parseInt(m[3], 10)} ${months[parseInt(m[2], 10) - 1] || m[2]}`;
  }

  function formatRelTime(ts) {
    if (!ts) return 'Ещё не синхронизировано';
    const diff = Math.max(0, Math.floor((Date.now() - ts) / 1000));
    if (diff < 60) return 'Только что';
    if (diff < 3600) return `${Math.floor(diff / 60)} мин назад`;
    if (diff < 86400) return `${Math.floor(diff / 3600)} ч назад`;
    try {
      return new Date(ts).toLocaleString('ru-RU', {
        day: 'numeric',
        month: 'short',
        hour: '2-digit',
        minute: '2-digit',
      });
    } catch (_) {
      return 'Давно';
    }
  }

  function formatBytes(n) {
    const b = Number(n) || 0;
    if (b < 1024) return `${b} Б`;
    if (b < 1024 * 1024) return `${(b / 1024).toFixed(0)} КБ`;
    return `${(b / (1024 * 1024)).toFixed(1)} МБ`;
  }

  function initials(name) {
    const parts = String(name || '?').trim().split(/\s+/).filter(Boolean);
    if (!parts.length) return '?';
    if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase();
    return (parts[0][0] + parts[1][0]).toUpperCase();
  }

  function isTextDoc(path) {
    return /\.(md|txt)$/i.test(String(path || ''));
  }

  function fileBaseName(path) {
    const p = String(path || '').replace(/\\/g, '/');
    return p.split('/').pop() || p;
  }

  // ---- Data Loading & Normalization ----
  function loadStateFromNative() {
    const cfg = safeJson(nativeCall('getConfig'), null);
    if (cfg && typeof cfg === 'object') {
      state.config = Object.assign({}, state.config, cfg);
    }
    applyThemeDom(state.config.theme || 'light');

    const v = vaultId();
    state.bundle = safeJson(nativeCall('getBundle', v), {}) || {};
    state.manifest = safeJson(nativeCall('getManifest', v), { files: {} }) || { files: {} };
    const ob = nativeCall('getOutboxCount', v);
    state.outboxCount = typeof ob === 'number' ? ob : 0;

    const ver = safeJson(nativeCall('getAppVersion'), null);
    if (ver && ver.versionName) state.appVersion = ver;
  }

  function applyThemeDom(theme) {
    const valid = ['light', 'dark', 'gray', 'gray-mica'];
    const t = valid.includes(theme) ? theme : 'light';
    document.documentElement.setAttribute('data-theme', t);
    state.config.theme = t;
  }

  function getTasksList() {
    const b = state.bundle || {};
    let raw = [];
    if (Array.isArray(b.tasks)) raw = b.tasks;
    else if (b.tasks && Array.isArray(b.tasks.items)) raw = b.tasks.items;
    else if (Array.isArray(b.all_tasks)) raw = b.all_tasks;

    const today = todayIso();
    const weekEnd = addDaysIso(today, 7);

    return raw.map((t, idx) => {
      const id = String(t.id || t.uid || `${t.project_code || ''}_${t.title || ''}_${idx}`);
      const due = String(t.due || t.due_date || t.deadline || '').slice(0, 10);
      const status = String(t.status || '').toLowerCase();
      const done = Boolean(t.done || t.completed || status === 'done' || status === 'completed' || state.completedLocal[id]);
      const inProgress = status === 'in_progress' || status === 'doing' || status === 'active' || Boolean(t.in_progress);
      let bucket = 'nodate';
      if (due) {
        if (due < today) bucket = 'overdue';
        else if (due === today || inProgress) bucket = 'today';
        else if (due <= weekEnd) bucket = 'week';
        else bucket = 'later';
      } else if (inProgress) {
        bucket = 'today';
      }
      return {
        id,
        title: String(t.title || t.text || t.name || 'Без названия').trim(),
        due,
        status,
        done,
        inProgress,
        bucket,
        project_code: String(t.project_code || t.projectCode || '').trim(),
        project_name: String(t.project_name || t.project || t.projectName || '').trim(),
        assignee: String(t.assignee || t.owner || t.responsible || '').trim(),
        notes: String(t.notes || t.description || '').trim(),
        source_path: String(t.source_path || t.path || '').trim(),
      };
    });
  }

  function getProjectsList() {
    const b = state.bundle || {};
    let raw = [];
    if (Array.isArray(b.projects)) raw = b.projects;
    else if (b.projects && Array.isArray(b.projects.items)) raw = b.projects.items;

    return raw.map((p, idx) => {
      const sg = String(p.status_group || '').toLowerCase();
      const st = String(p.status || '').toLowerCase();
      const isDone = sg === 'done' || sg === 'archived' || sg === 'closed' || /заверш|архив|отмен|закрыт/i.test(st);
      return {
        id: String(p.id || p.code || p.name || idx),
        code: String(p.code || '').trim(),
        name: String(p.name || p.title || 'Проект').trim(),
        unit: String(p.unit || p.division || p.object || 'Общие').trim(),
        status: String(p.status || (isDone ? 'Завершён' : 'В работе')).trim(),
        status_group: sg || (isDone ? 'done' : 'active'),
        isDone,
        summary: String(p.summary || p.description || '').trim(),
        contractor: String(p.contractor || p.vendor || '').trim(),
        display_amount: String(p.display_amount || p.budget || '').trim(),
        deadline_note: String(p.deadline_note || p.deadline || '').trim(),
        last_journal_entry: String(p.last_journal_entry || '').trim(),
        folder: String(p.folder || p.dir || '').replace(/\\/g, '/').replace(/^\/+|\/+$/g, ''),
        card_path: String(p.card_path || '').replace(/\\/g, '/').replace(/^\/+/, ''),
        journal_path: String(p.journal_path || '').replace(/\\/g, '/').replace(/^\/+/, ''),
        tasks_open: Number(p.tasks_open || 0),
        tasks_done: Number(p.tasks_done || 0),
        tasks_overdue: Number(p.tasks_overdue || 0),
        docs_count: Number(p.docs_count || 0),
        progress: Number(p.progress || 0),
      };
    });
  }

  // Bug Fix #1: merge crm.companies, crm.employees, crm.contacts (+ fallback crm.people / bundle.contacts)
  function getContactsList() {
    const b = state.bundle || {};
    const crm = b.crm || {};
    const out = [];
    const seen = new Set();

    function collectPhones(item) {
      const list = [];
      const push = (v) => {
        const s = String(v || '').trim();
        if (s && !list.includes(s)) list.push(s);
      };
      push(item.mobile);
      push(item.phone);
      if (Array.isArray(item.phones)) item.phones.forEach(push);
      else if (typeof item.phones === 'string') item.phones.split(/[,;]/).forEach(push);
      return list;
    }

    function addEntry(item, kind, idx) {
      if (!item || typeof item !== 'object') return;
      const name = String(item.fio || item.name || item.company || item.title || '').trim();
      if (!name) return;
      const phones = collectPhones(item);
      const primaryPhone = String(item.mobile || item.phone || phones[0] || '').trim();
      const email = String(item.email || (Array.isArray(item.emails) ? item.emails[0] : '') || '').trim();
      const org = String(item.org || item.company || '').trim();
      const role = String(item.role || item.position || item.profile || '').trim();
      const unit = String(item.unit || item.department || '').trim();
      const key = `${kind}|${name.toLowerCase()}|${primaryPhone}|${email.toLowerCase()}`;
      if (seen.has(key)) return;
      seen.add(key);

      out.push({
        id: `${kind}_${idx}_${out.length}`,
        kind, // 'contractor' | 'employee'
        name,
        role,
        org: org && org !== name ? org : '',
        unit,
        phone: primaryPhone,
        phones,
        email,
        city: String(item.city || '').trim(),
        profile: String(item.profile || item.specialization || '').trim(),
        projects: Array.isArray(item.projects) ? item.projects : (item.projects ? [String(item.projects)] : []),
        notes: String(item.notes || '').trim(),
      });
    }

    if (Array.isArray(crm.employees)) {
      crm.employees.forEach((e, i) => addEntry(e, 'employee', i));
    }
    if (Array.isArray(crm.contacts)) {
      crm.contacts.forEach((c, i) => addEntry(c, 'contractor', i));
    }
    if (Array.isArray(crm.companies)) {
      crm.companies.forEach((c, i) => addEntry(c, 'contractor', i));
    }
    if (Array.isArray(crm.people)) {
      crm.people.forEach((p, i) => {
        const k = String(p.kind || p.type || '').toLowerCase() === 'employee' ? 'employee' : 'contractor';
        addEntry(p, k, i);
      });
    }
    if (Array.isArray(b.contacts)) {
      b.contacts.forEach((c, i) => {
        const k = String(c.kind || c.type || '').toLowerCase() === 'employee' ? 'employee' : 'contractor';
        addEntry(c, k, i);
      });
    }

    return out.sort((a, b2) => a.name.localeCompare(b2.name, 'ru'));
  }

  function cleanInboxTitle(rawName) {
    return String(rawName || '')
      .replace(/\.md$/i, '')
      .replace(/^\d{4}-\d{2}-\d{2}(?:[_ ]\d{4,6})?\s*[—\-_]\s*/, '')
      .trim() || String(rawName || 'Карточка');
  }

  function detectAttKind(path) {
    const low = String(path || '').toLowerCase();
    if (/\.(jpe?g|png|webp|gif|heic)$/.test(low)) return 'photo';
    if (/\.(m4a|mp3|ogg|wav|aac|opus)$/.test(low)) return 'audio';
    return 'file';
  }

  function getInboxList() {
    const byPath = new Map();
    const putEntry = (rawPath, meta) => {
      const norm = String(rawPath || '').replace(/\\/g, '/').replace(/^\/+/, '');
      if (!norm || !/(^|\/)00_Входящие\//i.test(norm)) return;
      const prev = byPath.get(norm) || {};
      byPath.set(norm, {
        path: norm,
        name: fileBaseName(norm),
        mtime: Math.max(Number(prev.mtime || 0), Number((meta && meta.mtime) || 0)),
        size: Number((meta && meta.size) || prev.size || 0),
      });
    };

    const files = (state.manifest && state.manifest.files) || {};
    for (const rel of Object.keys(files)) {
      putEntry(rel, files[rel]);
    }
    const b = state.bundle || {};
    if (Array.isArray(b.inbox)) {
      for (const entry of b.inbox) {
        if (typeof entry === 'string') putEntry(entry, {});
        else if (entry && entry.path) putEntry(entry.path, entry);
      }
    }

    const folderMap = new Map();
    const loose = [];

    for (const f of byPath.values()) {
      const idx = f.path.search(/(^|\/)00_Входящие\//i);
      const after = f.path.slice(idx).replace(/^\/?00_Входящие\//i, '');
      const parts = after.split('/').filter(Boolean);
      if (parts.length >= 2) {
        const folderName = parts[0];
        const prefix = f.path.slice(0, f.path.length - after.length) + folderName;
        if (!folderMap.has(prefix)) {
          folderMap.set(prefix, { folderName, folder: prefix, files: [] });
        }
        folderMap.get(prefix).files.push(f);
      } else {
        const kind = detectAttKind(f.path);
        const isMd = /\.md$/i.test(f.path);
        loose.push({
          isCard: false,
          folder: '',
          path: f.path,
          name: isMd ? cleanInboxTitle(f.name) : f.name,
          attachments: [],
          allPaths: [f.path],
          mtime: f.mtime,
          size: f.size,
          subtitle: isMd ? 'Заметка' : (kind === 'photo' ? 'Фото' : (kind === 'audio' ? 'Аудио' : (f.size ? formatBytes(f.size) : 'Файл'))),
        });
      }
    }

    const cards = [];
    for (const grp of folderMap.values()) {
      const mdFile = grp.files.find((x) => /\.md$/i.test(x.path));
      const atts = grp.files
        .filter((x) => !/\.md$/i.test(x.path))
        .sort((a, c) => a.name.localeCompare(c.name, 'ru'))
        .map((x) => ({ path: x.path, name: x.name, kind: detectAttKind(x.path), size: x.size }));
      const photos = atts.filter((a) => a.kind === 'photo').length;
      const audios = atts.filter((a) => a.kind === 'audio').length;
      const others = atts.length - photos - audios;
      const subParts = [];
      if (photos > 0) subParts.push(`📷 ${photos} фото`);
      if (audios > 0) subParts.push(`🎙 ${audios} аудио`);
      if (others > 0) subParts.push(`📎 ${others} ф.`);
      const maxMtime = grp.files.reduce((acc, x) => Math.max(acc, x.mtime || 0), 0);
      const primary = mdFile || grp.files[0];
      const titleSource = mdFile ? mdFile.name : grp.folderName;
      cards.push({
        isCard: true,
        folder: grp.folder,
        path: primary.path,
        name: cleanInboxTitle(titleSource),
        attachments: atts,
        allPaths: grp.files.map((x) => x.path),
        mtime: maxMtime,
        size: grp.files.reduce((acc, x) => acc + (x.size || 0), 0),
        subtitle: subParts.length ? subParts.join(' · ') : 'Заметка',
      });
    }

    return cards.concat(loose).sort((a, c) => (c.mtime || 0) - (a.mtime || 0));
  }

  // Bug Fix #4: match manifest files by proj.folder prefix (fallback code/name) + pin card_path & journal_path
  function getProjectDocs(proj) {
    const files = (state.manifest && state.manifest.files) || {};
    const pinned = [];
    const others = [];
    const seen = new Set();

    const addDoc = (path, label, targetArr) => {
      const clean = String(path || '').replace(/\\/g, '/').replace(/^\/+/, '');
      if (!clean || seen.has(clean)) return;
      seen.add(clean);
      const meta = files[clean] || {};
      targetArr.push({
        path: clean,
        name: label || fileBaseName(clean),
        size: Number(meta.size || 0),
        isText: isTextDoc(clean),
        pinned: targetArr === pinned,
      });
    };

    if (proj.card_path) addDoc(proj.card_path, 'Карточка проекта', pinned);
    if (proj.journal_path) addDoc(proj.journal_path, 'Журнал проекта', pinned);

    const folderPrefix = proj.folder ? `${proj.folder.toLowerCase()}/` : '';
    const codeLow = proj.code ? proj.code.toLowerCase() : '';
    const nameLow = proj.name ? proj.name.toLowerCase() : '';

    for (const rel of Object.keys(files)) {
      const norm = rel.replace(/\\/g, '/').replace(/^\/+/, '');
      if (seen.has(norm)) continue;
      const low = norm.toLowerCase();
      let matched = false;
      if (folderPrefix) {
        matched = low.startsWith(folderPrefix);
      } else if (codeLow && codeLow.length >= 2) {
        matched = low.includes(codeLow);
      } else if (nameLow && nameLow.length >= 4) {
        matched = low.includes(nameLow);
      }
      if (matched) addDoc(norm, fileBaseName(norm), others);
    }

    others.sort((a, b) => (a.isText === b.isText ? a.name.localeCompare(b.name, 'ru') : a.isText ? -1 : 1));
    return pinned.concat(others);
  }

  // ---- Actions ----
  // Bug Fix #2: check paired || gdriveConfigured
  function triggerSync(allowBulkDelete) {
    if (!isConnected()) {
      showToast('Сначала подключите Google Диск');
      switchTab('sync');
      return;
    }
    if (state.syncing) return;
    state.syncing = true;
    state.syncPhase = 'Синхронизация...';
    render();
    nativeCall('startSync', vaultId(), Boolean(allowBulkDelete));
  }

  function switchVault(targetVault) {
    const next = targetVault || (vaultId() === 'pbase' ? 'ognenko' : 'pbase');
    if (next === vaultId()) return;
    const cfg = safeJson(nativeCall('setVault', next), null);
    if (cfg) state.config = Object.assign({}, state.config, cfg);
    else state.config.activeVault = next;
    state.homeQuery = '';
    state.projUnit = 'all';
    state.taskProjectFilter = '';
    loadStateFromNative();
    showToast(`Открыта база: ${vaultLabel(next)}`);
    render();
  }

  function setTheme(theme) {
    applyThemeDom(theme);
    nativeCall('setTheme', theme);
    render();
  }

  function switchTab(tab) {
    if (!['home', 'tasks', 'projects', 'contacts', 'sync'].includes(tab)) return;
    state.tab = tab;
    $main.scrollTop = 0;
    render();
  }

  function toggleTaskDone(task) {
    const nextDone = !task.done;
    state.completedLocal[task.id] = nextDone;
    if (nextDone) {
      state.justCompleted = { id: task.id, title: task.title };
      clearTimeout(undoTimer);
      undoTimer = setTimeout(() => {
        state.justCompleted = null;
        if (state.tab === 'tasks') render();
      }, 6000);
      nativeCall('saveTaskComment', vaultId(), task.title, task.project_name || 'Задачи', 'Отмечено выполненным с телефона');
    } else {
      delete state.completedLocal[task.id];
      if (state.justCompleted && state.justCompleted.id === task.id) state.justCompleted = null;
    }
    render();
  }

  function postponeTask(task, days) {
    const newDue = addDaysIso(task.due || todayIso(), days);
    nativeCall(
      'saveTaskComment',
      vaultId(),
      task.title,
      task.project_name || 'Задачи',
      `Перенести срок на ${newDue} (+${days} дн.)`
    );
    showToast(`Запрос переноса на ${formatShortDue(newDue)} отправлен`);
    closeSheet();
  }

  function openVaultFile(relPath, customTitle) {
    if (!relPath) return;
    if (!isTextDoc(relPath)) {
      nativeCall('openHeavyFile', vaultId(), relPath);
      showToast('Открытие файла...');
      return;
    }
    const res = safeJson(nativeCall('readFile', vaultId(), relPath), null);
    if (!res || !res.ok) {
      showToast((res && res.error) || 'Файл пока не загружен');
      return;
    }
    const title = customTitle || fileBaseName(relPath).replace(/\.md$/i, '');
    openSheet(title, `<div class="md-body">${renderMarkdown(res.content || '')}</div>`);
  }

  // ---- Markdown Renderer (safe, compact) ----
  function renderMarkdown(md) {
    let text = String(md || '').replace(/\r\n/g, '\n');
    // Strip YAML frontmatter
    text = text.replace(/^---\n[\s\S]*?\n---\n?/, '');
    const lines = text.split('\n');
    let html = '';
    let inList = false;
    let inCode = false;

    const inline = (s) => esc(s)
      .replace(/`([^`]+)`/g, '<code>$1</code>')
      .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
      .replace(/\*([^*]+)\*/g, '<em>$1</em>')
      .replace(/\[\[([^\]|]+)\|([^\]]+)\]\]/g, '<strong>$2</strong>')
      .replace(/\[\[([^\]]+)\]\]/g, '<strong>$1</strong>')
      .replace(/\[([^\]]+)\]\((https?:\/\/[^)]+)\)/g, '<a href="$2">$1</a>');

    for (const raw of lines) {
      if (raw.startsWith('```')) {
        if (inList) { html += '</ul>'; inList = false; }
        html += inCode ? '</code></pre>' : '<pre><code>';
        inCode = !inCode;
        continue;
      }
      if (inCode) {
        html += esc(raw) + '\n';
        continue;
      }
      const trimmed = raw.trim();
      if (!trimmed) {
        if (inList) { html += '</ul>'; inList = false; }
        continue;
      }
      if (/^---+$/.test(trimmed)) {
        if (inList) { html += '</ul>'; inList = false; }
        html += '<hr />';
        continue;
      }
      const h = trimmed.match(/^(#{1,3})\s+(.+)$/);
      if (h) {
        if (inList) { html += '</ul>'; inList = false; }
        const lvl = h[1].length;
        html += `<h${lvl}>${inline(h[2])}</h${lvl}>`;
        continue;
      }
      if (trimmed.startsWith('> ')) {
        if (inList) { html += '</ul>'; inList = false; }
        html += `<blockquote>${inline(trimmed.slice(2))}</blockquote>`;
        continue;
      }
      const li = trimmed.match(/^[-*+]\s+(.+)$/);
      if (li) {
        if (!inList) { html += '<ul>'; inList = true; }
        html += `<li>${inline(li[1])}</li>`;
        continue;
      }
      if (inList) { html += '</ul>'; inList = false; }
      html += `<p>${inline(trimmed)}</p>`;
    }
    if (inList) html += '</ul>';
    if (inCode) html += '</code></pre>';
    return html || '<div class="empty-state">Документ пуст</div>';
  }

  // ---- Bottom Sheet Engine ----
  function openSheet(title, bodyHtml, onMount, extraHeadHtml, headActsHtml) {
    state.sheetOpen = true;
    $sheet.innerHTML = `
      <div class="sheet-handle"></div>
      <div class="sheet-head">
        <div class="sheet-title">${esc(title)}${extraHeadHtml || ''}</div>
        <div class="sheet-head-acts">
          ${headActsHtml || ''}
          <button class="sheet-close" type="button" id="sheetCloseBtn" aria-label="Закрыть">×</button>
        </div>
      </div>
      <div class="sheet-body" id="sheetBody">${bodyHtml}</div>
    `;
    $backdrop.classList.add('open');
    const closeBtn = document.getElementById('sheetCloseBtn');
    if (closeBtn) closeBtn.onclick = closeSheet;
    if (typeof onMount === 'function') onMount(document.getElementById('sheetBody'));
  }

  function closeSheet() {
    if (state.audioRecording) {
      stopAudioTimer();
      state.audioRecording = false;
      nativeCall('cancelAudioRecord');
    }
    if (state.cardDraft && state.cardDraft.attachments && state.cardDraft.attachments.length) {
      const paths = state.cardDraft.attachments.map(a => a.tempPath).filter(Boolean);
      if (paths.length) nativeCall('discardDraftFiles', JSON.stringify(paths));
    }
    state.cardDraft = null;
    state.activeCardView = null;
    state.sheetOpen = false;
    $backdrop.classList.remove('open');
  }

  $backdrop.addEventListener('click', (e) => {
    if (e.target === $backdrop) {
      if (state.cardDraft && state.cardDraft.active) return; // keep draft card open until Save or explicit ×
      if (state.activeCardView && (state.activeCardView.isRecording || state.activeCardView.isEditing)) return;
      closeSheet();
    }
  });

  // ---- Capture Sheets ----
  function openQuickCaptureMenu() {
    openSheet('Быстрый ввод', `
      <div class="capture-bar" style="margin-bottom:0">
        <button class="capture-btn" type="button" id="qcPhoto">${ICO.camera}<span>Фото</span></button>
        <button class="capture-btn" type="button" id="qcAudio">${ICO.mic}<span>Голос</span></button>
        <button class="capture-btn" type="button" id="qcNote">${ICO.note}<span>Заметка</span></button>
      </div>
    `, (body) => {
      body.querySelector('#qcPhoto').onclick = () => openPhotoSheet();
      body.querySelector('#qcAudio').onclick = () => openAudioSheet();
      body.querySelector('#qcNote').onclick = () => openNoteSheet();
    });
  }

  function defaultCardTitle(mode) {
    const now = new Date();
    const dd = String(now.getDate()).padStart(2, '0');
    const mm = String(now.getMonth() + 1).padStart(2, '0');
    const hh = String(now.getHours()).padStart(2, '0');
    const mi = String(now.getMinutes()).padStart(2, '0');
    const prefix = mode === 'photo' ? 'Фото' : (mode === 'audio' ? 'Голосовая' : 'Заметка');
    return `${prefix} ${dd}.${mm} ${hh}:${mi}`;
  }

  function openPhotoSheet() { openInboxCardSheet('photo'); }
  function openAudioSheet() { openInboxCardSheet('audio'); }
  function openNoteSheet() { openInboxCardSheet('note'); }

  function stopAudioTimer() {
    if (state.audioTimer) {
      clearInterval(state.audioTimer);
      state.audioTimer = null;
    }
  }

  function formatTimer(sec) {
    const m = String(Math.floor(sec / 60)).padStart(2, '0');
    const s = String(sec % 60).padStart(2, '0');
    return `${m}:${s}`;
  }

  function openInboxCardSheet(initialMode) {
    // Initialize or preserve active draft card
    state.cardDraft = {
      active: true,
      title: defaultCardTitle(initialMode),
      body: '',
      attachments: [], // { id, kind: 'photo'|'audio', tempPath, filename, previewDataUrl, durationSec, caption }
      recording: false,
    };

    openSheet('Новая карточка во входящие', `
      <label class="field-label" for="cardTitle">Название карточки</label>
      <input class="field-input" id="cardTitle" type="text" value="${esc(state.cardDraft.title)}" placeholder="Название карточки..." />

      <label class="field-label" for="cardBody">Текст и заметки</label>
      <textarea class="field-textarea" id="cardBody" rows="4" placeholder="Описание, договорённости, что нужно сделать..."></textarea>

      <div id="cardRecPanel" class="card-rec-panel hidden">
        <div class="card-rec-left">
          <span class="rec-dot"></span>
          <span class="tabular" id="cardRecTimer" style="font-weight:700;font-size:16px">00:00</span>
          <span class="muted-text" style="font-size:12.5px">Идёт запись…</span>
        </div>
        <div class="card-rec-acts">
          <button class="btn btn-sm btn-ghost" type="button" id="btnCardRecCancel">Отмена</button>
          <button class="btn btn-sm btn-primary" type="button" id="btnCardRecStop">Готово</button>
        </div>
      </div>

      <div id="cardAttList" class="card-att-list"></div>

      <div class="card-add-row">
        <button class="btn btn-sm" type="button" id="btnCardAddPhoto">${ICO.camera}<span>+ Фото</span></button>
        <button class="btn btn-sm" type="button" id="btnCardAddAudio">${ICO.mic}<span>+ Голос</span></button>
      </div>

      <div class="btn-row" style="margin-top:14px">
        <button class="btn btn-primary" type="button" id="btnSaveInboxCard">Сохранить во входящие</button>
      </div>
    `, (body) => {
      const titleEl = body.querySelector('#cardTitle');
      const bodyEl = body.querySelector('#cardBody');

      titleEl.oninput = () => { if (state.cardDraft) state.cardDraft.title = titleEl.value; };
      bodyEl.oninput = () => { if (state.cardDraft) state.cardDraft.body = bodyEl.value; };

      body.querySelector('#btnCardAddPhoto').onclick = () => {
        if (state.cardDraft && state.cardDraft.recording) {
          showToast('Сначала остановите запись голоса');
          return;
        }
        nativeCall('capturePhotoToDraft', vaultId());
      };

      body.querySelector('#btnCardAddAudio').onclick = () => {
        if (state.cardDraft && state.cardDraft.recording) return;
        nativeCall('startAudioRecord', vaultId());
        setAudioUiRecording(true);
      };

      body.querySelector('#btnCardRecCancel').onclick = () => {
        stopAudioTimer();
        if (state.cardDraft) state.cardDraft.recording = false;
        setAudioUiRecording(false);
        nativeCall('cancelAudioRecord');
      };

      body.querySelector('#btnCardRecStop').onclick = () => {
        stopAudioTimer();
        if (state.cardDraft) state.cardDraft.recording = false;
        setAudioUiRecording(false);
        nativeCall('stopAudioToDraft');
      };

      body.querySelector('#btnSaveInboxCard').onclick = () => {
        const draft = state.cardDraft;
        if (!draft) return;
        if (draft.recording) {
          showToast('Сначала нажмите «Готово» на записи голоса');
          return;
        }
        const title = (titleEl.value || '').trim();
        const text = (bodyEl.value || '').trim();
        if (!title && !text && draft.attachments.length === 0) {
          showToast('Добавьте текст, фото или запись');
          return;
        }
        const attPayload = draft.attachments.map(a => ({
          kind: a.kind,
          tempPath: a.tempPath,
          caption: (a.caption || '').trim(),
          durationSec: a.durationSec || 0,
          takenAt: a.takenAt || '',
          lat: typeof a.lat === 'number' ? a.lat : null,
          lon: typeof a.lon === 'number' ? a.lon : null,
          address: a.address || '',
        }));
        const raw = nativeCall('saveInboxCard', vaultId(), title || defaultCardTitle('note'), text, JSON.stringify(attPayload));
        const res = safeJson(raw, { ok: true });
        if (res && res.ok) {
          state.cardDraft = null;
          loadStateFromNative();
          showToast('Карточка сохранена во входящие');
          closeSheet();
          render();
        } else {
          showToast((res && res.error) || 'Не удалось сохранить карточку');
        }
      };

      renderCardAttachments();

      // Trigger initial capture action right away while keeping the card open!
      if (initialMode === 'photo') {
        setTimeout(() => nativeCall('capturePhotoToDraft', vaultId()), 120);
      } else if (initialMode === 'audio') {
        setTimeout(() => {
          nativeCall('startAudioRecord', vaultId());
          setAudioUiRecording(true);
        }, 120);
      } else {
        setTimeout(() => bodyEl.focus(), 180);
      }
    });
  }

  function renderCardAttachments() {
    const host = document.getElementById('cardAttList');
    const draft = state.cardDraft;
    if (!host || !draft) return;
    if (!draft.attachments.length) {
      host.innerHTML = '';
      return;
    }
    host.innerHTML = draft.attachments.map((att, idx) => {
      if (att.kind === 'photo') {
        const geoParts = [];
        if (att.takenAt) geoParts.push(att.takenAt);
        if (att.address) {
          geoParts.push(att.address);
        } else if (typeof att.lat === 'number' && typeof att.lon === 'number') {
          geoParts.push(`${att.lat.toFixed(5)}, ${att.lon.toFixed(5)}`);
        }
        return `
          <div class="card-att-item">
            <div class="card-att-head">
              ${att.previewDataUrl ? `<img class="card-att-thumb" src="${att.previewDataUrl}" alt="Фото" />` : `<div class="card-att-thumb card-att-thumb-empty">${ICO.camera}</div>`}
              <div class="card-att-meta">
                <div class="card-att-name">Фото ${idx + 1}</div>
                ${geoParts.length ? `<div class="card-att-geo">📍 ${esc(geoParts.join(' · '))}</div>` : ''}
                <input class="field-input card-att-cap" type="text" data-att-idx="${idx}" value="${esc(att.caption || '')}" placeholder="Подпись к фото…" />
              </div>
              <button class="sheet-close" type="button" data-att-del="${idx}" aria-label="Удалить">×</button>
            </div>
          </div>
        `;
      }
      return `
        <div class="card-att-item">
          <div class="card-att-head">
            <div class="card-att-audio-ico">${ICO.mic}</div>
            <div class="card-att-meta">
              <div class="card-att-name">Голосовая запись · <span class="tabular">${formatTimer(att.durationSec || 0)}</span></div>
              <input class="field-input card-att-cap" type="text" data-att-idx="${idx}" value="${esc(att.caption || '')}" placeholder="Подпись к записи…" />
            </div>
            <button class="sheet-close" type="button" data-att-del="${idx}" aria-label="Удалить">×</button>
          </div>
        </div>
      `;
    }).join('');

    host.querySelectorAll('[data-att-idx]').forEach((inp) => {
      inp.oninput = () => {
        const i = Number(inp.getAttribute('data-att-idx'));
        if (state.cardDraft && state.cardDraft.attachments[i]) {
          state.cardDraft.attachments[i].caption = inp.value;
        }
      };
    });
    host.querySelectorAll('[data-att-del]').forEach((btn) => {
      btn.onclick = () => {
        const i = Number(btn.getAttribute('data-att-del'));
        if (!state.cardDraft) return;
        const removed = state.cardDraft.attachments.splice(i, 1);
        if (removed.length && removed[0].tempPath) {
          nativeCall('discardDraftFiles', JSON.stringify([removed[0].tempPath]));
        }
        renderCardAttachments();
      };
    });
  }

  function setAudioUiRecording(active) {
    state.audioRecording = active;
    if (state.cardDraft) state.cardDraft.recording = active;
    const panel = document.getElementById('cardRecPanel');
    const timer = document.getElementById('cardRecTimer');
    if (active) {
      if (panel) panel.classList.remove('hidden');
      state.audioSec = 0;
      if (timer) timer.textContent = '00:00';
      stopAudioTimer();
      state.audioTimer = setInterval(() => {
        state.audioSec += 1;
        const el = document.getElementById('cardRecTimer');
        if (el) el.textContent = formatTimer(state.audioSec);
      }, 1000);
    } else {
      stopAudioTimer();
      if (panel) panel.classList.add('hidden');
    }
  }

  // ---- Detail Bottom Sheets ----
  function openTaskSheet(task) {
    const meta = [];
    if (task.project_name) meta.push(`<div class="kv-item"><div class="kv-k">Проект</div><div class="kv-v">${esc(task.project_name)}</div></div>`);
    if (task.due) meta.push(`<div class="kv-item"><div class="kv-k">Срок</div><div class="kv-v tabular">${esc(formatShortDue(task.due))} (${esc(task.due)})</div></div>`);
    if (task.assignee) meta.push(`<div class="kv-item"><div class="kv-k">Ответственный</div><div class="kv-v">${esc(task.assignee)}</div></div>`);

    openSheet('Задача', `
      <div style="font-size:16px;font-weight:700;margin-bottom:10px;line-height:1.35">${esc(task.title)}</div>
      ${meta.length ? `<div class="kv-grid">${meta.join('')}</div>` : ''}
      ${task.notes ? `<div class="card card-pad" style="margin-bottom:12px"><div class="card-sub">${esc(task.notes)}</div></div>` : ''}
      <button class="btn btn-primary" type="button" id="btnTaskToggle">${task.done ? 'Вернуть в работу' : '✓ Выполнить задачу'}</button>
      <div class="btn-row">
        <button class="btn" type="button" id="btnTaskDay">+1 день</button>
        <button class="btn" type="button" id="btnTaskWeek">+1 неделя</button>
      </div>
      <label class="field-label" for="taskCommentInp">Комментарий в разбор (#к-разбору)</label>
      <textarea class="field-textarea" id="taskCommentInp" style="min-height:84px" placeholder="Уточнение, статус или поручение..."></textarea>
      <div class="btn-row">
        <button class="btn" type="button" id="btnSendComment">Отправить комментарий</button>
      </div>
    `, (body) => {
      body.querySelector('#btnTaskToggle').onclick = () => {
        toggleTaskDone(task);
        closeSheet();
      };
      body.querySelector('#btnTaskDay').onclick = () => postponeTask(task, 1);
      body.querySelector('#btnTaskWeek').onclick = () => postponeTask(task, 7);
      body.querySelector('#btnSendComment').onclick = () => {
        const txt = body.querySelector('#taskCommentInp').value.trim();
        if (!txt) {
          showToast('Введите текст комментария');
          return;
        }
        nativeCall('saveTaskComment', vaultId(), task.title, task.project_name || 'Задачи', txt);
        loadStateFromNative();
        showToast('Комментарий отправлен в #к-разбору');
        closeSheet();
        render();
      };
    });
  }

  function openProjectSheet(proj, initialTab) {
    let activeSub = initialTab || 'overview';
    const allTasks = getTasksList().filter((t) =>
      !t.done && (
        (proj.code && t.project_code === proj.code) ||
        (proj.name && t.project_name === proj.name)
      )
    );
    const docs = getProjectDocs(proj);

    const badgeCls = proj.status_group === 'active'
      ? 'badge-sage'
      : proj.status_group === 'prep'
        ? 'badge-warn'
        : '';
    const extraHead = `<div style="display:flex;gap:6px;flex-wrap:wrap;margin-top:4px">${proj.code ? `<span class="badge">${esc(proj.code)}</span>` : ''}<span class="badge ${badgeCls}">${esc(proj.status)}</span></div>`;

    const renderSub = (container) => {
      let content = '';
      if (activeSub === 'overview') {
        const kvs = [];
        if (proj.unit) kvs.push(`<div class="kv-item"><div class="kv-k">Подразделение</div><div class="kv-v">${esc(proj.unit)}</div></div>`);
        if (proj.contractor) kvs.push(`<div class="kv-item"><div class="kv-k">Подрядчик</div><div class="kv-v">${esc(proj.contractor)}</div></div>`);
        if (proj.display_amount) kvs.push(`<div class="kv-item"><div class="kv-k">Бюджет</div><div class="kv-v tabular">${esc(proj.display_amount)}</div></div>`);
        if (proj.deadline_note) kvs.push(`<div class="kv-item"><div class="kv-k">Срок</div><div class="kv-v">${esc(proj.deadline_note)}</div></div>`);
        if (proj.last_journal_entry) kvs.push(`<div class="kv-item full"><div class="kv-k">Последняя запись</div><div class="kv-v">${esc(proj.last_journal_entry)}</div></div>`);

        content = `
          ${proj.summary ? `<div class="card card-pad"><div class="card-sub" style="color:var(--text)">${esc(proj.summary)}</div></div>` : ''}
          ${kvs.length ? `<div class="kv-grid">${kvs.join('')}</div>` : ''}
          <div class="btn-row">
            ${proj.card_path ? '<button class="btn btn-primary" type="button" id="btnOpenCard">Карточка проекта</button>' : ''}
            ${proj.journal_path ? '<button class="btn" type="button" id="btnOpenJournal">Журнал проекта</button>' : ''}
          </div>
        `;
      } else if (activeSub === 'tasks') {
        content = allTasks.length
          ? `<div class="card">${allTasks.map((t, i) => renderTaskRowHtml(t, `pt_${i}`)).join('')}</div>`
          : '<div class="empty-state">Активных задач по проекту нет</div>';
      } else {
        content = docs.length
          ? `<div class="card">${docs.map((d, i) => `
              <button class="list-row" type="button" data-doc-idx="${i}">
                <div class="list-main">
                  <div class="list-title">${esc(d.name)}</div>
                  <div class="list-sub">${d.pinned ? 'Основной документ' : (d.isText ? 'Заметка' : 'Вложение')}</div>
                </div>
                <span class="badge ${d.isText ? 'badge-accent' : ''}">${d.isText ? 'Читать' : `${formatBytes(d.size)} · Открыть`}</span>
              </button>
            `).join('')}</div>`
          : '<div class="empty-state">Документы проекта пока не загружены</div>';
      }

      container.innerHTML = `
        <div class="seg-ctrl">
          <button class="seg-btn ${activeSub === 'overview' ? 'active' : ''}" type="button" data-sub="overview">Обзор</button>
          <button class="seg-btn ${activeSub === 'tasks' ? 'active' : ''}" type="button" data-sub="tasks">Задачи (${allTasks.length})</button>
          <button class="seg-btn ${activeSub === 'docs' ? 'active' : ''}" type="button" data-sub="docs">Документы (${docs.length})</button>
        </div>
        ${content}
      `;

      container.querySelectorAll('[data-sub]').forEach((btn) => {
        btn.onclick = () => {
          activeSub = btn.getAttribute('data-sub');
          renderSub(container);
        };
      });

      const btnCard = container.querySelector('#btnOpenCard');
      if (btnCard) btnCard.onclick = () => openVaultFile(proj.card_path, `${proj.name} — Карточка`);
      const btnJournal = container.querySelector('#btnOpenJournal');
      if (btnJournal) btnJournal.onclick = () => openVaultFile(proj.journal_path, `${proj.name} — Журнал`);

      container.querySelectorAll('[data-doc-idx]').forEach((btn) => {
        btn.onclick = () => {
          const d = docs[Number(btn.getAttribute('data-doc-idx'))];
          if (d) openVaultFile(d.path, d.name);
        };
      });

      bindTaskRows(container, allTasks, 'pt_', () => {
        const idx = allTasks.findIndex((x) => state.completedLocal[x.id]);
        if (idx >= 0) allTasks.splice(idx, 1);
        renderSub(container);
      });
    };

    openSheet(proj.name, '', renderSub, extraHead);
  }

  function openContactSheet(c) {
    const kvs = [];
    if (c.role) kvs.push(`<div class="kv-item"><div class="kv-k">Должность / профиль</div><div class="kv-v">${esc(c.role)}</div></div>`);
    if (c.org) kvs.push(`<div class="kv-item"><div class="kv-k">Организация</div><div class="kv-v">${esc(c.org)}</div></div>`);
    if (c.unit) kvs.push(`<div class="kv-item"><div class="kv-k">Подразделение</div><div class="kv-v">${esc(c.unit)}</div></div>`);
    if (c.city) kvs.push(`<div class="kv-item"><div class="kv-k">Город</div><div class="kv-v">${esc(c.city)}</div></div>`);
    if (c.projects && c.projects.length) {
      kvs.push(`<div class="kv-item full"><div class="kv-k">Проекты</div><div class="kv-v">${esc(c.projects.join(', '))}</div></div>`);
    }

    const phonesHtml = c.phones.length
      ? `<div class="card">${c.phones.map((p, i) => `
          <button class="list-row" type="button" data-call-idx="${i}">
            <div class="list-main">
              <div class="list-title tabular">${esc(p)}</div>
              <div class="list-sub">Телефон</div>
            </div>
            <span class="badge badge-sage">Позвонить</span>
          </button>
        `).join('')}</div>`
      : '';

    const emailHtml = c.email
      ? `<div class="card"><button class="list-row" type="button" id="btnContactMailRow">
          <div class="list-main">
            <div class="list-title">${esc(c.email)}</div>
            <div class="list-sub">Электронная почта</div>
          </div>
          <span class="badge">Написать</span>
        </button></div>`
      : '';

    const kindBadge = c.kind === 'employee'
      ? '<div style="margin-top:4px"><span class="badge badge-blue">Сотрудник</span></div>'
      : '<div style="margin-top:4px"><span class="badge badge-accent">Подрядчик</span></div>';

    openSheet(c.name, `
      ${kvs.length ? `<div class="kv-grid">${kvs.join('')}</div>` : ''}
      ${phonesHtml}
      ${emailHtml}
      ${c.notes ? `<div class="card card-pad"><div class="card-sub">${esc(c.notes)}</div></div>` : ''}
      <div class="btn-row">
        ${c.phone ? '<button class="btn btn-primary" type="button" id="btnCallMain">Позвонить</button>' : ''}
        ${c.email ? '<button class="btn" type="button" id="btnMailMain">Написать</button>' : ''}
      </div>
    `, (body) => {
      body.querySelectorAll('[data-call-idx]').forEach((el) => {
        el.onclick = () => nativeCall('callPhone', c.phones[Number(el.getAttribute('data-call-idx'))]);
      });
      const mr = body.querySelector('#btnContactMailRow');
      if (mr) mr.onclick = () => nativeCall('sendEmail', c.email);
      const cm = body.querySelector('#btnCallMain');
      if (cm) cm.onclick = () => nativeCall('callPhone', c.phone);
      const mm = body.querySelector('#btnMailMain');
      if (mm) mm.onclick = () => nativeCall('sendEmail', c.email);
    }, kindBadge);
  }

  const PENCIL_ICO = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20h9"/><path d="M16.5 3.5a2.121 2.121 0 0 1 3 3L7 19l-4 1 1-4L16.5 3.5z"/></svg>';
  const PAPERCLIP_ICO = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21.44 11.05l-9.19 9.19a6 6 0 0 1-8.49-8.49l9.19-9.19a4 4 0 0 1 5.66 5.66l-9.2 9.19a2 2 0 0 1-2.83-2.83l8.49-8.48"/></svg>';
  const TRASH_ICO = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="3 6 5 6 21 6"/><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6"/><path d="M10 11v6"/><path d="M14 11v6"/><path d="M9 6V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2"/></svg>';

  function splitFrontmatter(raw) {
    const text = String(raw || '').replace(/\r\n/g, '\n');
    const m = text.match(/^(---\n[\s\S]*?\n---\n?)/);
    if (m) return { frontmatter: m[1], body: text.slice(m[1].length) };
    return { frontmatter: '', body: text };
  }

  function resolveCardAttPath(item, refName) {
    const cleanRef = String(refName || '').trim().split('|')[0].trim();
    const lowRef = cleanRef.toLowerCase();
    const atts = item.attachments || [];
    const found = atts.find((a) => a.name.toLowerCase() === lowRef || a.path.toLowerCase() === lowRef);
    if (found) return found.path;
    if (item.folder) return `${item.folder}/${cleanRef}`;
    return cleanRef;
  }

  function renderCardMarkdown(bodyMd, item) {
    const embedded = new Set();
    const lines = String(bodyMd || '').replace(/\r\n/g, '\n').split('\n');
    let html = '';
    let inList = false;

    const inline = (s) => esc(s)
      .replace(/`([^`]+)`/g, '<code>$1</code>')
      .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
      .replace(/\*([^*]+)\*/g, '<em>$1</em>')
      .replace(/\[\[([^\]|]+)\|([^\]]+)\]\]/g, '<strong>$2</strong>')
      .replace(/\[\[([^\]]+)\]\]/g, '<strong>$1</strong>')
      .replace(/\[([^\]]+)\]\((https?:\/\/[^)]+)\)/g, '<a href="$2">$1</a>');

    for (const raw of lines) {
      const embedMatch = raw.match(/!\[\[([^\]]+)\]\]/);
      if (embedMatch) {
        if (inList) { html += '</ul>'; inList = false; }
        const ref = embedMatch[1].trim();
        const attPath = resolveCardAttPath(item, ref);
        const fname = fileBaseName(attPath);
        const kind = detectAttKind(attPath);
        embedded.add(attPath);
        const rest = raw.replace(/^[-*+]\s+/, '').replace(embedMatch[0], '').trim();
        if (kind === 'photo') {
          const preview = nativeCall('readImagePreview', vaultId(), attPath) || '';
          if (preview) {
            html += `<img class="card-view-img" data-open-att="${esc(attPath)}" src="${preview}" alt="${esc(fname)}" />`;
          } else {
            html += `<button type="button" class="card-view-audio" data-open-att="${esc(attPath)}">${ICO.camera}<span>Открыть ${esc(fname)}</span></button>`;
          }
        } else {
          html += `<button type="button" class="card-view-audio" data-open-att="${esc(attPath)}">${ICO.mic}<span>Слушать ${esc(fname)}</span></button>`;
        }
        if (rest) html += `<p>${inline(rest)}</p>`;
        continue;
      }

      const trimmed = raw.trim();
      if (!trimmed) {
        if (inList) { html += '</ul>'; inList = false; }
        continue;
      }
      const h = trimmed.match(/^(#{1,3})\s+(.+)$/);
      if (h) {
        if (inList) { html += '</ul>'; inList = false; }
        html += `<h${h[1].length}>${inline(h[2])}</h${h[1].length}>`;
        continue;
      }
      const li = trimmed.match(/^[-*+]\s+(.+)$/);
      if (li) {
        if (!inList) { html += '<ul>'; inList = true; }
        html += `<li>${inline(li[1])}</li>`;
        continue;
      }
      if (inList) { html += '</ul>'; inList = false; }
      html += `<p>${inline(trimmed)}</p>`;
    }
    if (inList) html += '</ul>';

    const extras = (item.attachments || []).filter((a) => !embedded.has(a.path));
    if (extras.length) {
      html += '<h3>Вложения</h3>';
      for (const a of extras) {
        if (a.kind === 'photo') {
          const preview = nativeCall('readImagePreview', vaultId(), a.path) || '';
          if (preview) {
            html += `<img class="card-view-img" data-open-att="${esc(a.path)}" src="${preview}" alt="${esc(a.name)}" />`;
          } else {
            html += `<button type="button" class="card-view-audio" data-open-att="${esc(a.path)}">${ICO.camera}<span>Открыть ${esc(a.name)}</span></button>`;
          }
        } else {
          html += `<button type="button" class="card-view-audio" data-open-att="${esc(a.path)}">${a.kind === 'audio' ? ICO.mic : ICO.note}<span>${esc(a.name)}</span></button>`;
        }
      }
    }
    return html || '<div class="empty-state">Карточка пуста</div>';
  }

  function openInboxCardView(item) {
    if (!item || !item.path) return;
    const isMd = /\.md$/i.test(item.path);
    if (!isMd && (!item.attachments || item.attachments.length === 0)) {
      nativeCall('openLocalOrHeavyFile', vaultId(), item.path);
      return;
    }

    let frontmatter = '';
    let bodyMd = '';
    if (isMd) {
      const res = safeJson(nativeCall('readFile', vaultId(), item.path), null);
      if (res && res.ok) {
        const sp = splitFrontmatter(res.content || '');
        frontmatter = sp.frontmatter;
        bodyMd = sp.body;
      } else {
        bodyMd = '';
      }
    }

    let editMode = false;
    let confirmDel = false;
    let attachMenuOpen = false;

    const persistCurrentEditIfNeeded = () => {
      if (!editMode) return;
      const ta = document.getElementById('cardEditMd');
      if (!ta) return;
      const nextBody = ta.value;
      if (nextBody !== bodyMd) {
        const wr = safeJson(nativeCall('writeFile', vaultId(), item.path, frontmatter + nextBody), { ok: false });
        if (wr && wr.ok) bodyMd = nextBody;
      }
    };

    const handleAddedAttachment = (kind, p) => {
      if (!p || !p.ok) {
        if (p && p.error) showToast(p.error);
        return;
      }
      persistCurrentEditIfNeeded();
      const attPayload = {
        kind,
        tempPath: p.tempPath || '',
        caption: '',
        durationSec: p.durationSec || 0,
        takenAt: p.takenAt || '',
        lat: typeof p.lat === 'number' ? p.lat : null,
        lon: typeof p.lon === 'number' ? p.lon : null,
        address: p.address || '',
      };
      const res = safeJson(nativeCall('appendAttachmentToCard', vaultId(), item.path, JSON.stringify(attPayload)), null);
      if (res && res.ok) {
        const sp = splitFrontmatter(res.updatedMd || (frontmatter + bodyMd));
        frontmatter = sp.frontmatter;
        bodyMd = sp.body;
        item.attachments = item.attachments || [];
        item.attachments.push({ path: res.attPath, name: res.attName, kind, size: p.size || 0 });
        item.allPaths = item.allPaths || [item.path];
        if (!item.allPaths.includes(res.attPath)) item.allPaths.push(res.attPath);
        attachMenuOpen = false;
        if (state.activeCardView) state.activeCardView.isRecording = false;
        loadStateFromNative();
        showToast(kind === 'audio' ? 'Запись добавлена в карточку' : 'Фото добавлено в карточку');
        draw();
        render();
      } else {
        showToast((res && res.error) || 'Не удалось добавить вложение');
      }
    };

    const draw = () => {
      state.activeCardView = {
        item,
        isEditing: editMode,
        isRecording: state.audioRecording,
        onPhotoAdded: (p) => handleAddedAttachment('photo', p),
        onAudioAdded: (p) => handleAddedAttachment('audio', p),
      };

      const headActs = (isMd ? `<button class="sheet-close" type="button" id="btnCardAttachToggle" aria-label="Добавить в карточку" title="Добавить фото, голос или текст">${PAPERCLIP_ICO}</button>` : '')
        + (isMd ? `<button class="sheet-close" type="button" id="btnCardEditToggle" aria-label="Редактировать" title="Редактировать">${PENCIL_ICO}</button>` : '')
        + `<button class="sheet-close" type="button" id="btnCardDelete" aria-label="Удалить" title="Удалить">${TRASH_ICO}</button>`;

      let content = '';
      if (confirmDel) {
        content += `
          <div class="card-confirm-bar">
            <div class="card-confirm-txt">Удалить карточку (${(item.allPaths || [item.path]).length} ф.) из входящих?</div>
            <div class="btn-row" style="margin-top:0">
              <button class="btn btn-sm" type="button" id="btnCardDelCancel">Отмена</button>
              <button class="btn btn-sm btn-danger" type="button" id="btnCardDelConfirm">Удалить</button>
            </div>
          </div>
        `;
      }

      if (attachMenuOpen) {
        content += `
          <div class="card-attach-menu">
            <button class="btn btn-sm" type="button" id="btnCardAttPhoto">${ICO.camera}<span>+ Фото</span></button>
            <button class="btn btn-sm" type="button" id="btnCardAttAudio">${ICO.mic}<span>+ Голос</span></button>
            <button class="btn btn-sm" type="button" id="btnCardAttText">${ICO.note}<span>+ Текст</span></button>
          </div>
        `;
      }

      content += `
        <div id="cardRecPanel" class="card-rec-panel ${state.audioRecording ? '' : 'hidden'}">
          <div class="card-rec-left">
            <span class="rec-dot"></span>
            <span class="tabular" id="cardRecTimer" style="font-weight:700;font-size:16px">${formatTimer(state.audioSec || 0)}</span>
            <span class="muted-text" style="font-size:12.5px">Идёт запись…</span>
          </div>
          <div class="card-rec-acts">
            <button class="btn btn-sm btn-ghost" type="button" id="btnCardRecCancel">Отмена</button>
            <button class="btn btn-sm btn-primary" type="button" id="btnCardRecStop">Готово</button>
          </div>
        </div>
      `;

      if (editMode) {
        content += `
          <label class="field-label" for="cardEditMd">Текст карточки</label>
          <textarea class="field-textarea" id="cardEditMd" rows="12" style="min-height:240px">${esc(bodyMd)}</textarea>
          <div class="btn-row">
            <button class="btn" type="button" id="btnCardEditCancel">Отмена</button>
            <button class="btn btn-primary" type="button" id="btnCardEditSave">Сохранить изменения</button>
          </div>
        `;
      } else {
        content += `<div class="md-body">${renderCardMarkdown(bodyMd, item)}</div>`;
      }

      openSheet(item.name || 'Карточка', content, (body) => {
        const attToggle = document.getElementById('btnCardAttachToggle');
        if (attToggle) {
          attToggle.onclick = () => {
            if (editMode) {
              const ta = document.getElementById('cardEditMd');
              if (ta) bodyMd = ta.value;
            }
            attachMenuOpen = !attachMenuOpen;
            confirmDel = false;
            draw();
          };
        }
        const attPhoto = document.getElementById('btnCardAttPhoto');
        if (attPhoto) {
          attPhoto.onclick = () => {
            if (state.audioRecording) {
              showToast('Сначала остановите запись голоса');
              return;
            }
            nativeCall('capturePhotoToDraft', vaultId());
          };
        }
        const attAudio = document.getElementById('btnCardAttAudio');
        if (attAudio) {
          attAudio.onclick = () => {
            if (state.audioRecording) return;
            attachMenuOpen = false;
            nativeCall('startAudioRecord', vaultId());
            setAudioUiRecording(true);
            if (state.activeCardView) state.activeCardView.isRecording = true;
            draw();
          };
        }
        const attText = document.getElementById('btnCardAttText');
        if (attText) {
          attText.onclick = () => {
            const now = new Date();
            const stamp = `${String(now.getDate()).padStart(2, '0')}.${String(now.getMonth() + 1).padStart(2, '0')} ${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`;
            if (editMode) {
              const ta = document.getElementById('cardEditMd');
              if (ta) bodyMd = ta.value;
            }
            bodyMd = `${bodyMd.trimEnd()}\n\n### Дополнение (${stamp})\n`;
            editMode = true;
            attachMenuOpen = false;
            draw();
            setTimeout(() => {
              const ta2 = document.getElementById('cardEditMd');
              if (ta2) {
                ta2.focus();
                ta2.setSelectionRange(ta2.value.length, ta2.value.length);
              }
            }, 60);
          };
        }
        const recCancel = document.getElementById('btnCardRecCancel');
        if (recCancel) {
          recCancel.onclick = () => {
            stopAudioTimer();
            setAudioUiRecording(false);
            if (state.activeCardView) state.activeCardView.isRecording = false;
            nativeCall('cancelAudioRecord');
          };
        }
        const recStop = document.getElementById('btnCardRecStop');
        if (recStop) {
          recStop.onclick = () => {
            stopAudioTimer();
            setAudioUiRecording(false);
            if (state.activeCardView) state.activeCardView.isRecording = false;
            nativeCall('stopAudioToDraft');
          };
        }
        const editBtn = document.getElementById('btnCardEditToggle');
        if (editBtn) {
          editBtn.onclick = () => {
            editMode = !editMode;
            confirmDel = false;
            draw();
          };
        }
        const delBtn = document.getElementById('btnCardDelete');
        if (delBtn) {
          delBtn.onclick = () => {
            confirmDel = !confirmDel;
            draw();
          };
        }
        const delCancel = document.getElementById('btnCardDelCancel');
        if (delCancel) delCancel.onclick = () => { confirmDel = false; draw(); };
        const delConfirm = document.getElementById('btnCardDelConfirm');
        if (delConfirm) {
          delConfirm.onclick = () => {
            const paths = item.allPaths && item.allPaths.length ? item.allPaths : [item.path];
            nativeCall('deleteInboxFiles', vaultId(), JSON.stringify(paths));
            loadStateFromNative();
            showToast('Карточка удалена');
            closeSheet();
            render();
          };
        }
        const edCancel = document.getElementById('btnCardEditCancel');
        if (edCancel) edCancel.onclick = () => { editMode = false; draw(); };
        const edSave = document.getElementById('btnCardEditSave');
        if (edSave) {
          edSave.onclick = () => {
            const nextBody = (document.getElementById('cardEditMd') || {}).value || '';
            const fullMd = frontmatter + nextBody;
            const wr = safeJson(nativeCall('writeFile', vaultId(), item.path, fullMd), { ok: false });
            if (wr && wr.ok) {
              bodyMd = nextBody;
              editMode = false;
              showToast('Карточка обновлена');
              draw();
            } else {
              showToast((wr && wr.error) || 'Не удалось сохранить изменения');
            }
          };
        }
        body.querySelectorAll('[data-open-att]').forEach((el) => {
          el.onclick = () => {
            const attPath = el.getAttribute('data-open-att');
            if (attPath) nativeCall('openLocalOrHeavyFile', vaultId(), attPath);
          };
        });
      }, '', headActs);
    };

    draw();
  }

  function openInboxSheet() {
    let selMode = false;
    const selected = new Set();

    const draw = () => {
      const inbox = getInboxList();
      const headAct = inbox.length
        ? `<button class="btn btn-sm btn-ghost" type="button" id="btnInboxToggleSel">${selMode ? 'Готово' : 'Выбрать'}</button>`
        : '';

      let html = '';
      if (!inbox.length) {
        html = '<div class="empty-state">Во входящих пока пусто</div>';
      } else {
        html += `<div class="card">${inbox.map((item, i) => {
          const isSel = selected.has(i);
          if (selMode) {
            return `
              <button class="list-row" type="button" data-inbox-sel="${i}">
                <span class="chk-wrap ${isSel ? 'checked' : ''}"><span class="chk-box"></span></span>
                <div class="list-main">
                  <div class="list-title">${esc(item.name)}</div>
                  <div class="list-sub">${esc(item.subtitle || '')}</div>
                </div>
              </button>
            `;
          }
          return `
            <button class="list-row" type="button" data-inbox-idx="${i}">
              <div class="list-main">
                <div class="list-title">${esc(item.name)}</div>
                <div class="list-sub">${esc(item.subtitle || '')}</div>
              </div>
              <span class="list-chevron">›</span>
            </button>
          `;
        }).join('')}</div>`;

        if (selMode) {
          const allSelected = selected.size === inbox.length;
          html += `
            <div class="inbox-sel-bar">
              <button class="btn btn-sm" type="button" id="btnInboxSelAll">${allSelected ? 'Снять все' : 'Выбрать все'}</button>
              <button class="btn btn-sm btn-danger" type="button" id="btnInboxDelSel"${selected.size ? '' : ' disabled'}>Удалить (${selected.size})</button>
            </div>
          `;
        }
      }

      openSheet(`Входящие (${inbox.length})`, html, (body) => {
        const tog = document.getElementById('btnInboxToggleSel');
        if (tog) {
          tog.onclick = () => {
            selMode = !selMode;
            if (!selMode) selected.clear();
            draw();
          };
        }
        body.querySelectorAll('[data-inbox-idx]').forEach((btn) => {
          btn.onclick = () => {
            const item = inbox[Number(btn.getAttribute('data-inbox-idx'))];
            if (item) openInboxCardView(item);
          };
        });
        body.querySelectorAll('[data-inbox-sel]').forEach((btn) => {
          btn.onclick = () => {
            const i = Number(btn.getAttribute('data-inbox-sel'));
            if (selected.has(i)) selected.delete(i);
            else selected.add(i);
            draw();
          };
        });
        const selAllBtn = document.getElementById('btnInboxSelAll');
        if (selAllBtn) {
          selAllBtn.onclick = () => {
            if (selected.size === inbox.length) selected.clear();
            else inbox.forEach((_, i) => selected.add(i));
            draw();
          };
        }
        const delSelBtn = document.getElementById('btnInboxDelSel');
        if (delSelBtn) {
          delSelBtn.onclick = () => {
            if (!selected.size) return;
            const paths = [];
            selected.forEach((i) => {
              const item = inbox[i];
              if (item) {
                (item.allPaths && item.allPaths.length ? item.allPaths : [item.path]).forEach((p) => paths.push(p));
              }
            });
            nativeCall('deleteInboxFiles', vaultId(), JSON.stringify(paths));
            selected.clear();
            selMode = false;
            loadStateFromNative();
            render();
            showToast('Выбранные файлы удалены');
            draw();
          };
        }
      }, '', headAct);
    };

    draw();
  }

  function openSyncLogSheet() {
    const log = safeJson(nativeCall('getSyncLog'), []) || [];
    const items = Array.isArray(log) ? log : [];
    const html = items.length
      ? `<div class="log-list">${items.map((row) => {
          const ts = typeof row.ts === 'number'
            ? new Date(row.ts).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit', second: '2-digit' })
            : String(row.ts || '');
          const msg = typeof row === 'string' ? row : (row.message || row.msg || '');
          return `<div class="log-line">${ts ? `<span class="tabular">[${esc(ts)}]</span> ` : ''}${esc(msg)}</div>`;
        }).join('')}</div>`
      : '<div class="empty-state">Журнал синхронизации пуст</div>';
    openSheet('Журнал синхронизации', html);
  }

  function openPasteKeySheet() {
    openSheet('Подключение по ключу', `
      <label class="field-label" for="gdriveKeyInp">Вставьте ключ подключения из окна «Телефон» на ПК</label>
      <textarea class="field-textarea" id="gdriveKeyInp" placeholder="Вставьте скопированный ключ..."></textarea>
      <div class="btn-row">
        <button class="btn btn-primary" type="button" id="btnApplyKey">Подключить</button>
      </div>
    `, (body) => {
      body.querySelector('#btnApplyKey').onclick = () => {
        const val = body.querySelector('#gdriveKeyInp').value.trim();
        if (!val) {
          showToast('Вставьте ключ подключения');
          return;
        }
        state.syncing = true;
        state.syncPhase = 'Подключение...';
        nativeCall('applyGDriveKey', val);
        closeSheet();
        render();
      };
    });
  }

  function openProjectFilterSheet(projects) {
    const names = Array.from(new Set(projects.map((p) => p.name).filter(Boolean))).sort((a, b) => a.localeCompare(b, 'ru'));
    const html = `<div class="card">
      <button class="list-row" type="button" data-pf="">
        <div class="list-main"><div class="list-title">Все проекты</div></div>
        ${!state.taskProjectFilter ? '<span class="badge badge-accent">Выбрано</span>' : ''}
      </button>
      ${names.map((n) => `
        <button class="list-row" type="button" data-pf="${esc(n)}">
          <div class="list-main"><div class="list-title">${esc(n)}</div></div>
          ${state.taskProjectFilter === n ? '<span class="badge badge-accent">Выбрано</span>' : ''}
        </button>
      `).join('')}
    </div>`;
    openSheet('Фильтр по проекту', html, (body) => {
      body.querySelectorAll('[data-pf]').forEach((btn) => {
        btn.onclick = () => {
          state.taskProjectFilter = btn.getAttribute('data-pf') || '';
          closeSheet();
          render();
        };
      });
    });
  }

  // ---- Shared Task Row Renderer ----
  function renderTaskRowHtml(t, key) {
    const dueCls = t.bucket === 'overdue' ? 'due-overdue' : (t.bucket === 'today' ? 'due-today' : '');
    const meta = [];
    if (t.project_name) meta.push(`<span>${esc(t.project_name)}</span>`);
    if (t.due) meta.push(`<span class="${dueCls}">${esc(formatShortDue(t.due))}</span>`);
    if (t.assignee) meta.push(`<span>${esc(t.assignee)}</span>`);

    return `
      <div class="task-row ${t.done ? 'done' : ''}" data-task-key="${esc(key)}">
        <button class="chk-wrap ${t.done ? 'checked' : ''} ${!t.done && t.bucket === 'overdue' ? 'overdue' : ''}" type="button" data-chk="${esc(key)}" aria-label="Выполнить">
          <span class="chk-box">${t.done ? '✓' : ''}</span>
        </button>
        <div class="task-main" data-open-task="${esc(key)}">
          <div class="task-title">${esc(t.title)}</div>
          ${meta.length ? `<div class="task-meta">${meta.join('<span>·</span>')}</div>` : ''}
        </div>
      </div>
    `;
  }

  function bindTaskRows(root, list, prefix, onToggled) {
    list.forEach((t, i) => {
      const k = `${prefix}${i}`;
      const chk = root.querySelector(`[data-chk="${k}"]`);
      if (chk) {
        chk.onclick = (e) => {
          e.stopPropagation();
          toggleTaskDone(t);
          if (typeof onToggled === 'function') onToggled(t);
        };
      }
      const open = root.querySelector(`[data-open-task="${k}"]`);
      if (open) open.onclick = () => openTaskSheet(t);
    });
  }

  // ---- Tab 1: Home ----
  function renderHome() {
    const tasks = getTasksList().filter((t) => !t.done);
    const overdue = tasks.filter((t) => t.bucket === 'overdue');
    const todayTasks = tasks.filter((t) => t.bucket === 'today');
    const focusTasks = overdue.concat(todayTasks);
    const projects = getProjectsList();
    const activeProjects = projects.filter((p) => !p.isDone);
    const inbox = getInboxList();
    const manifestCount = Object.keys((state.manifest && state.manifest.files) || {}).length;

    const syncCls = state.syncing ? 'syncing' : (isConnected() ? 'ok' : 'warn');
    const q = state.homeQuery.trim();

    let bodyHtml = '';

    // Header
    bodyHtml += `
      <div class="home-header">
        <div>
          <h1 class="home-title">${esc(vaultLabel())}</h1>
          <div class="home-date">${esc(formatRuDateLong())}</div>
        </div>
        <div class="header-actions">
          <button class="vault-pill" type="button" id="btnVaultSwitch">${esc(vaultShortLabel())} ▾</button>
          <button class="sync-pill ${syncCls}" type="button" id="btnHeaderSync" aria-label="Синхронизация">
            <span class="dot"></span>
            <span class="sync-spin">↻</span>
          </button>
        </div>
      </div>
    `;

    // Global Search
    bodyHtml += `
      <div class="search-box">
        ${ICO.search}
        <input class="search-input" id="homeSearch" type="search" value="${esc(state.homeQuery)}" placeholder="Поиск по проектам, задачам и файлам..." />
        ${q ? '<button class="search-clear" type="button" id="homeSearchClear" aria-label="Очистить">×</button>' : ''}
      </div>
    `;

    // Search results mode
    if (q) {
      const ql = q.toLowerCase();
      const mProj = projects.filter((p) => (p.name + ' ' + p.code + ' ' + p.unit + ' ' + p.contractor).toLowerCase().includes(ql)).slice(0, 8);
      const mTask = tasks.filter((t) => (t.title + ' ' + t.project_name + ' ' + t.assignee).toLowerCase().includes(ql)).slice(0, 10);
      const mCont = getContactsList().filter((c) => (c.name + ' ' + c.org + ' ' + c.role + ' ' + c.phone).toLowerCase().includes(ql)).slice(0, 8);
      const mFiles = safeJson(nativeCall('searchVault', vaultId(), q), []) || [];

      if (!mProj.length && !mTask.length && !mCont.length && !mFiles.length) {
        bodyHtml += '<div class="empty-state">Ничего не найдено</div>';
      } else {
        if (mProj.length) {
          bodyHtml += `<div class="sec-head"><span class="sec-title">Проекты (${mProj.length})</span></div><div class="card">${mProj.map((p, i) => `
            <button class="list-row" type="button" data-sp="${i}">
              <div class="list-main">
                <div class="list-title">${esc(p.name)}</div>
                <div class="list-sub">${esc([p.unit, p.code, p.status].filter(Boolean).join(' · '))}</div>
              </div>
              <span class="list-chevron">›</span>
            </button>
          `).join('')}</div>`;
        }
        if (mTask.length) {
          bodyHtml += `<div class="sec-head"><span class="sec-title">Задачи (${mTask.length})</span></div><div class="card">${mTask.map((t, i) => renderTaskRowHtml(t, `st_${i}`)).join('')}</div>`;
        }
        if (mCont.length) {
          bodyHtml += `<div class="sec-head"><span class="sec-title">Контакты (${mCont.length})</span></div><div class="card">${mCont.map((c, i) => `
            <button class="list-row" type="button" data-sc="${i}">
              <div class="list-main">
                <div class="list-title">${esc(c.name)}</div>
                <div class="list-sub">${esc([c.role, c.org || c.unit, c.phone].filter(Boolean).join(' · '))}</div>
              </div>
              <span class="list-chevron">›</span>
            </button>
          `).join('')}</div>`;
        }
        if (mFiles.length) {
          bodyHtml += `<div class="sec-head"><span class="sec-title">Файлы (${mFiles.length})</span></div><div class="card">${mFiles.slice(0, 15).map((f, i) => `
            <button class="list-row" type="button" data-sf="${i}">
              <div class="list-main">
                <div class="list-title">${esc(f.name || fileBaseName(f.path))}</div>
                ${f.snippet ? `<div class="list-sub">${esc(f.snippet)}</div>` : ''}
              </div>
              <span class="badge">${isTextDoc(f.path) ? 'Читать' : 'Открыть'}</span>
            </button>
          `).join('')}</div>`;
        }
      }

      $main.innerHTML = bodyHtml;
      bindHomeCommon();
      $main.querySelectorAll('[data-sp]').forEach((el) => { el.onclick = () => openProjectSheet(mProj[Number(el.getAttribute('data-sp'))]); });
      bindTaskRows($main, mTask, 'st_');
      $main.querySelectorAll('[data-sc]').forEach((el) => { el.onclick = () => openContactSheet(mCont[Number(el.getAttribute('data-sc'))]); });
      $main.querySelectorAll('[data-sf]').forEach((el) => {
        el.onclick = () => {
          const f = mFiles[Number(el.getAttribute('data-sf'))];
          if (f && f.path) openVaultFile(f.path, f.name);
        };
      });
      return;
    }

    // OTA Update Banner
    if (state.updateInfo && state.updateInfo.has_update) {
      const up = state.updateProgress;
      const busy = up && up.status === 'downloading';
      bodyHtml += `
        <div class="banner banner-accent">
          <div class="banner-body">
            <div class="banner-title">Доступно обновление v${esc(state.updateInfo.latest_version || '')}</div>
            <div class="banner-sub">${busy ? `Загрузка: ${up.percent || 0}%` : 'Нажмите, чтобы установить новую версию'}</div>
          </div>
          <button class="btn btn-primary btn-sm" type="button" id="btnOtaBanner" ${busy ? 'disabled' : ''}>${busy ? `${up.percent || 0}%` : 'Установить'}</button>
        </div>
      `;
    }

    // Onboarding banner if disconnected and no local files
    if (!isConnected() && manifestCount === 0) {
      bodyHtml += `
        <div class="banner">
          <div class="banner-body">
            <div class="banner-title">Подключите Google Диск</div>
            <div class="banner-sub">Отсканируйте QR-код в окне «Телефон» на ПК</div>
          </div>
          <button class="btn btn-primary btn-sm" type="button" id="btnOnboardQr">QR-код</button>
        </div>
      `;
    }

    // 3-pill Focus KPI Strip
    const overdueValCls = overdue.length > 0 ? 'danger' : 'sage';
    bodyHtml += `
      <div class="kpi-strip">
        <button class="kpi-tile" type="button" id="kpiOverdue">
          <span class="kpi-val ${overdueValCls}">${overdue.length}</span>
          <span class="kpi-lbl">Просрочено</span>
        </button>
        <button class="kpi-tile" type="button" id="kpiToday">
          <span class="kpi-val accent">${todayTasks.length}</span>
          <span class="kpi-lbl">Сегодня</span>
        </button>
        <button class="kpi-tile" type="button" id="kpiInbox">
          <span class="kpi-val blue">${inbox.length}</span>
          <span class="kpi-lbl">Входящие</span>
        </button>
      </div>
    `;

    // Inline 1-tap Capture Bar
    bodyHtml += `
      <div class="capture-bar">
        <button class="capture-btn" type="button" id="btnCapPhoto">${ICO.camera}<span>Фото</span></button>
        <button class="capture-btn" type="button" id="btnCapAudio">${ICO.mic}<span>Голос</span></button>
        <button class="capture-btn" type="button" id="btnCapNote">${ICO.note}<span>Заметка</span></button>
      </div>
    `;

    // Today & Overdue Top 5 Tasks
    const top5 = focusTasks.slice(0, 5);
    bodyHtml += `
      <div class="sec-head">
        <span class="sec-title">Сегодня</span>
        <button class="sec-link" type="button" id="linkAllTasks">Все задачи ›</button>
      </div>
      <div class="card">
        ${top5.length
          ? top5.map((t, i) => renderTaskRowHtml(t, `ht_${i}`)).join('')
          : '<div class="empty-state" style="padding:18px">✓ На сегодня задач нет</div>'}
      </div>
    `;

    // Active Projects Strip (up to 5)
    const topProj = (activeProjects.length ? activeProjects : projects).slice(0, 5);
    if (topProj.length) {
      bodyHtml += `
        <div class="sec-head">
          <span class="sec-title">Активные проекты</span>
          <button class="sec-link" type="button" id="linkAllProj">Все ›</button>
        </div>
        <div class="card">
          ${topProj.map((p, i) => `
            <button class="list-row" type="button" data-hp="${i}">
              <div class="list-main">
                <div class="list-title">${esc(p.name)}</div>
                <div class="list-sub">${esc([p.unit, p.tasks_open ? `Задач: ${p.tasks_open}` : p.status].filter(Boolean).join(' · '))}</div>
              </div>
              <span class="badge ${p.tasks_overdue > 0 ? 'badge-danger' : 'badge-sage'}">${p.tasks_overdue > 0 ? `! ${p.tasks_overdue}` : esc(p.status)}</span>
            </button>
          `).join('')}
        </div>
      `;
    }

    // Inbox preview (only if > 0)
    if (inbox.length > 0) {
      const topInbox = inbox.slice(0, 3);
      bodyHtml += `
        <div class="sec-head">
          <span class="sec-title">Входящие (${inbox.length})</span>
          <button class="sec-link" type="button" id="linkAllInbox">Все ›</button>
        </div>
        <div class="card">
          ${topInbox.map((item, i) => `
            <button class="list-row" type="button" data-hi="${i}">
              <div class="list-main">
                <div class="list-title">${esc(item.name || fileBaseName(item.path))}</div>
                <div class="list-sub">${esc(item.subtitle || '')}</div>
              </div>
              <span class="list-chevron">›</span>
            </button>
          `).join('')}
        </div>
      `;
    }

    $main.innerHTML = bodyHtml;
    bindHomeCommon();

    const otaBtn = document.getElementById('btnOtaBanner');
    if (otaBtn) otaBtn.onclick = () => nativeCall('installUpdate', state.updateInfo.download_url);
    const qrBtn = document.getElementById('btnOnboardQr');
    if (qrBtn) qrBtn.onclick = () => nativeCall('scanQrCode');

    document.getElementById('kpiOverdue').onclick = () => {
      state.taskSeg = 'all';
      state.taskQuickFilter = 'overdue';
      switchTab('tasks');
    };
    document.getElementById('kpiToday').onclick = () => {
      state.taskSeg = 'today';
      state.taskQuickFilter = 'today';
      switchTab('tasks');
    };
    document.getElementById('kpiInbox').onclick = openInboxSheet;

    document.getElementById('btnCapPhoto').onclick = openPhotoSheet;
    document.getElementById('btnCapAudio').onclick = openAudioSheet;
    document.getElementById('btnCapNote').onclick = openNoteSheet;

    document.getElementById('linkAllTasks').onclick = () => switchTab('tasks');
    const linkP = document.getElementById('linkAllProj');
    if (linkP) linkP.onclick = () => switchTab('projects');
    const linkI = document.getElementById('linkAllInbox');
    if (linkI) linkI.onclick = openInboxSheet;

    bindTaskRows($main, top5, 'ht_');
    $main.querySelectorAll('[data-hp]').forEach((el) => {
      el.onclick = () => openProjectSheet(topProj[Number(el.getAttribute('data-hp'))]);
    });
    $main.querySelectorAll('[data-hi]').forEach((el) => {
      el.onclick = () => {
        const item = inbox[Number(el.getAttribute('data-hi'))];
        if (item) openInboxCardView(item);
      };
    });
  }

  function bindHomeCommon() {
    const vs = document.getElementById('btnVaultSwitch');
    if (vs) vs.onclick = () => switchVault();
    const hs = document.getElementById('btnHeaderSync');
    if (hs) hs.onclick = () => triggerSync(false);

    const inp = document.getElementById('homeSearch');
    if (inp) {
      inp.oninput = () => {
        const pos = inp.selectionStart;
        state.homeQuery = inp.value;
        renderHome();
        const fresh = document.getElementById('homeSearch');
        if (fresh) { fresh.focus(); fresh.setSelectionRange(pos, pos); }
      };
    }
    const clr = document.getElementById('homeSearchClear');
    if (clr) clr.onclick = () => { state.homeQuery = ''; renderHome(); };
  }

  // ---- Tab 2: Tasks ----
  function renderTasks() {
    const allOpen = getTasksList().filter((t) => !t.done);
    const projects = getProjectsList();

    let filtered = allOpen;
    if (state.taskProjectFilter) {
      filtered = filtered.filter((t) => t.project_name === state.taskProjectFilter);
    }

    const cntOverdue = filtered.filter((t) => t.bucket === 'overdue').length;
    const cntToday = filtered.filter((t) => t.bucket === 'today').length;
    const cntWeek = filtered.filter((t) => t.bucket === 'week').length;

    let html = `
      <div class="screen-header">
        <h1 class="screen-title">Задачи</h1>
        <span class="screen-count">${filtered.length}</span>
      </div>
      <div class="seg-ctrl">
        <button class="seg-btn ${state.taskSeg === 'today' ? 'active' : ''}" type="button" data-tseg="today">Сегодня</button>
        <button class="seg-btn ${state.taskSeg === 'all' ? 'active' : ''}" type="button" data-tseg="all">Все</button>
        <button class="seg-btn ${state.taskSeg === 'project' ? 'active' : ''}" type="button" data-tseg="project">По проектам</button>
      </div>
      <div class="filter-row">
        <button class="pill ${state.taskProjectFilter ? 'active' : ''}" type="button" id="btnTaskProjFilter">
          ${state.taskProjectFilter ? esc(state.taskProjectFilter) : 'Проект: Все'} ▾
        </button>
        ${state.taskSeg === 'all' ? `
          <button class="pill ${state.taskQuickFilter === 'all' ? 'active' : ''}" type="button" data-tqf="all">Все (${filtered.length})</button>
          <button class="pill ${state.taskQuickFilter === 'overdue' ? 'active' : ''}" type="button" data-tqf="overdue">Просрочено (${cntOverdue})</button>
          <button class="pill ${state.taskQuickFilter === 'today' ? 'active' : ''}" type="button" data-tqf="today">Сегодня (${cntToday})</button>
          <button class="pill ${state.taskQuickFilter === 'week' ? 'active' : ''}" type="button" data-tqf="week">Неделя (${cntWeek})</button>
        ` : ''}
      </div>
    `;

    if (state.justCompleted) {
      html += `
        <div class="undo-bar">
          <span>Задача закрыта</span>
          <button type="button" id="btnUndoTask">Вернуть</button>
        </div>
      `;
    }

    const renderedTasks = [];
    const renderGroup = (key, title, list, headCls) => {
      if (!list.length) return '';
      const collapsed = Boolean(state.collapsedGroups[key]);
      const rows = collapsed ? '' : `<div class="card">${list.map((t) => {
        const idx = renderedTasks.push(t) - 1;
        return renderTaskRowHtml(t, `tk_${idx}`);
      }).join('')}</div>`;
      return `
        <button class="task-group-head ${headCls || ''}" type="button" data-grp="${esc(key)}">
          <span>${esc(title)} (${list.length})</span>
          <span>${collapsed ? '▸' : '▾'}</span>
        </button>
        ${rows}
      `;
    };

    if (state.taskSeg === 'today') {
      html += renderGroup('overdue', 'Просрочено', filtered.filter((t) => t.bucket === 'overdue'), 'danger');
      html += renderGroup('today', 'Сегодня и в работе', filtered.filter((t) => t.bucket === 'today'), 'accent');
      if (!renderedTasks.length) html += '<div class="empty-state">✓ На сегодня задач нет</div>';
    } else if (state.taskSeg === 'project') {
      const byProj = new Map();
      filtered.forEach((t) => {
        const k = t.project_name || 'Без проекта';
        if (!byProj.has(k)) byProj.set(k, []);
        byProj.get(k).push(t);
      });
      if (!byProj.size) {
        html += '<div class="empty-state">Активных задач нет</div>';
      } else {
        Array.from(byProj.keys()).sort((a, b) => a.localeCompare(b, 'ru')).forEach((pName, i) => {
          html += renderGroup(`pgrp_${i}`, pName, byProj.get(pName), '');
        });
      }
    } else {
      let list = filtered;
      if (state.taskQuickFilter !== 'all') {
        list = filtered.filter((t) => t.bucket === state.taskQuickFilter);
      }
      html += renderGroup('overdue', 'Просрочено', list.filter((t) => t.bucket === 'overdue'), 'danger');
      html += renderGroup('today', 'Сегодня и в работе', list.filter((t) => t.bucket === 'today'), 'accent');
      html += renderGroup('week', 'На этой неделе', list.filter((t) => t.bucket === 'week'), '');
      html += renderGroup('later', 'Позже', list.filter((t) => t.bucket === 'later'), '');
      html += renderGroup('nodate', 'Без срока', list.filter((t) => t.bucket === 'nodate'), '');
      if (!list.length) html += '<div class="empty-state">Задач по выбранному фильтру нет</div>';
    }

    $main.innerHTML = html;

    $main.querySelectorAll('[data-tseg]').forEach((btn) => {
      btn.onclick = () => {
        state.taskSeg = btn.getAttribute('data-tseg');
        if (state.taskSeg === 'all') state.taskQuickFilter = 'all';
        renderTasks();
      };
    });
    $main.querySelectorAll('[data-tqf]').forEach((btn) => {
      btn.onclick = () => {
        state.taskQuickFilter = btn.getAttribute('data-tqf');
        renderTasks();
      };
    });
    document.getElementById('btnTaskProjFilter').onclick = () => openProjectFilterSheet(projects);
    const undoBtn = document.getElementById('btnUndoTask');
    if (undoBtn) {
      undoBtn.onclick = () => {
        if (state.justCompleted) {
          delete state.completedLocal[state.justCompleted.id];
          state.justCompleted = null;
          renderTasks();
        }
      };
    }
    $main.querySelectorAll('[data-grp]').forEach((btn) => {
      btn.onclick = () => {
        const k = btn.getAttribute('data-grp');
        state.collapsedGroups[k] = !state.collapsedGroups[k];
        renderTasks();
      };
    });
    bindTaskRows($main, renderedTasks, 'tk_');
  }

  // ---- Tab 3: Projects ----
  function renderProjects() {
    const all = getProjectsList();
    const baseUnits = ['ПУ Жариково', 'ПУ Поповка', 'Общие'];
    const dynUnits = Array.from(new Set(all.map((p) => p.unit).filter(Boolean)));
    const units = Array.from(new Set(baseUnits.concat(dynUnits)));

    const byStatus = all.filter((p) => (state.projStatus === 'done' ? p.isDone : !p.isDone));
    const q = state.projQuery.trim().toLowerCase();
    const list = byStatus.filter((p) => {
      if (state.projUnit !== 'all' && p.unit !== state.projUnit) return false;
      if (q && !(p.name + ' ' + p.code + ' ' + p.unit + ' ' + p.contractor).toLowerCase().includes(q)) return false;
      return true;
    });

    let html = `
      <div class="screen-header">
        <h1 class="screen-title">Проекты</h1>
        <span class="screen-count">${list.length}</span>
      </div>
      <div class="seg-ctrl">
        <button class="seg-btn ${state.projStatus === 'active' ? 'active' : ''}" type="button" data-pst="active">В работе</button>
        <button class="seg-btn ${state.projStatus === 'done' ? 'active' : ''}" type="button" data-pst="done">Завершённые</button>
      </div>
    `;

    if (all.length > 6) {
      html += `
        <div class="search-box">
          ${ICO.search}
          <input class="search-input" id="projSearch" type="search" value="${esc(state.projQuery)}" placeholder="Поиск по проектам..." />
          ${state.projQuery ? '<button class="search-clear" type="button" id="projSearchClear" aria-label="Очистить">×</button>' : ''}
        </div>
      `;
    }

    html += `
      <div class="filter-row">
        <button class="pill ${state.projUnit === 'all' ? 'active' : ''}" type="button" data-punit="all">Все</button>
        ${units.map((u) => `<button class="pill ${state.projUnit === u ? 'active' : ''}" type="button" data-punit="${esc(u)}">${esc(u)}</button>`).join('')}
      </div>
    `;

    if (!list.length) {
      html += '<div class="empty-state">Проектов по выбранному фильтру нет</div>';
    } else {
      html += list.map((p, i) => {
        const badgeCls = p.status_group === 'active' ? 'badge-sage' : (p.status_group === 'prep' ? 'badge-warn' : '');
        const totalT = p.tasks_open + p.tasks_done;
        const pct = p.progress > 0 ? Math.min(100, p.progress) : (totalT > 0 ? Math.round((p.tasks_done / totalT) * 100) : 0);
        const metaStr = [p.unit, p.code, p.display_amount].filter(Boolean).join(' · ');
        const overdueTag = p.tasks_overdue > 0 ? ` <span style="color:var(--danger);font-weight:700">(${p.tasks_overdue} проср.)</span>` : '';
        return `
          <button class="proj-card" type="button" data-proj-idx="${i}">
            <div class="proj-top">
              <div class="proj-name">${esc(p.name)}</div>
              <span class="badge ${badgeCls}">${esc(p.status)}</span>
            </div>
            ${metaStr ? `<div class="proj-meta">${esc(metaStr)}</div>` : ''}
            <div class="proj-prog"><div class="proj-prog-bar" style="width:${pct}%"></div></div>
            <div class="proj-foot">
              <span>Задач: ${p.tasks_open}${overdueTag}</span>
              <span>Документов: ${p.docs_count}</span>
            </div>
          </button>
        `;
      }).join('');
    }

    $main.innerHTML = html;

    $main.querySelectorAll('[data-pst]').forEach((btn) => {
      btn.onclick = () => { state.projStatus = btn.getAttribute('data-pst'); renderProjects(); };
    });
    $main.querySelectorAll('[data-punit]').forEach((btn) => {
      btn.onclick = () => { state.projUnit = btn.getAttribute('data-punit'); renderProjects(); };
    });
    const ps = document.getElementById('projSearch');
    if (ps) {
      ps.oninput = () => {
        const pos = ps.selectionStart;
        state.projQuery = ps.value;
        renderProjects();
        const fresh = document.getElementById('projSearch');
        if (fresh) { fresh.focus(); fresh.setSelectionRange(pos, pos); }
      };
    }
    const psc = document.getElementById('projSearchClear');
    if (psc) psc.onclick = () => { state.projQuery = ''; renderProjects(); };

    $main.querySelectorAll('[data-proj-idx]').forEach((el) => {
      el.onclick = () => openProjectSheet(list[Number(el.getAttribute('data-proj-idx'))]);
    });
  }

  // ---- Tab 4: Contacts ----
  function renderContacts() {
    const all = getContactsList();
    const contractors = all.filter((c) => c.kind === 'contractor');
    const employees = all.filter((c) => c.kind === 'employee');

    const q = state.contactQuery.trim().toLowerCase();
    const list = all.filter((c) => {
      if (state.contactKind !== 'all' && c.kind !== state.contactKind) return false;
      if (q && !(c.name + ' ' + c.org + ' ' + c.role + ' ' + c.unit + ' ' + c.phone + ' ' + c.email).toLowerCase().includes(q)) return false;
      return true;
    });

    let html = `
      <div class="screen-header">
        <h1 class="screen-title">Контакты</h1>
        <span class="screen-count">${list.length}</span>
      </div>
      <div class="search-box">
        ${ICO.search}
        <input class="search-input" id="contactSearch" type="search" value="${esc(state.contactQuery)}" placeholder="Имя, компания, должность, телефон..." />
        ${state.contactQuery ? '<button class="search-clear" type="button" id="contactSearchClear" aria-label="Очистить">×</button>' : ''}
      </div>
      <div class="filter-row">
        <button class="pill ${state.contactKind === 'all' ? 'active' : ''}" type="button" data-ckind="all">Все (${all.length})</button>
        <button class="pill ${state.contactKind === 'contractor' ? 'active' : ''}" type="button" data-ckind="contractor">Подрядчики (${contractors.length})</button>
        <button class="pill ${state.contactKind === 'employee' ? 'active' : ''}" type="button" data-ckind="employee">Сотрудники (${employees.length})</button>
      </div>
    `;

    if (!list.length) {
      html += '<div class="empty-state">Контакты не найдены</div>';
    } else {
      html += `<div class="card">${list.map((c, i) => {
        const sub = [c.role, c.org || c.unit].filter(Boolean).join(' · ') || c.phone || c.email;
        return `
          <div class="contact-row">
            <div class="avatar ${c.kind === 'employee' ? 'emp' : ''}">${esc(initials(c.name))}</div>
            <div class="contact-info" data-copen="${i}">
              <div class="contact-name">${esc(c.name)}</div>
              ${sub ? `<div class="contact-sub">${esc(sub)}</div>` : ''}
            </div>
            <div class="contact-acts">
              ${c.phone ? `<button class="ico-btn call" type="button" data-ccall="${i}" aria-label="Позвонить">${ICO.phone}</button>` : ''}
              ${c.email ? `<button class="ico-btn mail" type="button" data-cmail="${i}" aria-label="Написать">${ICO.mail}</button>` : ''}
            </div>
          </div>
        `;
      }).join('')}</div>`;
    }

    $main.innerHTML = html;

    const cs = document.getElementById('contactSearch');
    if (cs) {
      cs.oninput = () => {
        const pos = cs.selectionStart;
        state.contactQuery = cs.value;
        renderContacts();
        const fresh = document.getElementById('contactSearch');
        if (fresh) { fresh.focus(); fresh.setSelectionRange(pos, pos); }
      };
    }
    const csc = document.getElementById('contactSearchClear');
    if (csc) csc.onclick = () => { state.contactQuery = ''; renderContacts(); };

    $main.querySelectorAll('[data-ckind]').forEach((btn) => {
      btn.onclick = () => { state.contactKind = btn.getAttribute('data-ckind'); renderContacts(); };
    });
    $main.querySelectorAll('[data-copen]').forEach((el) => {
      el.onclick = () => openContactSheet(list[Number(el.getAttribute('data-copen'))]);
    });
    $main.querySelectorAll('[data-ccall]').forEach((el) => {
      el.onclick = (e) => { e.stopPropagation(); nativeCall('callPhone', list[Number(el.getAttribute('data-ccall'))].phone); };
    });
    $main.querySelectorAll('[data-cmail]').forEach((el) => {
      el.onclick = (e) => { e.stopPropagation(); nativeCall('sendEmail', list[Number(el.getAttribute('data-cmail'))].email); };
    });
  }

  // ---- Tab 5: Sync & Settings (Bug Fix #3: clean Google Drive only, zero dead IP/code UI) ----
  function renderSync() {
    const conn = isConnected();
    const v = vaultId();
    const lastTs = v === 'ognenko' ? state.config.lastSyncOgnenko : state.config.lastSyncPbase;
    const syncInfo = state.syncing
      ? (state.syncPhase || 'Синхронизация...')
      : `${formatRelTime(lastTs)}${state.outboxCount > 0 ? ` · В очереди: ${state.outboxCount}` : ''}`;

    const logArr = safeJson(nativeCall('getSyncLog'), []) || [];
    const logCount = Array.isArray(logArr) ? logArr.length : 0;

    const themes = [
      { id: 'light', label: 'Светлая', color: '#FAF9F5' },
      { id: 'dark', label: 'Тёмная', color: '#1E1D1A' },
      { id: 'gray', label: 'Серая', color: '#F4F5F7' },
      { id: 'gray-mica', label: 'Мика', color: '#DDE1E8' },
    ];

    const hasUpd = Boolean(state.updateInfo && state.updateInfo.has_update);
    const updBusy = Boolean(state.updateProgress && state.updateProgress.status === 'downloading');

    $main.innerHTML = `
      <div class="screen-header">
        <h1 class="screen-title">Синхронизация</h1>
      </div>

      <div class="card card-pad">
        <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:6px">
          <div class="card-title" style="margin:0">Google Диск</div>
          <span class="badge ${conn ? 'badge-sage' : 'badge-warn'}">${conn ? 'Подключено' : 'Не подключено'}</span>
        </div>
        <div class="card-sub" style="margin-bottom:12px">${esc(syncInfo)}</div>
        ${conn
          ? `<button class="btn btn-primary" type="button" id="btnDoSync" ${state.syncing ? 'disabled' : ''}>${state.syncing ? 'Синхронизация...' : 'Синхронизировать сейчас'}</button>
             <div class="btn-row">
               <button class="btn btn-sm" type="button" id="btnScanQr">Переподключить QR</button>
               <button class="btn btn-sm" type="button" id="btnPasteKey">Вставить ключ</button>
             </div>
             <div class="btn-row">
               <button class="btn btn-danger btn-sm" style="width:100%" type="button" id="btnDisconnect">Отключить</button>
             </div>`
          : `<button class="btn btn-primary" type="button" id="btnScanQr">📷 Сканировать QR-код</button>
             <div class="btn-row">
               <button class="btn" type="button" id="btnPasteKey">Вставить ключ</button>
             </div>`
        }
      </div>

      <div class="card card-pad">
        <div class="card-title" style="margin-bottom:10px">Активная база</div>
        <div class="seg-ctrl" style="margin-bottom:0">
          <button class="seg-btn ${v === 'pbase' ? 'active' : ''}" type="button" data-sv="pbase">ПримАгро</button>
          <button class="seg-btn ${v === 'ognenko' ? 'active' : ''}" type="button" data-sv="ognenko">Личная база</button>
        </div>
      </div>

      <div class="card card-pad">
        <div class="card-title" style="margin-bottom:10px">Оформление</div>
        <div class="theme-grid">
          ${themes.map((th) => `
            <button class="theme-card ${state.config.theme === th.id ? 'active' : ''}" type="button" data-th="${th.id}">
              <span class="theme-swatch" style="background:${th.color}"></span>
              <span>${th.label}</span>
            </button>
          `).join('')}
        </div>
      </div>

      <div class="card">
        <div class="list-row">
          <div class="list-main">
            <div class="list-title">Обновление приложения</div>
            <div class="list-sub tabular">Версия ${esc(state.appVersion.versionName || '1.3.0')}</div>
          </div>
          ${hasUpd
            ? `<button class="btn btn-primary btn-sm" type="button" id="btnInstallUpd" ${updBusy ? 'disabled' : ''}>${updBusy ? `${state.updateProgress.percent || 0}%` : `Установить v${esc(state.updateInfo.latest_version || '')}`}</button>`
            : `<button class="btn btn-sm" type="button" id="btnCheckUpd">Проверить</button>`
          }
        </div>
        <button class="list-row" type="button" id="btnOpenLog">
          <div class="list-main">
            <div class="list-title">Журнал синхронизации</div>
            <div class="list-sub tabular">Записей: ${logCount}</div>
          </div>
          <span class="list-chevron">›</span>
        </button>
      </div>
    `;

    const doSync = document.getElementById('btnDoSync');
    if (doSync) doSync.onclick = () => triggerSync(false);
    const scanBtn = document.getElementById('btnScanQr');
    if (scanBtn) scanBtn.onclick = () => nativeCall('scanQrCode');
    const pasteBtn = document.getElementById('btnPasteKey');
    if (pasteBtn) pasteBtn.onclick = openPasteKeySheet;
    const discBtn = document.getElementById('btnDisconnect');
    if (discBtn) {
      discBtn.onclick = () => {
        const cfg = safeJson(nativeCall('disconnectPc'), null);
        if (cfg) state.config = Object.assign({}, state.config, cfg);
        else { state.config.paired = false; state.config.gdriveConfigured = false; }
        showToast('Синхронизация отключена');
        render();
      };
    }

    $main.querySelectorAll('[data-sv]').forEach((btn) => {
      btn.onclick = () => switchVault(btn.getAttribute('data-sv'));
    });
    $main.querySelectorAll('[data-th]').forEach((btn) => {
      btn.onclick = () => setTheme(btn.getAttribute('data-th'));
    });

    const chkUpd = document.getElementById('btnCheckUpd');
    if (chkUpd) {
      chkUpd.onclick = () => {
        showToast('Проверка обновлений...');
        nativeCall('checkUpdate');
      };
    }
    const instUpd = document.getElementById('btnInstallUpd');
    if (instUpd) {
      instUpd.onclick = () => nativeCall('installUpdate', state.updateInfo.download_url);
    }
    document.getElementById('btnOpenLog').onclick = openSyncLogSheet;
  }

  // ---- Navigation & Main Render ----
  function renderNav() {
    const items = [
      { id: 'home', label: 'Главная', ico: ICO.home },
      { id: 'tasks', label: 'Задачи', ico: ICO.tasks },
      { id: 'projects', label: 'Проекты', ico: ICO.projects },
      { id: 'contacts', label: 'Контакты', ico: ICO.contacts },
      { id: 'sync', label: 'Синхр.', ico: ICO.sync },
    ];
    $nav.innerHTML = items.map((it) => `
      <button class="nav-btn ${state.tab === it.id ? 'active' : ''}" type="button" data-nav="${it.id}">
        ${it.ico}
        <span class="nav-lbl">${it.label}</span>
      </button>
    `).join('');

    $nav.querySelectorAll('[data-nav]').forEach((btn) => {
      btn.onclick = () => switchTab(btn.getAttribute('data-nav'));
    });

    // Hide FAB on Home and Sync tabs
    const hideFab = state.tab === 'home' || state.tab === 'sync';
    $fab.classList.toggle('hidden', hideFab);
  }

  function render() {
    renderNav();
    if (state.tab === 'home') renderHome();
    else if (state.tab === 'tasks') renderTasks();
    else if (state.tab === 'projects') renderProjects();
    else if (state.tab === 'contacts') renderContacts();
    else renderSync();
  }

  $fab.onclick = openQuickCaptureMenu;

  // ---- Native Events & Android Back ----
  window.__onNativeEvent = function (eventName, payload) {
    const p = payload || {};
    if (eventName === 'sync_progress') {
      state.syncing = true;
      state.syncPhase = p.phase || 'Синхронизация...';
      if (state.tab === 'sync' || state.tab === 'home') render();
    } else if (eventName === 'sync_done') {
      state.syncing = false;
      state.syncPhase = '';
      loadStateFromNative();
      if (p.ok) {
        showToast(p.summary || 'Синхронизация завершена');
      } else if (p.error) {
        showToast(p.error);
      }
      render();
    } else if (eventName === 'gdrive_config_result' || eventName === 'pair_result') {
      loadStateFromNative();
      if (p.ok) {
        showToast('Google Диск подключён');
      } else {
        state.syncing = false;
        showToast(p.error || 'Не удалось подключить');
      }
      render();
    } else if (eventName === 'draft_photo_added') {
      if (state.cardDraft) {
        if (p.ok) {
          state.cardDraft.attachments.push({
            kind: 'photo',
            tempPath: p.tempPath || '',
            filename: p.filename || 'photo.jpg',
            previewDataUrl: p.previewDataUrl || '',
            takenAt: p.takenAt || '',
            lat: typeof p.lat === 'number' ? p.lat : null,
            lon: typeof p.lon === 'number' ? p.lon : null,
            address: p.address || '',
            caption: '',
          });
          renderCardAttachments();
          showToast('Фото добавлено в карточку');
        } else if (p.error) {
          showToast(p.error);
        }
      } else if (state.activeCardView && typeof state.activeCardView.onPhotoAdded === 'function') {
        state.activeCardView.onPhotoAdded(p);
      } else if (p.error) {
        showToast(p.error);
      }
    } else if (eventName === 'draft_audio_added') {
      if (state.cardDraft) {
        if (p.ok) {
          state.cardDraft.attachments.push({
            kind: 'audio',
            tempPath: p.tempPath || '',
            filename: p.filename || 'audio.m4a',
            durationSec: p.durationSec || 0,
            caption: '',
          });
          renderCardAttachments();
          showToast('Запись добавлена в карточку');
        } else if (p.error) {
          showToast(p.error);
        }
      } else if (state.activeCardView && typeof state.activeCardView.onAudioAdded === 'function') {
        state.activeCardView.onAudioAdded(p);
      } else if (p.error) {
        showToast(p.error);
      }
    } else if (eventName === 'capture_saved') {
      loadStateFromNative();
      if (p.ok) {
        showToast(p.kind === 'photo' ? 'Фото сохранено во входящие' : 'Сохранено во входящие');
      } else if (p.error) {
        showToast(p.error);
      }
      render();
    } else if (eventName === 'audio_state') {
      if (p.error) showToast(p.error);
      setAudioUiRecording(Boolean(p.recording));
    } else if (eventName === 'blob_progress') {
      if (p.status === 'error' && p.error) showToast(p.error);
    } else if (eventName === 'update_info') {
      state.updateInfo = p;
      if (p.has_update) {
        render();
      } else if (state.tab === 'sync' && p.ok) {
        showToast('Установлена последняя версия');
      }
    } else if (eventName === 'update_progress') {
      state.updateProgress = p;
      if (p.status === 'error' && p.error) showToast(p.error);
      if (state.tab === 'home' || state.tab === 'sync') render();
    }
  };

  window.__onAndroidBack = function () {
    if (state.sheetOpen) {
      closeSheet();
      return true;
    }
    if (state.tab !== 'home') {
      switchTab('home');
      return true;
    }
    return false;
  };

  // ---- Init ----
  loadStateFromNative();
  render();

  // Silent update check on startup
  setTimeout(() => {
    nativeCall('checkUpdate');
  }, 1500);
})();
