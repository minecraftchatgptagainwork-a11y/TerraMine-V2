(() => {
  'use strict';

  const $ = (id) => document.getElementById(id);
  const state = { servers: [], selectedId: null, currentFilePath: '', editorPath: '', timer: null };
  const csrf = document.querySelector('meta[name="csrf-token"]')?.content || '';

  function toast(message, error = false) {
    const el = $('toast');
    if (!el) return;
    el.textContent = message;
    el.classList.toggle('error', error);
    el.classList.add('show');
    clearTimeout(toast.timer);
    toast.timer = setTimeout(() => el.classList.remove('show'), 3800);
  }

  async function api(url, options = {}) {
    const headers = { 'X-CSRF-Token': csrf, ...(options.headers || {}) };
    if (options.body && !(options.body instanceof FormData) && !headers['Content-Type']) {
      headers['Content-Type'] = 'application/json';
    }
    let response;
    try {
      response = await fetch(url, { ...options, headers, credentials: 'same-origin' });
    } catch (error) {
      throw new Error('Не удалось связаться с D.Mine. Проверь, запущена ли панель.');
    }
    if (response.status === 401) {
      window.location.href = '/login';
      throw new Error('Сессия завершилась. Войди снова.');
    }
    const type = response.headers.get('content-type') || '';
    const data = type.includes('application/json') ? await response.json() : {};
    if (!response.ok) throw new Error(data.error || `Ошибка запроса (${response.status}).`);
    return data;
  }

  function selectedServer() {
    return state.servers.find((server) => server.id === state.selectedId) || state.servers[0] || null;
  }

  function formatBytes(bytes) {
    if (!Number.isFinite(Number(bytes)) || Number(bytes) <= 0) return '0 Б';
    const units = ['Б', 'КБ', 'МБ', 'ГБ', 'ТБ'];
    let value = Number(bytes), index = 0;
    while (value >= 1024 && index < units.length - 1) { value /= 1024; index += 1; }
    return `${value.toFixed(index === 0 ? 0 : 1)} ${units[index]}`;
  }

  function formatUptime(seconds) {
    const h = Math.floor(seconds / 3600), m = Math.floor((seconds % 3600) / 60), s = seconds % 60;
    return h ? `${h} ч ${m} мин` : m ? `${m} мин ${s} сек` : `${s} сек`;
  }

  function setPage(name) {
    document.querySelectorAll('.view').forEach((el) => el.classList.toggle('active', el.id === `view-${name}`));
    document.querySelectorAll('.nav-link').forEach((el) => el.classList.toggle('active', el.dataset.page === name));
    const link = document.querySelector(`.nav-link[data-page="${name}"]`);
    if ($('crumbTitle')) $('crumbTitle').textContent = link ? link.textContent.trim() : 'Обзор';
    document.querySelector('.sidebar')?.classList.remove('open');
    if (name === 'servers') loadServers();
    if (name === 'console') loadConsole();
    if (name === 'files') loadFiles();
    if (name === 'plugins') loadPlugins();
    if (name === 'backups') loadBackups();
    if (name === 'settings') loadSettings();
    if (name === 'players') updatePlayersCount();
  }

  function populateServerSelect() {
    const select = $('activeServerSelect');
    if (!select) return;
    select.innerHTML = '';
    state.servers.forEach((server) => {
      const option = document.createElement('option');
      option.value = server.id;
      option.textContent = server.name;
      select.append(option);
    });
    if (state.selectedId && state.servers.some((s) => s.id === state.selectedId)) select.value = state.selectedId;
    else if (state.servers[0]) { state.selectedId = state.servers[0].id; select.value = state.selectedId; }
  }

  async function loadOverview() {
    try {
      const data = await api('/api/overview');
      state.servers = data.servers || [];
      populateServerSelect();
      const server = selectedServer();
      if (!server) return;
      const status = server.status || {};
      const running = Boolean(status.running);
      const transitional = ['starting', 'stopping'].includes(status.state);
      const stateLabel = status.state_label || (running ? 'Работает' : 'Остановлен');
      $('overviewStatus').textContent = stateLabel;
      $('overviewStatus').style.color = transitional ? '#e5b85c' : running ? 'var(--accent)' : status.state === 'error' ? '#ff858b' : 'var(--text)';
      $('overviewStatusHint').textContent = status.state === 'starting' ? 'Сервер загружается. Это может занять несколько минут.' : status.state === 'stopping' ? 'Сохраняем мир и ждём завершения Java…' : status.state === 'error' ? (status.last_error || 'Проверь консоль сервера.') : running ? `Время работы: ${formatUptime(status.uptime || 0)}` : (server.jar_exists ? 'Ожидает запуска' : 'Нужно загрузить JAR');
      $('overviewStatusHint').classList.toggle('online', running);
      ['startServer','stopServer','restartServer','bannerStart'].forEach((id) => { if ($(id)) $(id).disabled = transitional; });
      if ($('startServer')) $('startServer').textContent = status.state === 'starting' ? '◌ Запускаем…' : '▶ Запустить';
      if ($('stopServer')) $('stopServer').textContent = status.state === 'stopping' ? '◌ Останавливаем…' : '■ Остановить';
      $('overviewPlayers').innerHTML = status.players === null || status.players === undefined ? '— <small>/ —</small>' : `${status.players} <small>/ ${status.max_players ?? '—'}</small>`;
      $('overviewMemory').innerHTML = running ? `${status.memory_mb || 0} <small>МБ</small>` : '— <small>МБ</small>';
      $('overviewCpu').textContent = running ? `CPU: ${status.cpu_percent ?? 0}%` : 'CPU: —';
      $('overviewVersion').textContent = `${server.software}${server.version ? ` ${server.version}` : ''}`;
      $('overviewJar').textContent = `${server.jar_name} · ${server.jar_exists ? 'загружен' : 'не загружен'}`;
      $('serverHint').textContent = !server.jar_exists ? `Загрузи ${server.jar_name} в разделе «Мои серверы».` : !server.eula_ok ? 'Проверь eula.txt: после ознакомления с лицензией в нём должно быть eula=true.' : running ? 'Сервер запущен. Перед обслуживанием корректно останови его.' : 'Всё готово к запуску.';
      if ($('bannerStart')) $('bannerStart').textContent = status.state === 'starting' ? '◌ Запускаем…' : status.state === 'stopping' ? '◌ Останавливаем…' : running ? '■ Остановить сервер' : '▶ Запустить сервер';
      renderServerCards();
      loadRecentBackups();
    } catch (error) { toast(error.message, true); }
  }

  function renderServerCards() {
    const wrap = $('serverList');
    if (!wrap) return;
    wrap.innerHTML = '';
    state.servers.forEach((server) => {
      const running = Boolean(server.status?.running);
      const card = document.createElement('div');
      card.className = `server-card${server.id === state.selectedId ? ' selected' : ''}`;
      card.dataset.serverId = server.id;
      const phase = server.status?.state;
      const statusText = phase === 'starting' ? '◌ Запускается' : phase === 'stopping' ? '◌ Останавливается' : running ? '● Работает' : phase === 'error' ? '● Ошибка' : '○ Остановлен';
      card.innerHTML = `<div class="server-card-icon">▣</div><div class="server-card-main"><b></b><small></small></div><span class="server-card-status ${running ? 'online' : ''}">${statusText}</span>`;
      card.querySelector('b').textContent = server.name;
      card.querySelector('small').textContent = `${server.software}${server.version ? ' · ' + server.version : ''} · ${server.jar_exists ? server.jar_name : 'JAR не загружен'}`;
      card.addEventListener('click', () => {
        state.selectedId = server.id;
        populateServerSelect();
        renderServerCards();
        fillServerConfig(server);
        loadOverview();
      });
      wrap.append(card);
    });
    fillServerConfig(selectedServer());
  }

  async function loadServers() {
    try {
      const data = await api('/api/servers');
      state.servers = data.servers || [];
      populateServerSelect();
      renderServerCards();
    } catch (error) { toast(error.message, true); }
  }

  function fillServerConfig(server) {
    if (!server || !$('serverName')) return;
    $('serverName').value = server.name;
    $('serverSoftware').value = server.software;
    $('serverVersion').value = server.version || '';
    if ($('serverFolder')) $('serverFolder').value = server.folder || '';
    $('serverJar').value = server.jar_name;
    $('serverJava').value = server.java_path;
    $('serverMinRam').value = server.min_ram;
    $('serverMaxRam').value = server.max_ram;
    $('serverFolderPath').textContent = `Папка: ${server.folder || server.rel_dir}`;
  }

  async function saveServerConfig() {
    const server = selectedServer(); if (!server) return;
    const payload = {
      name: $('serverName').value.trim(), software: $('serverSoftware').value,
      version: $('serverVersion').value.trim(), folder: $('serverFolder')?.value.trim() || '', jar_name: $('serverJar').value.trim(),
      java_path: $('serverJava').value.trim(), min_ram: $('serverMinRam').value,
      max_ram: $('serverMaxRam').value,
    };
    try {
      await api(`/api/servers/${server.id}`, { method: 'PATCH', body: JSON.stringify(payload) });
      toast('Параметры сервера сохранены.'); await loadOverview();
    } catch (error) { toast(error.message, true); }
  }

  async function serverAction(action) {
    const server = selectedServer(); if (!server) return toast('Сначала выбери сервер.', true);
    try {
      const result = await api(`/api/servers/${server.id}/${action}`, { method: 'POST', body: '{}' });
      toast(result.message || 'Готово.');
      await loadOverview();
      // Keep the UI in a truthful transitional state until Java really starts/exits.
      const started = Date.now();
      while (Date.now() - started < 180000) {
        await new Promise(resolve => setTimeout(resolve, 1400));
        const current = await api(`/api/servers/${server.id}/status`);
        const phase = current.status.state;
        await loadOverview();
        if (phase !== 'starting' && phase !== 'stopping') break;
      }
      if (document.querySelector('#view-console.active')) loadConsole();
    } catch (error) { toast(error.message, true); }
  }

  async function restartServer() {
    if (!selectedServer()) return;
    if (!confirm('Остановить и снова запустить выбранный сервер?')) return;
    try {
      await serverAction('stop');
      setTimeout(() => serverAction('start'), 1800);
    } catch (error) { toast(error.message, true); }
  }

  async function loadConsole() {
    const server = selectedServer(); if (!server) return;
    $('consoleServerName').textContent = `${server.name.toLowerCase().replace(/\s+/g, '-')}@dmine`;
    try {
      const data = await api(`/api/servers/${server.id}/logs`);
      const output = $('consoleOutput'); output.innerHTML = '';
      if (!data.lines.length) {
        const welcome = document.createElement('div'); welcome.className = 'console-welcome'; welcome.textContent = 'D.Mine Console · Ожидание запуска сервера…'; output.append(welcome);
      } else {
        data.lines.forEach((entry) => {
          const row = document.createElement('div'); row.className = 'console-line';
          const time = document.createElement('span'); time.className = 'console-time'; time.textContent = `[${entry.time}]`;
          const line = document.createElement('span'); line.className = 'console-text'; line.textContent = entry.line;
          row.append(time, line); output.append(row);
        });
      }
      output.scrollTop = output.scrollHeight;
      const status = await api(`/api/servers/${server.id}/status`);
      $('consoleState').textContent = `● ${status.status.state_label || (status.status.running ? 'Работает' : 'Остановлен')}`;
      $('consoleState').style.color = ['starting','stopping'].includes(status.status.state) ? '#e5b85c' : status.status.running ? 'var(--accent)' : 'var(--muted)';
    } catch (error) { toast(error.message, true); }
  }

  async function sendCommand(command) {
    const server = selectedServer(); if (!server) return;
    try {
      const result = await api(`/api/servers/${server.id}/command`, { method: 'POST', body: JSON.stringify({ command }) });
      $('consoleCommand').value = '';
      toast(result.message || 'Команда отправлена.');
      setTimeout(loadConsole, 350);
    } catch (error) { toast(error.message, true); }
  }

  async function playerAction(action) {
    const server = selectedServer(); if (!server) return;
    const player = $('playerName').value.trim();
    if (!player) return toast('Введи ник игрока.', true);
    if (['ban', 'deop', 'whitelist_remove'].includes(action) && !confirm('Подтвердить действие для игрока ' + player + '?')) return;
    try {
      const result = await api(`/api/servers/${server.id}/player-action`, { method: 'POST', body: JSON.stringify({ action, player }) });
      toast(result.message || 'Команда отправлена.');
      setPage('console');
    } catch (error) { toast(error.message, true); }
  }

  async function updatePlayersCount() {
    const server = selectedServer(); if (!server) return;
    try {
      const data = await api(`/api/servers/${server.id}/status`);
      $('playersCount').innerHTML = data.status.players === null || data.status.players === undefined ? '— <small>игроков онлайн</small>' : `${data.status.players} <small>игроков онлайн</small>`;
    } catch (error) { toast(error.message, true); }
  }

  async function loadFiles(path = '') {
    const server = selectedServer(); if (!server) return;
    state.currentFilePath = path;
    try {
      const data = await api(`/api/files?server_id=${encodeURIComponent(server.id)}&path=${encodeURIComponent(path)}`);
      $('fileBreadcrumbs').textContent = '/' + (path ? path.split('/').join(' / ') : '');
      const list = $('fileList'); list.innerHTML = '';
      const head = document.createElement('div'); head.className = 'file-table-head'; head.innerHTML = '<span>Имя</span><span>Изменён</span><span>Размер</span><span></span>'; list.append(head);
      if (path) {
        const parent = path.split('/').slice(0, -1).join('/');
        const row = document.createElement('div'); row.className = 'file-row';
        row.innerHTML = '<div class="file-name"><span class="file-kind">↰</span><button>.. Назад</button></div><span>—</span><span>—</span><span></span>';
        row.querySelector('button').addEventListener('click', () => loadFiles(parent)); list.append(row);
      }
      if (!data.entries.length && !path) {
        const empty = document.createElement('div'); empty.className = 'empty-state'; empty.textContent = 'Папка сервера пока пуста. Загрузи JAR-файл в разделе «Мои серверы».'; list.append(empty);
      }
      data.entries.forEach((item) => {
        const row = document.createElement('div'); row.className = 'file-row';
        const name = document.createElement('div'); name.className = 'file-name';
        const icon = document.createElement('span'); icon.className = 'file-kind'; icon.textContent = item.is_dir ? '▰' : '▧';
        const button = document.createElement('button'); button.textContent = item.name;
        button.addEventListener('click', () => item.is_dir ? loadFiles([path, item.name].filter(Boolean).join('/')) : openFile([path, item.name].filter(Boolean).join('/')));
        name.append(icon, button);
        const modified = document.createElement('span'); modified.textContent = item.modified;
        const size = document.createElement('span'); size.textContent = item.is_dir ? 'Папка' : formatBytes(item.size);
        const action = document.createElement('span');
        row.append(name, modified, size, action); list.append(row);
      });
    } catch (error) { toast(error.message, true); }
  }

  async function openFile(path) {
    const server = selectedServer(); if (!server) return;
    try {
      const data = await api(`/api/files/read?server_id=${encodeURIComponent(server.id)}&path=${encodeURIComponent(path)}`);
      state.editorPath = data.path;
      $('editorTitle').textContent = data.path;
      $('editorContent').value = data.content;
      $('editorModal').classList.add('open');
    } catch (error) { toast(error.message, true); }
  }

  async function saveFile() {
    const server = selectedServer(); if (!server) return;
    try {
      const data = await api('/api/files/write', { method: 'PUT', body: JSON.stringify({ server_id: server.id, path: state.editorPath, content: $('editorContent').value }) });
      $('editorModal').classList.remove('open'); toast(data.message || 'Файл сохранён.'); loadFiles(state.currentFilePath);
    } catch (error) { toast(error.message, true); }
  }

  async function loadPlugins() {
    const server = selectedServer(); if (!server) return;
    try {
      const data = await api(`/api/plugins?server_id=${encodeURIComponent(server.id)}`);
      renderExtensions('pluginList', data.plugins || [], 'Плагины пока не загружены.', 'plugins');
      renderExtensions('modList', data.mods || [], 'Моды пока не загружены.', 'mods');
    } catch (error) { toast(error.message, true); }
  }

  function renderExtensions(id, items, emptyText, kind) {
    const wrap = $(id); wrap.innerHTML = '';
    if (!items.length) { const empty = document.createElement('div'); empty.className = 'empty-state slim'; empty.textContent = emptyText; wrap.append(empty); return; }
    items.forEach((item) => {
      const row = document.createElement('div'); row.className = 'extension-item';
      const icon = document.createElement('div'); icon.className = 'extension-icon'; icon.textContent = '◇';
      const copy = document.createElement('div'); copy.style.minWidth = '0'; copy.style.flex = '1';
      const name = document.createElement('b'); name.textContent = item.name;
      const size = document.createElement('small'); size.textContent = `${item.enabled ? 'Включён' : 'Отключён'} · ${formatBytes(item.size)} · ${item.modified}`;
      const actions = document.createElement('div'); actions.style.display = 'flex'; actions.style.gap = '5px';
      const toggle = document.createElement('button'); toggle.className = 'btn soft'; toggle.textContent = item.enabled ? 'Отключить' : 'Включить'; toggle.style.padding = '6px 8px'; toggle.style.fontSize = '9px';
      toggle.addEventListener('click', async () => {
        const server = selectedServer(); if (!server) return;
        try { const result = await api(`/api/extensions/${kind}/${encodeURIComponent(item.name)}/toggle?server_id=${encodeURIComponent(server.id)}`, { method: 'POST', body: '{}' }); toast(result.message); loadPlugins(); }
        catch (error) { toast(error.message, true); }
      });
      const remove = document.createElement('button'); remove.className = 'btn danger-soft'; remove.textContent = 'Удалить'; remove.style.padding = '6px 8px'; remove.style.fontSize = '9px';
      remove.addEventListener('click', async () => {
        const server = selectedServer(); if (!server) return;
        if (!confirm(`Удалить ${item.name}? Сервер должен быть остановлен.`)) return;
        try { const result = await api(`/api/extensions/${kind}/${encodeURIComponent(item.name)}?server_id=${encodeURIComponent(server.id)}`, { method: 'DELETE' }); toast(result.message); loadPlugins(); }
        catch (error) { toast(error.message, true); }
      });
      actions.append(toggle, remove); copy.append(name, size); row.append(icon, copy, actions); wrap.append(row);
    });
  }

  async function downloadExtensionFromUrl() {
    const server = selectedServer(); if (!server) return;
    const url = $('extensionUrl')?.value.trim();
    const kind = $('extensionKind')?.value || 'plugins';
    if (!url) return toast('Вставь прямую HTTPS-ссылку на .jar файл.', true);
    const button = $('extensionDownload'); if (button) { button.disabled = true; button.textContent = 'Скачиваем…'; }
    try {
      const result = await api('/api/extensions/download', { method: 'POST', body: JSON.stringify({ server_id: server.id, kind, url }) });
      toast(result.message || 'Расширение установлено.');
      $('extensionUrl').value = '';
      await loadPlugins();
    } catch (error) { toast(error.message, true); }
    finally { if (button) { button.disabled = false; button.textContent = 'Скачать и установить'; } }
  }

  async function uploadJar(kind, file) {
    const server = selectedServer(); if (!server || !file) return;
    const form = new FormData(); form.append('server_id', server.id); form.append('file', file);
    try {
      const result = await api(`/api/upload/${kind}`, { method: 'POST', body: form });
      toast(result.message || 'Файл загружен.');
      if (kind === 'server') await loadOverview(); else await loadPlugins();
    } catch (error) { toast(error.message, true); }
  }

  async function loadBackups() {
    const server = selectedServer(); if (!server) return;
    try {
      const data = await api(`/api/backups?server_id=${encodeURIComponent(server.id)}`);
      renderBackups(data.backups || []);
    } catch (error) { toast(error.message, true); }
  }

  function renderBackups(items) {
    const list = $('backupList'); list.innerHTML = '';
    $('backupTotal').textContent = items.length;
    const autos = items.filter((x) => x.auto).length; $('backupAuto').textContent = autos ? `${autos} авто` : 'По расписанию';
    if (!items.length) { const empty = document.createElement('div'); empty.className = 'empty-state'; empty.textContent = 'Резервных копий пока нет. Создай первую копию кнопкой выше.'; list.append(empty); return; }
    items.forEach((item) => {
      const row = document.createElement('div'); row.className = 'backup-row';
      const name = document.createElement('div'); name.className = 'backup-file';
      const icon = document.createElement('span'); icon.textContent = '▣';
      const title = document.createElement('b'); title.textContent = item.filename; title.title = item.filename;
      name.append(icon, title);
      const date = document.createElement('span'); date.textContent = item.created_at;
      const size = document.createElement('span'); size.textContent = formatBytes(item.size);
      const type = document.createElement('span'); type.textContent = item.auto ? 'Авто' : 'Вручную';
      const actions = document.createElement('div'); actions.className = 'backup-row-actions';
      const download = document.createElement('button'); download.className = 'btn soft'; download.textContent = 'Скачать'; download.addEventListener('click', () => { window.location.href = `/api/backups/${item.id}/download`; });
      const restore = document.createElement('button'); restore.className = 'btn'; restore.textContent = 'Восстановить'; restore.addEventListener('click', async () => {
        if (!confirm('Восстановить файлы из этой копии? Сервер должен быть остановлен. Существующие файлы с такими же именами будут перезаписаны.')) return;
        try { const result = await api(`/api/backups/${item.id}/restore`, { method: 'POST', body: '{}' }); toast(result.message); } catch (error) { toast(error.message, true); }
      });
      const remove = document.createElement('button'); remove.className = 'btn danger-soft'; remove.textContent = '×'; remove.title = 'Удалить копию'; remove.addEventListener('click', async () => {
        if (!confirm('Удалить эту резервную копию без возможности восстановления?')) return;
        try { const result = await api(`/api/backups/${item.id}`, { method: 'DELETE' }); toast(result.message); loadBackups(); } catch (error) { toast(error.message, true); }
      });
      actions.append(download, restore, remove); row.append(name, date, size, type, actions); list.append(row);
    });
  }

  async function loadRecentBackups() {
    const server = selectedServer(); if (!server || !$('recentBackups')) return;
    try {
      const data = await api(`/api/backups?server_id=${encodeURIComponent(server.id)}`);
      const wrap = $('recentBackups'); wrap.innerHTML = '';
      if (!data.backups.length) { wrap.textContent = 'Пока нет резервных копий.'; $('backupTotal').textContent = '0'; return; }
      data.backups.slice(0, 3).forEach((item) => {
        const line = document.createElement('div'); line.className = 'extension-item';
        const icon = document.createElement('div'); icon.className = 'extension-icon'; icon.textContent = '◷';
        const text = document.createElement('div'); text.style.minWidth = '0';
        const b = document.createElement('b'); b.textContent = item.filename;
        const small = document.createElement('small'); small.textContent = `${item.created_at} · ${formatBytes(item.size)}`;
        text.append(b, small); line.append(icon, text); wrap.append(line);
      });
    } catch (_) { /* The full backups screen shows the actionable error. */ }
  }

  async function createBackup() {
    const server = selectedServer(); if (!server) return;
    const btn = $('createBackup'); if (btn) { btn.disabled = true; btn.textContent = 'Создаём…'; }
    try {
      const result = await api('/api/backups', { method: 'POST', body: JSON.stringify({ server_id: server.id }) });
      toast(result.message || 'Резервная копия создана.'); await loadBackups(); await loadOverview();
    } catch (error) { toast(error.message, true); }
    finally { if (btn) { btn.disabled = false; btn.textContent = '＋ Создать копию'; } }
  }

  function applyTheme(theme) {
    document.documentElement.dataset.theme = theme;
    document.querySelectorAll('[data-theme-choice]').forEach((button) => button.classList.toggle('active', button.dataset.themeChoice === theme));
  }

  function applyAppearancePreview() {
    const root = document.documentElement;
    if ($('settingAccent')) root.style.setProperty('--accent', $('settingAccent').value);
    if ($('settingAccent2')) root.style.setProperty('--accent2', $('settingAccent2').value);
    if ($('settingBg')) root.style.setProperty('--bg', $('settingBg').value);
    if ($('settingPanel')) root.style.setProperty('--panel', $('settingPanel').value);
    if ($('settingRadius')) root.style.setProperty('--radius', `${$('settingRadius').value}px`);
  }

  async function loadSettings() {
    try {
      const data = await api('/api/settings'); const cfg = data.settings;
      $('settingAccent').value = cfg.accent; $('settingAccent2').value = cfg.accent2;
      $('settingBg').value = cfg.bg; $('settingPanel').value = cfg.panel;
      $('settingRadius').value = cfg.radius; $('backupInterval').value = cfg.backup_interval_hours;
      $('backupRetention').value = cfg.max_backups; $('notifyEmail').value = cfg.notify_email || '';
      $('smtpUser').value = cfg.smtp_user || ''; $('smtpHost').value = cfg.smtp_host || 'smtp.gmail.com';
      $('smtpPort').value = cfg.smtp_port || '465'; $('smtpPassword').value = '';
      $('backupEmailEnabled').checked = cfg.backup_email_enabled === '1';
      $('systemServersPath').textContent = cfg.servers_root; $('systemBackupsPath').textContent = cfg.backups_root;
      $('backupLocation').textContent = cfg.backups_root;
      applyTheme(cfg.theme || 'dark'); applyAppearancePreview();
    } catch (error) { toast(error.message, true); }
  }

  async function saveAppearance() {
    const payload = { accent: $('settingAccent').value, accent2: $('settingAccent2').value,
      bg: $('settingBg').value, panel: $('settingPanel').value, radius: $('settingRadius').value,
      theme: document.documentElement.dataset.theme || 'dark' };
    try { const result = await api('/api/settings', { method: 'PUT', body: JSON.stringify(payload) }); toast(result.message); }
    catch (error) { toast(error.message, true); }
  }

  async function saveBackupSettings() {
    const payload = { backup_interval_hours: $('backupInterval').value, max_backups: $('backupRetention').value,
      notify_email: $('notifyEmail').value.trim(), smtp_user: $('smtpUser').value.trim(),
      smtp_host: $('smtpHost').value.trim(), smtp_port: $('smtpPort').value,
      smtp_password: $('smtpPassword').value, backup_email_enabled: $('backupEmailEnabled').checked };
    try {
      const result = await api('/api/settings', { method: 'PUT', body: JSON.stringify(payload) });
      $('smtpPassword').value = ''; toast(result.message); return true;
    } catch (error) { toast(error.message, true); return false; }
  }

  async function changePassword() {
    const current = $('currentPassword').value, next = $('newPassword').value, confirmPassword = $('confirmPassword').value;
    if (next.length < 10) return toast('Новый пароль должен содержать не менее 10 символов.', true);
    if (next !== confirmPassword) return toast('Новые пароли не совпадают.', true);
    try {
      const result = await api('/api/account/password', { method: 'POST', body: JSON.stringify({ current, new: next }) });
      toast(result.message); $('currentPassword').value = ''; $('newPassword').value = ''; $('confirmPassword').value = '';
    } catch (error) { toast(error.message, true); }
  }

  function bindEvents() {
    document.querySelectorAll('.nav-link').forEach((button) => button.addEventListener('click', () => setPage(button.dataset.page)));
    document.querySelectorAll('[data-goto]').forEach((button) => button.addEventListener('click', () => setPage(button.dataset.goto)));
    $('menuToggle')?.addEventListener('click', () => $('sidebar').classList.add('open'));
    $('sidebarClose')?.addEventListener('click', () => $('sidebar').classList.remove('open'));
    $('activeServerSelect')?.addEventListener('change', (event) => { state.selectedId = event.target.value; loadOverview(); });
    $('refreshOverview')?.addEventListener('click', loadOverview);
    $('startServer')?.addEventListener('click', () => serverAction('start'));
    $('stopServer')?.addEventListener('click', () => serverAction('stop'));
    $('restartServer')?.addEventListener('click', restartServer);
    $('bannerStart')?.addEventListener('click', () => selectedServer()?.status?.running ? serverAction('stop') : serverAction('start'));
    $('saveServerConfig')?.addEventListener('click', saveServerConfig);
    $('serverJarUpload')?.addEventListener('change', (event) => uploadJar('server', event.target.files[0]));
    $('addServerBtn')?.addEventListener('click', () => $('newServerModal').classList.add('open'));
    $('closeNewServer')?.addEventListener('click', () => $('newServerModal').classList.remove('open'));
    $('cancelNewServer')?.addEventListener('click', () => $('newServerModal').classList.remove('open'));
    $('createNewServer')?.addEventListener('click', async () => {
      const name = $('newServerName').value.trim(); if (!name) return toast('Введи название сервера.', true);
      try { const result = await api('/api/servers', { method: 'POST', body: JSON.stringify({ name, software: $('newServerSoftware').value }) });
        state.selectedId = result.server.id; $('newServerName').value = ''; $('newServerModal').classList.remove('open'); toast('Профиль сервера создан.'); await loadOverview();
      } catch (error) { toast(error.message, true); }
    });
    $('consoleForm')?.addEventListener('submit', (event) => { event.preventDefault(); sendCommand($('consoleCommand').value); });
    $('clearConsole')?.addEventListener('click', () => { $('consoleOutput').innerHTML = '<div class="console-welcome">Экран очищен. История процесса не удалена.</div>'; });
    $('refreshPlayers')?.addEventListener('click', () => sendCommand('list'));
    $('playersListCommand')?.addEventListener('click', () => sendCommand('list'));
    document.querySelectorAll('[data-player-action]').forEach((button) => button.addEventListener('click', () => playerAction(button.dataset.playerAction)));
    $('reloadFiles')?.addEventListener('click', () => loadFiles(state.currentFilePath));
    $('closeEditor')?.addEventListener('click', () => $('editorModal').classList.remove('open'));
    $('cancelEditor')?.addEventListener('click', () => $('editorModal').classList.remove('open'));
    $('saveEditor')?.addEventListener('click', saveFile);
    $('pluginUpload')?.addEventListener('change', (event) => uploadJar('plugins', event.target.files[0]));
    $('modUpload')?.addEventListener('change', (event) => uploadJar('mods', event.target.files[0]));
    $('extensionDownload')?.addEventListener('click', downloadExtensionFromUrl);
    $('createBackup')?.addEventListener('click', createBackup);
    $('reloadBackups')?.addEventListener('click', loadBackups);
    document.querySelectorAll('[data-settings-tab]').forEach((button) => button.addEventListener('click', () => {
      document.querySelectorAll('[data-settings-tab]').forEach((el) => el.classList.toggle('active', el === button));
      document.querySelectorAll('.settings-pane').forEach((el) => el.classList.toggle('active', el.id === `settings-${button.dataset.settingsTab}`));
    }));
    document.querySelectorAll('[data-theme-choice]').forEach((button) => button.addEventListener('click', () => applyTheme(button.dataset.themeChoice)));
    ['settingAccent','settingAccent2','settingBg','settingPanel','settingRadius'].forEach((id) => $(id)?.addEventListener('input', applyAppearancePreview));
    $('saveAppearance')?.addEventListener('click', saveAppearance);
    $('resetAppearance')?.addEventListener('click', async () => {
      $('settingAccent').value = '#35c98b'; $('settingAccent2').value = '#1d8d72'; $('settingBg').value = '#10151d'; $('settingPanel').value = '#171f2a'; $('settingRadius').value = '18'; applyTheme('dark'); applyAppearancePreview(); await saveAppearance();
    });
    $('saveBackupSettings')?.addEventListener('click', saveBackupSettings);
    $('testEmail')?.addEventListener('click', async () => {
      const saved = await saveBackupSettings(); if (!saved) return;
      try { const result = await api('/api/settings/test-email', { method: 'POST', body: '{}' }); toast(result.message); }
      catch (error) { toast(error.message, true); }
    });
    $('changePassword')?.addEventListener('click', changePassword);
    $('editorModal')?.addEventListener('click', (event) => { if (event.target === $('editorModal')) $('editorModal').classList.remove('open'); });
    $('newServerModal')?.addEventListener('click', (event) => { if (event.target === $('newServerModal')) $('newServerModal').classList.remove('open'); });
  }

  function clock() {
    if ($('localClock')) $('localClock').textContent = new Intl.DateTimeFormat('ru-RU', { hour: '2-digit', minute: '2-digit' }).format(new Date());
  }

  async function init() {
    bindEvents(); clock(); setInterval(clock, 30000);
    await loadOverview();
    state.timer = setInterval(() => {
      if (document.visibilityState === 'visible') {
        loadOverview();
        if (document.querySelector('#view-console.active')) loadConsole();
      }
    }, 5000);
  }

  document.addEventListener('DOMContentLoaded', init);
})();
