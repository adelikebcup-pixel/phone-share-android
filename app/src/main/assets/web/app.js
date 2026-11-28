'use strict';

(() => {
  const $ = id => document.getElementById(id);
  const GB = 1024 ** 3;
  const VIEW_STORAGE_KEY = 'phone-share.view', TILE_STORAGE_KEY = 'phone-share.tileSize';
  function clampTileSize(value) { const number = Number(value); return Number.isFinite(number) ? Math.max(120, Math.min(280, Math.round(number / 10) * 10)) : 180; }
  function readViewPreferences() {
    let view = 'list', tileSize = 180;
    try {
      const savedView = window.localStorage.getItem(VIEW_STORAGE_KEY); if (savedView === 'grid') view = 'grid';
      const savedSize = window.localStorage.getItem(TILE_STORAGE_KEY); if (savedSize !== null && savedSize.trim() !== '') tileSize = clampTileSize(savedSize);
    } catch (_) { /* Browsing and in-memory preferences work when storage is unavailable. */ }
    return { view, tileSize };
  }
  const viewPreferences = readViewPreferences();
  const icons = { directory: '▰', image: '▧', video: '▷', audio: '♫', document: '▤', archive: '▥', exe: '▣', other: '▱' };
  const typeNames = { image: '照片', video: '视频', audio: '音频', document: '文档', archive: '压缩包', exe: 'EXE 程序', other: '文件' };
  const state = { shares: [], share: null, path: '', items: [], selected: new Set(), search: '', type: 'all', sort: 'name', order: 'asc', admin: false, maxDownloadBytes: 5 * GB, listGeneration: 0, settings: null, stopped: false, ...viewPreferences };
  let authPending = null, textPending = null, confirmPending = null, activeMedia = null, searchTimer = null, uploadRequest = null, uploading = false, uploadCancelled = false;
  let pendingDownload = null;
  let organizePlan = null;
  let previewSession = null, mediaGeneration = 0, mediaSwitchBusy = false;
  let tileSizeTimer = null, renderedThumbnailSize = 160;

  class ApiError extends Error {
    constructor(message, status, details = {}) { super(message); this.name = 'ApiError'; this.status = status; this.details = details; }
  }
  function messageOf(error) { return error && error.message ? error.message : '操作失败，请重试。'; }
  function node(tag, className, text) {
    const value = document.createElement(tag);
    if (className) value.className = className;
    if (text !== undefined) value.textContent = String(text);
    return value;
  }
  function toast(message, isError = false, duration = 4800) {
    const entry = node('div', 'toast' + (isError ? ' error' : ''), message);
    $('toast-region').append(entry);
    setTimeout(() => entry.remove(), duration);
  }
  function showDialog(id) { const dialog = $(id); if (!dialog.open) dialog.showModal(); }
  function closeDialog(id) { if ($(id).open) $(id).close(); }
  function busy(button, value, label) {
    if (value) { button.dataset.previousText = button.textContent; button.disabled = true; if (label) button.textContent = label; }
    else { button.disabled = false; if (button.dataset.previousText) button.textContent = button.dataset.previousText; delete button.dataset.previousText; }
  }
  async function api(path, options = {}) {
    let response;
    try {
      response = await fetch(path, { credentials: 'same-origin', cache: 'no-store', ...options, headers: { ...(options.body && !(options.body instanceof Blob) ? { 'Content-Type': 'application/json' } : {}), ...options.headers } });
    } catch (error) {
      if (error.name === 'AbortError') throw error;
      throw new ApiError(state.stopped ? '共享服务已关闭，请在手机 App 中重新开启。' : '连接失败，请确认手机的共享服务已开启，并且设备处于同一网络。', 0);
    }
    let data = {};
    const contentType = response.headers.get('content-type') || '';
    if (contentType.includes('json')) { try { data = await response.json(); } catch (_) { data = {}; } }
    else { const body = await response.text(); if (body) data = { error: body.slice(0, 300) }; }
    if (!response.ok) throw new ApiError(data.error || data.message || ({ 401: '需要输入密码才能继续。', 403: '没有执行此操作的权限。', 404: '文件不存在或共享已取消。', 409: '已有同名文件或文件夹。', 413: '文件超过设置的下载大小上限。' }[response.status]) || `操作失败（${response.status}）。`, response.status, data);
    return data;
  }
  function post(path, body) { return api(path, { method: 'POST', body: JSON.stringify(body) }); }
  function isAuthenticationError(error) { return error.status === 401 || (error.status === 403 && (error.details.shareId || /密码|解锁|认证/.test(messageOf(error)))); }
  function protectedShare(error, fallback = state.share) {
    const id = error.details && (error.details.shareId || error.details.lockedShareId);
    return state.shares.find(share => String(share.id) === String(id)) || fallback;
  }
  function fileUrl(path, download = false, shareId = state.share && state.share.id) {
    return '/api/file?' + new URLSearchParams({ share: shareId || '', path, ...(download ? { download: '1' } : {}) });
  }
  function thumbnailUrl(path, shareId = state.share && state.share.id, size = 160) {
    return '/api/thumbnail?' + new URLSearchParams({ share: shareId || '', path, size: String(Math.max(160, Math.min(320, size))) });
  }
  function desiredThumbnailSize() {
    const pixelRatio = Number(window.devicePixelRatio) || 1;
    return state.view === 'grid' ? Math.min(320, Math.max(160, Math.ceil(state.tileSize * Math.max(1, pixelRatio) / 40) * 40)) : 160;
  }
  function saveViewPreferences() {
    try { window.localStorage.setItem(VIEW_STORAGE_KEY, state.view); window.localStorage.setItem(TILE_STORAGE_KEY, String(state.tileSize)); }
    catch (_) { /* A denied/quota-limited store does not prevent changing the view. */ }
  }
  function applyViewSettings() {
    const grid = state.view === 'grid';
    $('file-list').classList.toggle('view-grid', grid); $('file-list').style.setProperty('--tile-size', state.tileSize + 'px');
    $('file-list-head').hidden = grid; $('tile-size-control').hidden = !grid; $('grid-select-all-label').hidden = !grid;
    $('view-list').classList.toggle('active', !grid); $('view-list').setAttribute('aria-pressed', String(!grid));
    $('view-grid').classList.toggle('active', grid); $('view-grid').setAttribute('aria-pressed', String(grid));
    $('tile-size').value = state.tileSize; $('tile-size-value').textContent = state.tileSize + ' px';
  }
  function setViewMode(view) {
    clearTimeout(tileSizeTimer); state.view = view === 'grid' ? 'grid' : 'list'; applyViewSettings(); saveViewPreferences();
    if (state.items.length) renderFiles();
  }
  function commitTileSize() {
    clearTimeout(tileSizeTimer); saveViewPreferences();
    if (state.view === 'grid' && state.items.length && desiredThumbnailSize() !== renderedThumbnailSize) renderFiles();
  }
  function fileIcon(item) {
    const type = safeType(item), icon = node('span', 'file-icon ' + type);
    if (!['image', 'video'].includes(type)) { icon.textContent = icons[type]; return icon; }
    icon.classList.add('media-thumbnail');
    icon.append(node('span', 'thumbnail-fallback', icons[type]));
    if (item.locked) return icon;
    const thumbnail = node('img'); thumbnail.alt = ''; thumbnail.setAttribute('aria-hidden', 'true'); thumbnail.loading = 'lazy'; thumbnail.decoding = 'async'; thumbnail.setAttribute('fetchpriority', 'low');
    thumbnail.addEventListener('load', () => { icon.classList.add('has-thumbnail'); });
    thumbnail.addEventListener('error', () => { icon.classList.remove('has-thumbnail'); thumbnail.removeAttribute('src'); thumbnail.remove(); });
    thumbnail.src = thumbnailUrl(item.path, undefined, renderedThumbnailSize); icon.append(thumbnail);
    if (type === 'video') icon.append(node('span', 'thumbnail-video-mark', '▷'));
    return icon;
  }
  function formatSize(bytes) {
    if (bytes === null || bytes === undefined || !Number.isFinite(Number(bytes))) return '—';
    let number = Number(bytes);
    if (number === 0) return '0 B';
    const units = ['B', 'KB', 'MB', 'GB', 'TB']; let unit = 0;
    while (number >= 1024 && unit < units.length - 1) { number /= 1024; unit++; }
    return (unit === 0 ? String(Math.round(number)) : number.toFixed(number >= 100 ? 0 : number >= 10 ? 1 : 2).replace(/(\.\d*?)0+$/, '$1').replace(/\.$/, '')) + ' ' + units[unit];
  }
  function formatDate(value) {
    if (!value) return '—';
    let milliseconds = Number(value); if (milliseconds < 1e11) milliseconds *= 1000;
    const date = new Date(milliseconds);
    if (Number.isNaN(date.getTime())) return '—';
    return new Intl.DateTimeFormat('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false }).format(date);
  }
  function safeType(item) { return item.isDirectory ? 'directory' : (Object.prototype.hasOwnProperty.call(typeNames, item.type) ? item.type : 'other'); }
  function updateAccessBadge() {
    $('access-badge').textContent = state.admin ? '管理员 · 可管理文件' : '访客浏览';
    $('access-badge').classList.toggle('admin', state.admin);
  }
  async function loadPublic() {
    const info = await api('/api/public');
    state.stopped = false;
    document.querySelector('.online').replaceChildren(node('i'), document.createTextNode('局域网共享已开启'));
    state.shares = Array.isArray(info.shares) ? info.shares : [];
    state.maxDownloadBytes = Number(info.maxDownloadBytes) > 0 ? Number(info.maxDownloadBytes) : 5 * GB;
    $('device-name').textContent = info.deviceName || '我的手机';
    $('footer-device').textContent = info.deviceName || '我的手机';
    $('site-title').textContent = info.title || '手机共享空间';
    $('site-subtitle').textContent = info.subtitle || '';
    document.title = info.title || '手机共享空间';
    $('download-limit').textContent = '单次下载上限 ' + formatSize(state.maxDownloadBytes);
    renderShares();
    if (state.share) {
      const current = state.shares.find(share => String(share.id) === String(state.share.id));
      if (current) state.share = current;
      else { state.share = null; state.items = []; state.selected.clear(); state.listGeneration++; $('welcome').hidden = false; $('browser').hidden = true; location.hash = ''; }
    }
    return info;
  }
  function renderShares() {
    $('share-count').textContent = state.shares.length;
    $('share-list').replaceChildren();
    if (!state.shares.length) $('share-list').append(node('p', 'sidebar-empty', '还没有共享项目，在设置中添加。'));
    state.shares.forEach(share => {
      const button = node('button', 'share-button');
      const selected = state.share && String(state.share.id) === String(share.id);
      button.classList.toggle('active', Boolean(selected));
      button.setAttribute('aria-current', selected ? 'page' : 'false');
      button.append(node('span', 'share-symbol', icons[share.isDirectory ? 'directory' : safeType(share)]), node('span', 'share-label', share.name));
      if (share.locked) { const lock = node('span', 'lock-badge', '锁'); lock.title = '需要访问密码'; button.append(lock); }
      button.addEventListener('click', () => chooseShare(share));
      $('share-list').append(button);
    });
  }
  function setHash() {
    const parameters = new URLSearchParams({ share: state.share.id, path: state.path });
    history.replaceState(null, '', '#' + parameters.toString());
  }
  function chooseShare(share, path = '') {
    destroyMedia();
    state.share = share; state.path = share.isDirectory ? path : ''; state.selected.clear(); state.search = ''; state.type = 'all';
    $('search-input').value = ''; setActiveType('all');
    $('welcome').hidden = true; $('browser').hidden = false;
    renderShares(); setHash(); updateAccessBadge(); loadListing();
  }
  function renderBreadcrumbs() {
    const container = $('breadcrumbs'); container.replaceChildren();
    if (!state.share) return;
    const parts = state.path.split('/').filter(Boolean);
    const root = node('button', parts.length ? '' : 'current', state.share.name);
    root.addEventListener('click', () => navigate('')); container.append(root);
    parts.forEach((part, index) => {
      container.append(node('span', '', '/'));
      const button = node('button', index === parts.length - 1 ? 'current' : '', part);
      button.addEventListener('click', () => navigate(parts.slice(0, index + 1).join('/'))); container.append(button);
    });
    $('folder-title').textContent = parts.length ? parts[parts.length - 1] : state.share.name;
    $('mkdir-button').disabled = !state.share.isDirectory;
    $('upload-button').disabled = !state.share.isDirectory;
    $('organize-button').disabled = !state.share.isDirectory;
  }
  function navigate(path) {
    state.path = path; state.search = ''; state.selected.clear(); $('search-input').value = ''; setHash(); loadListing();
  }
  function showListState(title, description, symbol = '▰', action) {
    const container = $('list-state'); container.replaceChildren(node('span', 'state-icon', symbol), node('strong', '', title), node('p', '', description));
    if (action) { const button = node('button', 'button', action.label); button.addEventListener('click', action.run); container.append(button); }
    container.hidden = false;
  }
  async function loadListing(allowUnlock = true) {
    if (!state.share || state.stopped) return;
    const generation = ++state.listGeneration, share = state.share;
    renderBreadcrumbs(); $('file-list').replaceChildren(); state.items = []; state.selected.clear(); updateSelection();
    $('folder-meta').textContent = state.search || state.type !== 'all' ? '正在汇总当前目录及所有子文件夹…' : '正在读取文件…';
    showListState('正在读取', '文件来自这台手机，请稍候。', '↻');
    const query = new URLSearchParams({ share: share.id, path: state.path, search: state.search, type: state.type, sort: state.sort, order: state.order });
    try {
      const result = await api('/api/list?' + query);
      if (generation !== state.listGeneration) return;
      state.items = Array.isArray(result.items) ? result.items : [];
      if (state.type !== 'all') state.items = state.items.filter(item => !item.isDirectory && safeType(item) === state.type);
      renderFiles();
      const folders = state.items.filter(item => item.isDirectory).length, files = state.items.length - folders;
      $('folder-meta').textContent = (state.type === 'all' ? `${folders} 个文件夹 · ${files} 个文件` : `${files} 个${typeNames[state.type]}`) + (state.search || state.type !== 'all' ? ' · 包含当前目录和所有子文件夹' : '') + (result.truncated ? ' · 结果过多，请缩小搜索范围' : '');
      $('listing-scope').textContent = state.type === 'all' ? '搜索包含子文件夹 · 类型筛选汇总所有子文件夹' : '类型结果包含子文件夹 · 文件操作使用原路径';
      if (result.truncated) toast('搜索结果过多，仅显示部分结果。请输入更完整的名称。');
    } catch (error) {
      if (generation !== state.listGeneration) return;
      state.items = []; $('folder-meta').textContent = '暂时无法显示文件';
      if (isAuthenticationError(error) && allowUnlock) {
        showListState('共享已加密', '输入访问密码后，便可浏览这个共享项目。', '♧', { label: '输入访问密码', run: () => loadListing(true) });
        try { await promptAuth('share', protectedShare(error, share)); if (generation === state.listGeneration) loadListing(false); } catch (_) { /* A cancelled prompt leaves a visible unlock action. */ }
      } else showListState(isAuthenticationError(error) ? '需要访问密码' : '无法读取文件', messageOf(error), '!', { label: isAuthenticationError(error) ? '重新输入密码' : '重试', run: () => loadListing(true) });
    }
  }
  function renderFiles() {
    applyViewSettings(); renderedThumbnailSize = desiredThumbnailSize();
    $('file-list').replaceChildren(); $('list-state').hidden = true;
    if (!state.items.length) showListState(state.search ? '没有找到匹配的文件' : state.type !== 'all' ? '没有这种类型的文件' : '这个文件夹还是空的', state.search ? '尝试其他关键词。搜索会检查当前目录和所有子文件夹中的名称。' : state.type !== 'all' ? '已检查当前目录和可访问的所有子文件夹。加密的子文件夹需要先解锁。' : '你可以上传文件，或新建一个文件夹。', '▱');
    state.items.forEach(item => {
      const type = safeType(item), row = node('div', 'file-row');
      const cell = node('div', 'file-cell'), checkbox = node('input'); checkbox.type = 'checkbox'; checkbox.setAttribute('aria-label', '选择 ' + item.name);
      checkbox.checked = state.selected.has(item.path);
      checkbox.addEventListener('change', () => { if (checkbox.checked) state.selected.add(item.path); else state.selected.delete(item.path); row.classList.toggle('selected', checkbox.checked); updateSelection(); });
      const open = node('button', 'file-open'), label = node('span', 'file-label');
      label.append(node('span', 'file-name', item.name));
      const relativeParent = item.path.includes('/') ? item.path.slice(0, item.path.lastIndexOf('/')) : '';
      const detail = (item.locked ? '需密码 · ' : '') + ((state.search || state.type !== 'all') && relativeParent ? relativeParent : item.isDirectory ? '文件夹' : typeNames[type]);
      label.append(node('span', 'file-path', detail));
      open.append(fileIcon(item), label); open.title = item.name + (relativeParent ? '\n' + relativeParent : '');
      open.addEventListener('click', () => item.isDirectory ? navigate(item.path) : openFile(item)); cell.append(checkbox, open);
      const hasSize = item.size !== undefined && item.size !== null;
      const size = node('span', 'size-column', (item.isDirectory && hasSize && item.sizeComplete === false ? '≥ ' : '') + formatSize(item.size));
      if (item.isDirectory && hasSize) size.title = item.sizeComplete === false ? '部分统计：已解锁内容的大小，或已扫描的部分内容。' : '文件夹及子文件夹的总大小。';
      const date = node('span', 'date-column', formatDate(item.modified));
      if (item.modified) date.title = new Date(Number(item.modified) < 1e11 ? Number(item.modified) * 1000 : Number(item.modified)).toLocaleString('zh-CN');
      const actions = node('div', 'action-column');
      const download = node(item.isDirectory ? 'button' : 'a', 'row-action', '↓'); download.title = item.isDirectory ? '下载文件夹（ZIP）' : '下载文件'; download.setAttribute('aria-label', '下载 ' + item.name);
      if (item.isDirectory) download.addEventListener('click', () => downloadZip([item.path]));
      else { download.href = fileUrl(item.path, true); download.setAttribute('download', item.name); download.addEventListener('click', event => { if (!validateDownloadSize([item])) event.preventDefault(); else if (item.locked) { event.preventDefault(); downloadSingle(item); } }); }
      const rename = node('button', 'row-action', '✎'); rename.title = '重命名'; rename.setAttribute('aria-label', '重命名 ' + item.name); rename.addEventListener('click', () => renameItem(item));
      const remove = node('button', 'row-action delete', '×'); remove.title = '删除'; remove.setAttribute('aria-label', '删除 ' + item.name); remove.addEventListener('click', () => deleteItems([item]));
      actions.append(download, rename, remove); row.append(cell, size, date, actions); row.classList.toggle('selected', checkbox.checked); $('file-list').append(row);
    });
    updateSelection();
  }
  function updateSelection() {
    const count = state.selected.size;
    $('selection-bar').hidden = !count; $('selection-count').textContent = '已选择 ' + count + ' 项';
    $('select-all').checked = state.items.length > 0 && count === state.items.length;
    $('select-all').indeterminate = count > 0 && count < state.items.length;
    $('select-all').disabled = !state.items.length;
    $('grid-select-all').checked = $('select-all').checked; $('grid-select-all').indeterminate = $('select-all').indeterminate; $('grid-select-all').disabled = $('select-all').disabled;
  }
  function setActiveType(type) {
    state.type = type;
    document.querySelectorAll('.filter').forEach(button => { const selected = button.dataset.type === type; button.classList.toggle('active', selected); button.setAttribute('aria-pressed', String(selected)); });
  }
  function promptAuth(mode, share = state.share) {
    if (authPending) return authPending.promise;
    let resolve, reject;
    const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
    authPending = { mode, share, resolve, reject, promise };
    $('auth-password').value = ''; $('auth-error').textContent = ''; setAuthMode(mode); showDialog('auth-dialog'); $('auth-password').focus();
    return promise;
  }
  function setAuthMode(mode) {
    if (!authPending) return;
    authPending.mode = mode;
    $('auth-title').textContent = mode === 'admin' ? '管理员登录' : '输入访问密码';
    $('auth-description').textContent = mode === 'admin' ? '使用手机 App 中设置的管理员密码，管理文件和共享设置。' : '“' + (authPending.share && authPending.share.name || '共享项目') + '”已设置访问密码。';
    $('auth-submit').textContent = mode === 'admin' ? '登录管理' : '进入共享';
    $('auth-switch-admin').hidden = mode === 'admin'; $('auth-error').textContent = '';
  }
  async function ensureAdmin() {
    if (state.admin) return;
    try { state.settings = await api('/api/admin/settings'); state.admin = true; updateAccessBadge(); return; }
    catch (error) { if (error.status !== 401 && error.status !== 403) throw error; }
    await promptAuth('admin');
  }
  async function adminOperation(operation) {
    await ensureAdmin();
    try { return await operation(); }
    catch (error) { if (error.status !== 401) throw error; state.admin = false; updateAccessBadge(); await ensureAdmin(); return operation(); }
  }
  function askText({ title, description = '', label = '名称', value = '', type = 'text', required = true, submit = '保存' }) {
    if (textPending) return Promise.reject(new Error('请先完成当前操作。'));
    const promise = new Promise((resolve, reject) => { textPending = { resolve, reject, type }; });
    $('text-title').textContent = title; $('text-description').textContent = description; $('text-label').textContent = label;
    $('text-input').type = type; $('text-input').value = value; $('text-input').required = required; $('text-input').autocomplete = type === 'password' ? 'new-password' : 'off';
    $('text-submit').textContent = submit; $('text-error').textContent = ''; showDialog('text-dialog'); $('text-input').focus(); $('text-input').select();
    return promise;
  }
  function confirmAction(title, message, label = '确认', danger = true) {
    if (confirmPending) return Promise.resolve(false);
    const promise = new Promise(resolve => { confirmPending = resolve; });
    $('confirm-title').textContent = title; $('confirm-message').textContent = message; $('confirm-ok').textContent = label; $('confirm-ok').className = 'button ' + (danger ? 'danger' : 'primary');
    showDialog('confirm-dialog'); return promise;
  }
  function validateName(value) {
    if (!value.trim() || value === '.' || value === '..' || /[\\/\u0000-\u001f]/.test(value)) throw new Error('名称不能为空，不能包含斜杠或控制字符，也不能是 . 或 ..。');
    return value.trim();
  }
  async function renameItem(item) {
    const shareId = state.share.id;
    try {
      await ensureAdmin();
      const name = await askText({ title: '重命名' + (item.isDirectory ? '文件夹' : '文件'), description: item.name, value: item.name });
      if (name === item.name) return;
      await adminOperation(() => post('/api/rename', { shareId, path: item.path, name }));
      toast('已重命名为“' + name + '”。'); await loadPublic(); renderShares(); await loadListing();
    } catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
  }
  async function deleteItems(items) {
    if (!items.length) return; const shareId = state.share.id;
    try {
      await ensureAdmin();
      const names = items.slice(0, 4).map(item => '“' + item.name + '”').join('、');
      const confirmed = await confirmAction(items.length > 1 ? '删除 ' + items.length + ' 个项目？' : '删除这个' + (items[0].isDirectory ? '文件夹' : '文件') + '？', names + (items.length > 4 ? ' 等 ' + items.length + ' 个项目' : '') + '\n文件夹及其内容会从手机中删除，此操作无法撤销。', '确认删除');
      if (!confirmed) return;
      await adminOperation(() => post('/api/delete', { shareId, paths: items.map(item => item.path) }));
      toast('已删除 ' + items.length + ' 个项目。'); await loadPublic(); await loadListing();
    } catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
  }
  async function mkdir() {
    if (!state.share || !state.share.isDirectory) return; const shareId = state.share.id, path = state.path;
    try { await ensureAdmin(); const name = await askText({ title: '新建文件夹', description: '在当前文件夹中创建一个新文件夹。', submit: '创建文件夹' }); await adminOperation(() => post('/api/mkdir', { shareId, path, name })); toast('文件夹已创建。'); await loadListing(); }
    catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
  }
  async function previewOrganize() {
    if (!state.share || !state.share.isDirectory) return;
    const shareId = state.share.id, path = state.path, button = $('organize-button');
    busy(button, true, '正在预览…');
    try {
      const result = await adminOperation(() => post('/api/organize', { shareId, path, preview: true }));
      const moves = Array.isArray(result.moves) ? result.moves : [], count = Number(result.count) || moves.length;
      if (!count) { toast('当前目录没有需要整理的文件。现有子文件夹会保留。'); return; }
      organizePlan = { shareId, path }; $('organize-error').textContent = ''; $('organize-title').textContent = '按类型整理当前文件夹'; $('organize-eyebrow').textContent = '整理前预览'; $('organize-cancel').textContent = '取消'; $('organize-confirm').hidden = false;
      $('organize-description').textContent = count + ' 个文件将移入相应的类型文件夹。仅整理当前目录中的文件，现有子文件夹会保留。同名文件会自动添加编号。';
      $('organize-preview').replaceChildren();
      moves.slice(0, 30).forEach(move => { const row = node('div', 'organize-move'); row.append(node('span', 'organize-from', move.from), node('span', 'organize-arrow', '→'), node('span', 'organize-to', move.to)); $('organize-preview').append(row); });
      $('organize-notice').textContent = moves.length > 30 ? '预览前 30 个移动计划，共 ' + count + ' 个文件。确认后会在手机上实际移动文件。' : '确认后会在手机上实际移动文件。';
      showDialog('organize-dialog');
    } catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
    finally { busy(button, false); }
  }
  function validateDownloadSize(items) {
    const knownSize = items.reduce((sum, item) => sum + (item.isDirectory ? 0 : Number(item.size) || 0), 0);
    if (knownSize > state.maxDownloadBytes) { toast('所选文件超过单次下载上限 ' + formatSize(state.maxDownloadBytes) + '，请减少选择或在设置中调整上限。', true); return false; }
    return true;
  }
  async function ensureItemReadAccess(item, share = state.share, stillNeeded = () => true) {
    if (!stillNeeded()) throw cancelledError();
    if (!item.locked) return;
    const requestPath = '/api/list?' + new URLSearchParams({ share: share.id, path: item.path });
    try { await api(requestPath); }
    catch (error) {
      if (!stillNeeded()) throw cancelledError();
      if (!isAuthenticationError(error)) throw error;
      const candidate = state.shares.find(entry => String(entry.id) === String(item.lockedShareId));
      await promptAuth('share', protectedShare(error, candidate || share));
      if (!stillNeeded()) throw cancelledError();
      await api(requestPath);
    }
    if (!stillNeeded()) throw cancelledError();
    item.locked = false;
    if (state.items.includes(item)) renderFiles();
  }
  async function downloadSingle(item) {
    try {
      await ensureItemReadAccess(item); if (!validateDownloadSize([item])) return;
      const link = node('a'); link.href = fileUrl(item.path, true); link.download = item.name; document.body.append(link); link.click(); link.remove();
    } catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
  }
  async function downloadZip(paths) {
    if (!state.share || !paths.length) return;
    if (!validateDownloadSize(state.items.filter(item => paths.includes(item.path)))) return;
    try { for (const item of state.items.filter(item => paths.includes(item.path) && item.locked)) await ensureItemReadAccess(item); }
    catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); return; }
    // A native form lets the browser stream large ZIP downloads directly to disk.
    // Unlike fetch().blob(), it does not retain the entire archive in JavaScript memory.
    const form = node('form'); form.method = 'POST'; form.action = '/api/zip'; form.target = 'download-frame'; form.hidden = true;
    for (const [name, value] of [['shareId', state.share.id], ['paths', JSON.stringify(paths)]]) { const input = node('input'); input.type = 'hidden'; input.name = name; input.value = value; form.append(input); }
    pendingDownload = { shareId: state.share.id, paths: paths.slice() };
    document.body.append(form); form.submit(); form.remove(); toast('正在准备 ZIP，浏览器将开始下载。文件夹大小会由手机检查。', false, 6500);
  }
  function updateMediaNavigation() {
    $('media-navigation').hidden = !previewSession;
    if (!previewSession) { $('media-position').textContent = ''; $('media-prev').disabled = true; $('media-next').disabled = true; return; }
    $('media-position').textContent = (previewSession.index + 1) + ' / ' + previewSession.items.length;
    $('media-prev').disabled = mediaSwitchBusy || previewSession.index <= 0;
    $('media-next').disabled = mediaSwitchBusy || previewSession.index >= previewSession.items.length - 1;
    const noun = previewSession.type === 'image' ? '张照片' : '个视频';
    $('media-prev').setAttribute('aria-label', '上一' + noun); $('media-next').setAttribute('aria-label', '下一' + noun);
  }
  async function switchPreview(direction) {
    if (!previewSession || mediaSwitchBusy) return;
    const session = previewSession, previousIndex = session.index, nextIndex = previousIndex + direction;
    if (nextIndex < 0 || nextIndex >= session.items.length) return;
    session.index = nextIndex;
    const opened = await openFile(session.items[nextIndex], session, true);
    if (!opened && previewSession === session) { session.index = previousIndex; await openFile(session.items[previousIndex], session); }
  }
  async function openFile(item, session = null, switching = false) {
    const type = safeType(item), share = session ? session.share : state.share;
    if (!['image', 'video', 'audio'].includes(type)) { await downloadSingle(item); return false; }
    const generation = ++mediaGeneration;
    if (switching) {
      // Release the previous decoder and audio stream before any password prompt.
      destroyMedia(false); mediaSwitchBusy = true; updateMediaNavigation();
      $('media-stage').replaceChildren(node('p', 'media-loading', '正在打开下一个' + typeNames[type] + '…'));
    }
    try { await ensureItemReadAccess(item, share, () => generation === mediaGeneration); }
    catch (error) { if (generation === mediaGeneration) { mediaSwitchBusy = false; updateMediaNavigation(); if (error.name !== 'CancelledError') toast(messageOf(error), true); } return false; }
    if (generation !== mediaGeneration) return false;
    if (['image', 'video'].includes(type)) {
      if (session) previewSession = session;
      else {
        const queue = state.items.filter(entry => !entry.isDirectory && safeType(entry) === type);
        const index = queue.findIndex(entry => entry.path === item.path);
        previewSession = { share, type, items: index < 0 ? [item] : queue.slice(), index: index < 0 ? 0 : index };
      }
    } else previewSession = null;
    destroyMedia(false); mediaSwitchBusy = false; updateMediaNavigation();
    $('media-title').textContent = item.name;
    const relativeParent = item.path.includes('/') ? item.path.slice(0, item.path.lastIndexOf('/')) : '';
    $('media-kind').textContent = typeNames[type] + ' · ' + formatSize(item.size) + (relativeParent ? ' · ' + relativeParent : '');
    $('media-error').textContent = ''; $('media-stage').replaceChildren(); $('media-stage').classList.toggle('audio-stage', type === 'audio');
    $('media-download').href = fileUrl(item.path, true, share.id); $('media-download').download = item.name; $('media-download').onclick = event => { if (!validateDownloadSize([item])) event.preventDefault(); };
    $('playback-controls').hidden = type === 'image'; $('playback-rate').value = '1';
    if (type === 'image') {
      const image = node('img'); image.alt = item.name; image.src = fileUrl(item.path, false, share.id); image.addEventListener('error', () => { if (generation === mediaGeneration) $('media-error').textContent = '无法预览这张照片。可能需要重新输入访问密码，或当前浏览器不支持此格式。可下载后打开。'; }); $('media-stage').append(image);
    } else {
      if (type === 'audio') { const art = node('div', 'audio-art'); art.append(node('span', '', '♫'), node('p', '', item.name)); $('media-stage').append(art); }
      const media = node(type); activeMedia = media; media.controls = true; media.preload = 'metadata'; media.setAttribute('playsinline', ''); media.src = fileUrl(item.path, false, share.id);
      if (type === 'video') media.poster = thumbnailUrl(item.path, share.id);
      media.addEventListener('pause', () => { media.muted = true; });
      media.addEventListener('play', () => { if (activeMedia !== media || !$('media-dialog').open) { media.pause(); media.muted = true; return; } media.muted = false; });
      media.addEventListener('ended', () => { media.muted = true; });
      media.addEventListener('error', () => { if (activeMedia === media) $('media-error').textContent = '当前浏览器无法播放这个文件。请检查访问密码或下载原文件；视频编码是否支持由浏览器决定。'; });
      $('media-stage').append(media);
    }
    showDialog('media-dialog');
    return true;
  }
  function destroyMedia(clearPreview = true) {
    if (clearPreview) { previewSession = null; mediaGeneration++; mediaSwitchBusy = false; updateMediaNavigation(); }
    if (activeMedia) { const old = activeMedia; activeMedia = null; old.pause(); old.muted = true; try { old.currentTime = 0; } catch (_) { /* Metadata may not be loaded yet. */ } old.removeAttribute('src'); old.removeAttribute('poster'); old.querySelectorAll('source').forEach(source => source.remove()); old.load(); old.remove(); }
    $('media-stage').querySelectorAll('img').forEach(image => { image.removeAttribute('src'); image.remove(); });
    $('media-stage').replaceChildren();
  }
  async function openSettings() {
    try { await ensureAdmin(); await refreshSettings(); showDialog('settings-dialog'); }
    catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
  }
  async function refreshSettings() {
    state.settings = await adminOperation(() => api('/api/admin/settings'));
    const settings = state.settings;
    $('setting-device').value = settings.deviceName || ''; $('setting-title').value = settings.title || ''; $('setting-subtitle').value = settings.subtitle || '';
    $('setting-limit').value = Number(Number(settings.maxDownloadGb || 5).toFixed(3)); $('setting-admin-password').value = ''; $('settings-error').textContent = '';
    renderSettingsShares();
  }
  function renderSettingsShares() {
    $('settings-share-list').replaceChildren();
    const shares = state.settings && Array.isArray(state.settings.shares) ? state.settings.shares : [];
    if (!shares.length) $('settings-share-list').append(node('p', 'muted', '还没有共享项目，请在下方添加。'));
    shares.forEach(share => {
      const row = node('div', 'settings-share'), detail = node('div'), title = node('strong', '', share.name);
      title.append(node('span', 'password-status', share.passwordSet ? '已加密' : '免密码')); detail.append(title, node('p', '', share.path));
      const actions = node('div', 'share-admin-actions'), password = node('button', 'text-button', '设置密码'), remove = node('button', 'text-button remove-share', '取消共享');
      password.addEventListener('click', () => changeSharePassword(share)); remove.addEventListener('click', () => unshare(share)); actions.append(password, remove); row.append(detail, actions); $('settings-share-list').append(row);
    });
  }
  async function changeSharePassword(share) {
    try {
      const password = await askText({ title: '设置访问密码', description: '“' + share.name + '”\n留空可取消访问密码。更改后，访客需要使用新密码。', label: '访问密码', type: 'password', required: false });
      await adminOperation(() => post('/api/admin/share-password', { id: share.id, password })); toast(password ? '访问密码已更新。' : '已取消访问密码。'); await refreshSettings(); await loadPublic();
    } catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
  }
  async function unshare(share) {
    try { if (!await confirmAction('取消共享？', '“' + share.name + '”将不再通过网页共享，手机上的原文件仍会保留。', '取消共享')) return; await adminOperation(() => post('/api/admin/unshare', { id: share.id })); toast('已取消共享。'); await refreshSettings(); await loadPublic(); renderShares(); }
    catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
  }
  function uploadFile(file, shareId, path, overwrite, onProgress) {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest(); uploadRequest = xhr; xhr.open('POST', '/api/upload?' + new URLSearchParams({ share: shareId, path, name: file.name, overwrite: overwrite ? '1' : '0' }));
      xhr.setRequestHeader('Content-Type', 'application/octet-stream'); xhr.upload.onprogress = onProgress;
      xhr.onerror = () => reject(new ApiError('上传连接中断，请检查手机共享服务。', 0));
      xhr.onabort = () => { const error = new Error('上传已取消。'); error.name = 'CancelledError'; reject(error); };
      xhr.onload = () => {
        let result = {}; try { result = JSON.parse(xhr.responseText || '{}'); } catch (_) { /* Keep the generic status message. */ }
        if (xhr.status >= 200 && xhr.status < 300) resolve(result);
        else reject(new ApiError(result.error || result.message || ({ 409: '已有同名文件。', 401: '管理员登录已失效。', 403: '没有上传权限。', 413: '文件超过允许上传的大小。' }[xhr.status]) || '上传失败（' + xhr.status + '）。', xhr.status));
      };
      xhr.send(file);
    });
  }
  async function uploadFiles(files) {
    if (!state.share || !state.share.isDirectory || !files.length) return;
    if (uploading) { toast('请等待当前上传完成。'); return; }
    const shareId = state.share.id, path = state.path;
    try { await ensureAdmin(); } catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); return; }
    uploading = true; uploadCancelled = false; $('upload-progress').hidden = false; $('upload-button').disabled = true;
    let uploaded = 0, skipped = 0, failed = 0;
    const totalBytes = files.reduce((total, file) => total + file.size, 0); let finishedBytes = 0;
    for (let index = 0; index < files.length; index++) {
      const file = files[index]; if (uploadCancelled) break;
      $('upload-label').textContent = '正在上传 ' + (index + 1) + ' / ' + files.length + '：' + file.name;
      $('upload-status').textContent = formatSize(finishedBytes) + ' / ' + formatSize(totalBytes);
      const onProgress = event => { if (event.lengthComputable) { $('upload-meter').value = totalBytes ? ((finishedBytes + event.loaded) / totalBytes) * 100 : ((index + 1) / files.length) * 100; $('upload-status').textContent = formatSize(finishedBytes + event.loaded) + ' / ' + formatSize(totalBytes); } };
      try {
        try { await uploadFile(file, shareId, path, false, onProgress); }
        catch (error) {
          if (error.status === 409) { const yes = await confirmAction('同名文件已存在', '“' + file.name + '”已存在。是否用此次上传的文件覆盖？原文件内容将被替换。', '覆盖文件'); if (yes && !uploadCancelled) await uploadFile(file, shareId, path, true, onProgress); else { skipped++; finishedBytes += file.size; continue; } }
          else if (error.status === 401) { state.admin = false; await ensureAdmin(); if (!uploadCancelled) await uploadFile(file, shareId, path, false, onProgress); }
          else throw error;
        }
        uploaded++;
      } catch (error) { if (error.name === 'CancelledError') { uploadCancelled = true; break; } failed++; toast(file.name + '：' + messageOf(error), true); }
      finishedBytes += file.size; $('upload-meter').value = totalBytes ? finishedBytes / totalBytes * 100 : (index + 1) / files.length * 100;
    }
    uploading = false; uploadRequest = null; $('upload-button').disabled = !state.share || !state.share.isDirectory;
    $('upload-label').textContent = uploadCancelled ? '上传已取消' : '上传完成';
    $('upload-status').textContent = '成功 ' + uploaded + ' 个' + (skipped ? ' · 跳过 ' + skipped + ' 个' : '') + (failed ? ' · 失败 ' + failed + ' 个' : '');
    toast($('upload-status').textContent, Boolean(failed)); await loadListing();
    setTimeout(() => { if (!uploading) $('upload-progress').hidden = true; }, 6000);
  }
  function cancelledError() { const error = new Error('操作已取消。'); error.name = 'CancelledError'; return error; }

  document.querySelectorAll('[data-close]').forEach(button => button.addEventListener('click', () => closeDialog(button.dataset.close)));
  document.querySelectorAll('.donation-button').forEach(button => button.addEventListener('click', () => showDialog('donation-dialog')));
  for (const id of ['manage-button', 'mobile-manage', 'welcome-manage']) $(id).addEventListener('click', openSettings);
  $('refresh-button').addEventListener('click', async () => { const button = $('refresh-button'); busy(button, true); try { await loadPublic(); renderShares(); if (state.share) await loadListing(); toast('已刷新。'); } catch (error) { toast(messageOf(error), true); } finally { busy(button, false); } });
  $('search-input').addEventListener('input', () => { clearTimeout(searchTimer); searchTimer = setTimeout(() => { state.search = $('search-input').value.trim(); loadListing(); }, 320); });
  $('search-input').addEventListener('keydown', event => { if (event.key === 'Enter') { clearTimeout(searchTimer); state.search = $('search-input').value.trim(); loadListing(); } });
  $('type-filters').addEventListener('click', event => { const button = event.target.closest('[data-type]'); if (!button) return; setActiveType(button.dataset.type); loadListing(); });
  $('sort-field').addEventListener('change', () => { state.sort = $('sort-field').value; loadListing(); });
  $('sort-order').addEventListener('click', () => { state.order = state.order === 'asc' ? 'desc' : 'asc'; $('sort-order').textContent = state.order === 'asc' ? '↑' : '↓'; $('sort-order').title = state.order === 'asc' ? '切换为降序' : '切换为升序'; $('sort-order').setAttribute('aria-label', $('sort-order').title); loadListing(); });
  $('select-all').addEventListener('change', () => { state.selected = new Set($('select-all').checked ? state.items.map(item => item.path) : []); renderFiles(); });
  $('grid-select-all').addEventListener('change', () => { state.selected = new Set($('grid-select-all').checked ? state.items.map(item => item.path) : []); renderFiles(); });
  $('view-list').addEventListener('click', () => setViewMode('list'));
  $('view-grid').addEventListener('click', () => setViewMode('grid'));
  $('tile-size').addEventListener('input', () => { state.tileSize = clampTileSize($('tile-size').value); applyViewSettings(); clearTimeout(tileSizeTimer); tileSizeTimer = setTimeout(commitTileSize, 280); });
  $('tile-size').addEventListener('change', commitTileSize);
  $('clear-selection').addEventListener('click', () => { state.selected.clear(); renderFiles(); });
  $('download-selected').addEventListener('click', () => downloadZip(Array.from(state.selected)));
  $('delete-selected').addEventListener('click', () => deleteItems(state.items.filter(item => state.selected.has(item.path))));
  $('mkdir-button').addEventListener('click', mkdir);
  $('organize-button').addEventListener('click', previewOrganize);
  $('organize-confirm').addEventListener('click', async () => {
    if (!organizePlan) return; const plan = organizePlan, button = $('organize-confirm'); busy(button, true, '正在整理…'); $('organize-error').textContent = '';
    try {
      const result = await adminOperation(() => post('/api/organize', { ...plan, preview: false }));
      const failures = Array.isArray(result.failures) ? result.failures : [], skipped = Array.isArray(result.skipped) ? result.skipped : [];
      const issues = failures.map(issue => ({ name: issue.from + ' → ' + issue.to, error: (issue.moved ? '文件已移动，更新配置时出错：' : '') + issue.error })).concat(skipped.map(issue => ({ name: issue.path, error: '已跳过：' + issue.error })));
      const summary = '成功整理 ' + (Number(result.count) || 0) + ' 个' + (failures.length ? ' · 失败 ' + failures.length + ' 个' : '') + (skipped.length ? ' · 跳过 ' + skipped.length + ' 个' : '');
      toast(summary, Boolean(failures.length), 7500);
      if (issues.length) {
        organizePlan = null; $('organize-title').textContent = '整理结果'; $('organize-eyebrow').textContent = '文件整理'; $('organize-description').textContent = summary + '。以下项目需要查看：'; $('organize-confirm').hidden = true; $('organize-cancel').textContent = '关闭'; $('organize-preview').replaceChildren();
        issues.slice(0, 5).forEach(issue => { const row = node('div', 'organize-issue'); row.append(node('strong', '', issue.name), node('p', '', issue.error)); $('organize-preview').append(row); });
        $('organize-notice').textContent = (issues.length > 5 ? '仅显示前 5 项。' : '') + '请检查相应路径的文件权限和状态，再重新预览整理。';
      } else closeDialog('organize-dialog');
      await loadPublic(); if (state.share) await loadListing();
    } catch (error) { if (error.name !== 'CancelledError') $('organize-error').textContent = messageOf(error); }
    finally { busy(button, false); }
  });
  $('organize-dialog').addEventListener('close', () => { organizePlan = null; });
  $('upload-button').addEventListener('click', async () => { try { await ensureAdmin(); $('upload-input').click(); } catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); } });
  $('upload-input').addEventListener('change', () => { const files = Array.from($('upload-input').files); $('upload-input').value = ''; uploadFiles(files); });
  $('cancel-upload').addEventListener('click', () => { uploadCancelled = true; if (uploadRequest) uploadRequest.abort(); });
  let dragDepth = 0;
  $('drop-area').addEventListener('dragenter', event => { if (!state.share || !state.share.isDirectory || !event.dataTransfer.types.includes('Files')) return; event.preventDefault(); dragDepth++; $('drop-overlay').hidden = false; });
  $('drop-area').addEventListener('dragover', event => { if (state.share && state.share.isDirectory && event.dataTransfer.types.includes('Files')) { event.preventDefault(); event.dataTransfer.dropEffect = 'copy'; } });
  $('drop-area').addEventListener('dragleave', () => { dragDepth--; if (dragDepth <= 0) { dragDepth = 0; $('drop-overlay').hidden = true; } });
  $('drop-area').addEventListener('drop', event => {
    event.preventDefault(); dragDepth = 0; $('drop-overlay').hidden = true;
    const entries = Array.from(event.dataTransfer.items || []);
    if (entries.some(item => item.webkitGetAsEntry && item.webkitGetAsEntry() && item.webkitGetAsEntry().isDirectory)) { toast('请选择文件上传。文件夹可先压缩为 ZIP，再拖入上传。', true); return; }
    uploadFiles(Array.from(event.dataTransfer.files));
  });
  $('auth-switch-admin').addEventListener('click', () => { setAuthMode('admin'); $('auth-password').focus(); });
  $('auth-form').addEventListener('submit', async event => {
    event.preventDefault(); if (!authPending) return; const pending = authPending, button = $('auth-submit'); $('auth-error').textContent = ''; busy(button, true, '正在验证…');
    try {
      if (pending.mode === 'admin') { await post('/api/admin/login', { password: $('auth-password').value }); state.admin = true; updateAccessBadge(); }
      else {
        await post('/api/unlock', { shareId: pending.share.id, password: $('auth-password').value });
        const unlockedId = String(pending.share.id);
        state.shares.forEach(share => { if (String(share.id) === unlockedId) share.locked = false; });
        if (state.share && String(state.share.id) === unlockedId) state.share.locked = false;
        pending.share.locked = false;
        renderShares();
      }
      authPending = null; closeDialog('auth-dialog'); pending.resolve();
    } catch (error) { $('auth-error').textContent = messageOf(error); $('auth-password').select(); }
    finally { busy(button, false); }
  });
  $('auth-dialog').addEventListener('close', () => { if (authPending) { const pending = authPending; authPending = null; pending.reject(cancelledError()); } $('auth-password').value = ''; });
  $('text-form').addEventListener('submit', event => {
    event.preventDefault(); if (!textPending) return;
    try { const value = textPending.type === 'password' ? $('text-input').value : validateName($('text-input').value); const pending = textPending; textPending = null; closeDialog('text-dialog'); pending.resolve(value); }
    catch (error) { $('text-error').textContent = messageOf(error); }
  });
  $('text-dialog').addEventListener('close', () => { if (textPending) { const pending = textPending; textPending = null; pending.reject(cancelledError()); } $('text-input').value = ''; });
  $('confirm-cancel').addEventListener('click', () => closeDialog('confirm-dialog'));
  $('confirm-ok').addEventListener('click', () => { const resolve = confirmPending; confirmPending = null; closeDialog('confirm-dialog'); if (resolve) resolve(true); });
  $('confirm-dialog').addEventListener('close', () => { if (confirmPending) { const resolve = confirmPending; confirmPending = null; resolve(false); } });
  $('media-close').addEventListener('click', () => { destroyMedia(); closeDialog('media-dialog'); });
  $('media-prev').addEventListener('click', () => switchPreview(-1));
  $('media-next').addEventListener('click', () => switchPreview(1));
  $('media-dialog').addEventListener('close', destroyMedia);
  $('media-dialog').addEventListener('cancel', destroyMedia);
  $('media-stop').addEventListener('click', () => { if (!activeMedia) return; activeMedia.pause(); activeMedia.muted = true; try { activeMedia.currentTime = 0; } catch (_) { /* Playback metadata may still be loading. */ } });
  $('playback-rate').addEventListener('change', () => { if (activeMedia) activeMedia.playbackRate = Number($('playback-rate').value); });
  window.addEventListener('pagehide', destroyMedia);
  document.addEventListener('visibilitychange', () => { if (document.hidden && activeMedia) { activeMedia.pause(); activeMedia.muted = true; } });
  document.addEventListener('keydown', event => {
    if (event.key === '/' && !event.ctrlKey && !event.metaKey && !document.querySelector('dialog[open]') && !['INPUT', 'TEXTAREA', 'SELECT'].includes(event.target.tagName) && state.share) { event.preventDefault(); $('search-input').focus(); }
    if (['ArrowLeft', 'ArrowRight'].includes(event.key) && previewSession && $('media-dialog').open && !$('auth-dialog').open && !['INPUT', 'TEXTAREA', 'SELECT', 'VIDEO', 'AUDIO'].includes(event.target.tagName)) { event.preventDefault(); switchPreview(event.key === 'ArrowLeft' ? -1 : 1); }
  });
  $('settings-form').addEventListener('submit', async event => {
    event.preventDefault(); $('settings-error').textContent = ''; const button = $('settings-save'); busy(button, true, '正在保存…');
    const payload = { deviceName: $('setting-device').value.trim(), title: $('setting-title').value.trim(), subtitle: $('setting-subtitle').value, maxDownloadGb: Number($('setting-limit').value) };
    if ($('setting-admin-password').value) payload.adminPassword = $('setting-admin-password').value;
    try { if (!payload.deviceName || !payload.title) throw new Error('手机名称和网页标题不能为空。'); if (!Number.isFinite(payload.maxDownloadGb) || payload.maxDownloadGb <= 0) throw new Error('请输入大于 0 的下载大小上限。'); await adminOperation(() => post('/api/admin/settings', payload)); toast('设置已保存。'); $('setting-admin-password').value = ''; await loadPublic(); await refreshSettings(); }
    catch (error) { if (error.name !== 'CancelledError') $('settings-error').textContent = messageOf(error); }
    finally { busy(button, false); }
  });
  $('add-share-form').addEventListener('submit', async event => {
    event.preventDefault(); const button = $('share-add'); busy(button, true, '正在添加…'); $('share-error').textContent = '';
    try { await adminOperation(() => post('/api/admin/share', { path: $('share-path').value.trim(), password: $('share-password').value })); $('share-path').value = ''; $('share-password').value = ''; toast('共享项目已添加。'); await refreshSettings(); await loadPublic(); }
    catch (error) { if (error.name !== 'CancelledError') $('share-error').textContent = messageOf(error); }
    finally { busy(button, false); }
  });
  $('stop-service').addEventListener('click', async () => {
    try {
      if (!await confirmAction('关闭共享服务？', '所有设备将无法访问这台手机的共享页面。需要在手机 App 中重新开启服务才能再次连接。', '关闭共享服务')) return;
      await adminOperation(() => post('/api/admin/stop', {})); state.stopped = true; destroyMedia(); closeDialog('media-dialog'); closeDialog('settings-dialog'); state.listGeneration++;
      document.querySelector('.online').textContent = '共享服务已关闭';
      if (state.share) { state.items = []; state.selected.clear(); updateSelection(); $('file-list').replaceChildren(); showListState('共享服务已关闭', '请在手机 App 中开启服务，然后刷新此页面。', '▯'); $('folder-meta').textContent = '当前无法访问手机文件'; }
      toast('共享服务已关闭。请在手机 App 中重新开启。', false, 10000);
    } catch (error) { if (error.name !== 'CancelledError') toast(messageOf(error), true); }
  });
  $('download-frame').addEventListener('load', async () => {
    try {
      const body = $('download-frame').contentDocument.body.textContent; if (!body.trim()) return; const result = JSON.parse(body);
      if (result.shareId && pendingDownload && state.share && String(pendingDownload.shareId) === String(state.share.id)) {
        const paths = pendingDownload.paths.slice(); await promptAuth('share', protectedShare({ details: result })); await downloadZip(paths); return;
      }
      if (result.error || result.message) toast(result.error || result.message, true, 8000);
    }
    catch (_) { /* Successful attachment responses do not replace the frame document. */ }
  });
  async function start() {
    try {
      await loadPublic();
      try { state.settings = await api('/api/admin/settings'); state.admin = true; updateAccessBadge(); } catch (_) { /* Visitors can browse without an administrator session. */ }
      const parameters = new URLSearchParams(location.hash.slice(1)), requested = parameters.get('share');
      const share = state.shares.find(item => String(item.id) === requested) || state.shares[0];
      if (share) chooseShare(share, requested === String(share.id) ? parameters.get('path') || '' : '');
    } catch (error) {
      $('welcome').replaceChildren(node('div', 'welcome-illustration', '!'), node('h2', '', '无法连接手机'), node('p', '', messageOf(error)));
      const retry = node('button', 'button primary', '重新连接'); retry.addEventListener('click', () => location.reload()); $('welcome').append(retry);
    }
  }
  applyViewSettings();
  start();
})();
