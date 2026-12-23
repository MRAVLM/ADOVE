'use strict';

window.addEventListener('error', (event) => console.log('JSERR ' + event.message));
window.addEventListener('unhandledrejection', (event) =>
  console.log('JSREJ ' + (event.reason && event.reason.message ? event.reason.message : event.reason)));

const $ = (id) => document.getElementById(id);

const state = {
  folder: localStorage.getItem('adove.folder') || '',
  dlFolder: localStorage.getItem('adove.dlFolder') || '',
  baseFolder: localStorage.getItem('adove.baseFolder') || '',
  files: [],
  selected: null,
  jobId: null,
  model: localStorage.getItem('adove.model') || '',
  backend: localStorage.getItem('adove.backend') || 'keyless',
  busy: false
};

const logBox = $('logBox');
const dlLog = $('dlLog');
const settingsLog = $('settingsLog');

function log(line, target = logBox) {
  const row = document.createElement('div');
  const time = new Date().toLocaleTimeString('fa-IR');
  row.innerHTML = `<span class="time">[${time}]</span> ` + escapeHtml(line);
  target.appendChild(row);
  target.scrollTop = target.scrollHeight;
}

function escapeHtml(text) {
  return String(text).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

function formatSize(bytes) {
  if (bytes > 1024 * 1024 * 1024) return (bytes / (1024 * 1024 * 1024)).toFixed(1) + ' GB';
  return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
}

function toFa(number) {
  return String(number).replace(/[0-9]/g, (d) => '۰۱۲۳۴۵۶۷۸۹'[d]);
}

function setProgress(percent, text) {
  const value = Math.max(0, Math.min(100, Math.round(percent)));
  $('progressBar').style.width = value + '%';
  $('progressLabel').textContent = toFa(value) + '٪';
  if (text) $('statusLabel').textContent = text;
}

function setDlProgress(percent, text) {
  const value = Math.max(0, Math.min(100, Math.round(percent)));
  $('dlBar').style.width = value + '%';
  $('dlLabel').textContent = toFa(value) + '٪';
  if (text) $('dlStage').textContent = text;
}

// ---------------- فهرست فایل ----------------
async function refreshFiles() {
  if (!state.folder) return;
  state.files = await window.adove.listAudio(state.folder);
  $('folderLabel').textContent = state.folder || 'پوشه‌ای انتخاب نشده';

  const list = $('fileList');
  list.innerHTML = '';
  if (!state.files.length) {
    list.innerHTML = '<div class="empty">فایل صوتی در این پوشه نیست.</div>';
    return;
  }

  state.files.forEach((file) => {
    const row = document.createElement('div');
    row.className = 'file-row' + (state.selected === file.path ? ' selected' : '');
    const name = file.name.replace(/\.(mp3|wav|m4a|ogg|flv|mp4)$/i, '');
    row.innerHTML = `
      <div>
        <div class="file-name">${escapeHtml(name)}</div>
        <div class="file-meta">${formatSize(file.size)}</div>
      </div>
      <div class="badges">
        <span class="badge ${file.txt ? '' : 'off'}">متن</span>
        <span class="badge ${file.pdf ? '' : 'off'}">PDF</span>
      </div>`;
    row.addEventListener('click', () => {
      state.selected = file.path;
      paintPicked();
      refreshFiles();
    });
    list.appendChild(row);
  });
}

function pickedFile() {
  return state.files.find((f) => f.path === state.selected) || null;
}

function paintPicked() {
  const file = pickedFile();
  $('pickedName').textContent = file ? file.name : 'هیچ فایلی انتخاب نشده';
  const chips = $('pickedChips');
  chips.innerHTML = '';
  if (!file) {
    $('btnMake').disabled = $('btnTextOnly').disabled = $('btnRebuild').disabled = true;
    return;
  }
  $('btnMake').disabled = state.busy;
  $('btnTextOnly').disabled = state.busy;
  $('btnRebuild').disabled = state.busy || !file.segments;
  const items = [
    ['حجم', formatSize(file.size), true],
    ['متن', file.txt ? 'آماده' : 'نیست', file.txt],
    ['PDF', file.pdf ? 'آماده' : 'نیست', file.pdf]
  ];
  items.forEach(([label, value, ok]) => {
    const chip = document.createElement('span');
    chip.className = 'badge' + (ok ? '' : ' off');
    chip.textContent = `${label}: ${value}`;
    chips.appendChild(chip);
  });
}

// ---------------- کارها ----------------
function setBusy(value) {
  state.busy = value;
  paintPicked();
  $('btnCancel').disabled = !value;
}

function newJobId(prefix) {
  state.jobId = prefix + '-' + Date.now();
  return state.jobId;
}

async function startJob(mode) {
  const file = pickedFile();
  if (!file) return;

  const refine = $('refineToggle').checked;
  // بک‌اند وب دیپ‌سیک به مدل محلی نیاز ندارد؛ فقط حالت محلی مدل می‌خواهد.
  if (state.backend === 'ollama' && refine && !state.model) {
    log('برای بک‌اند محلی، اول اولما را در تب تنظیمات روشن کنید.');
    return;
  }

  const jobId = newJobId('job');
  logBox.innerHTML = '';
  setBusy(true);

  const course = $('courseInput').value.trim();
  const professor = $('profInput').value.trim();
  localStorage.setItem('adove.course', course);
  localStorage.setItem('adove.professor', professor);

  const baseFolder = state.baseFolder || state.dlFolder || state.folder;
  const courseFolder = course ? baseFolder.replace(/\$/, '') + String.fromCharCode(92) + course : state.folder;
  if (mode === 'rebuild') {
    setProgress(0, 'ساخت PDF از متن موجود…');
    log('ساخت جزوه از متن آماده.');
    await window.adove.rebuild({
      jobId, segments: file.path.replace(/\.[^.]+$/, '.segments.json'),
      out: courseFolder, title: file.name.replace(/\.[^.]+$/, ''),
      refine, model: state.model, course, professor, backend: state.backend
    });
  } else {
    setProgress(0, mode === 'text' ? 'شروع تبدیل به متن…' : 'شروع ساخت جزوه…');
    log(mode === 'text' ? 'تبدیل صدا به متن شروع شد.' : 'تبدیل و ساخت جزوه شروع شد.');
    if (refine) log('بعد از تبدیل، متن با مدل لوکال پالایش می‌شود.');
    await window.adove.transcribe({
      jobId, file: file.path, out: courseFolder, lang: $('langSelect').value,
      pdf: mode !== 'text', title: file.name.replace(/\.[^.]+$/, ''), course, professor,
      backend: state.backend, model: state.model
    });
  }

  setBusy(false);
  await refreshFiles();
}

async function startPipeline() {
  const url = $('dlUrl').value.trim();
  if (!url) {
    log('لینک جلسه را بگذارید.', dlLog);
    return;
  }

  const jobId = newJobId('dl');
  dlLog.innerHTML = '';
  $('dlAuto').disabled = true;
  $('dlStart').disabled = true;
  $('dlCancel').disabled = false;
  setDlProgress(0, 'شروع کار خودکار…');
  log('دانلود، تبدیل و ساخت جزوه شروع شد. این کار چند دقیقه طول می‌کشد.', dlLog);

  await window.adove.pipeline({
    jobId,
    url,
    base: state.baseFolder || state.dlFolder || undefined,
    title: $('dlTitle').value.trim() || undefined,
    cookie: $('dlCookie').value.trim() || undefined,
    course: $('courseInput').value.trim() || undefined,
    professor: $('profInput').value.trim() || undefined,
    model: state.model || undefined,
    backend: state.backend
  });

  $('dlAuto').disabled = false;
  $('dlStart').disabled = false;
  $('dlCancel').disabled = true;
}

async function startDownload() {
  const url = $('dlUrl').value.trim();
  if (!url) {
    log('لینک جلسه را بگذارید.', dlLog);
    return;
  }

  const jobId = newJobId('dl');
  dlLog.innerHTML = '';
  $('dlStart').disabled = true;
  $('dlCancel').disabled = false;
  setDlProgress(0, 'شروع دانلود…');
  log('دانلود شروع شد.', dlLog);

  await window.adove.download({
    jobId,
    url,
    out: state.dlFolder || undefined,
    title: $('dlTitle').value.trim() || undefined,
    cookie: $('dlCookie').value.trim() || undefined,
    clean: $('dlClean').checked
  });

  $('dlStart').disabled = false;
  $('dlCancel').disabled = true;
}

// ---------------- اولما ----------------
async function refreshOllama() {
  const status = await window.adove.ollamaStatus();
  $('ollamaState').textContent = status.online ? 'روشن' : 'خاموش';
  $('ollamaDot').classList.toggle('on', status.online);
  $('ollamaPill').textContent = status.online ? 'اولما: روشن' : 'اولما: خاموش';

  const select = $('modelSelect');
  select.innerHTML = '';
  if (!status.models.length) {
    select.innerHTML = '<option value="">مدلی در دسترس نیست</option>';
    return;
  }
  // مدل‌های امبدینگ برای پالایش متن مناسب نیستند؛ اول از همه مدل گفتگو بده
  // ترتیب ترجیح: qwen3.5 سپس qwen3 سپس qwen2.5 سپس بقیه
  const rank = (name) => {
    if (/bge|embed|minilm/i.test(name)) return 9;
    if (/^qwen3\.5/i.test(name)) return 0;
    if (/^qwen3/i.test(name)) return 1;
    if (/^qwen2\.5/i.test(name)) return 2;
    return 3;
  };
  const ordered = status.models.slice().sort((a, b) => rank(a) - rank(b));
  status.models = ordered;
  ordered.forEach((name) => {
    const option = document.createElement('option');
    option.value = name;
    option.textContent = name;
    option.selected = name === state.model;
    select.appendChild(option);
  });
  if (!state.model || !ordered.includes(state.model) || /bge|embed|minilm/i.test(state.model)) {
    state.model = ordered[0];
    select.value = state.model;
    localStorage.setItem('adove.model', state.model);
  }
  $('modelList').textContent = ordered.join('، ');
}

// ---------------- اتصال رویدادها ----------------
function wireEvents() {
  document.querySelectorAll('.tab').forEach((tab) => {
    tab.addEventListener('click', () => {
      document.querySelectorAll('.tab').forEach((t) => t.classList.remove('active'));
      document.querySelectorAll('.view').forEach((v) => v.classList.remove('active'));
      tab.classList.add('active');
      $('view-' + tab.dataset.tab).classList.add('active');
    });
  });

  $('pickFolder').addEventListener('click', async () => {
    const folder = await window.adove.pickFolder();
    if (!folder) return;
    state.folder = folder;
    localStorage.setItem('adove.folder', folder);
    await refreshFiles();
  });

  $('btnMake').addEventListener('click', () => startJob('notes'));
  $('btnTextOnly').addEventListener('click', () => startJob('text'));
  $('btnRebuild').addEventListener('click', () => startJob('rebuild'));

  $('btnCancel').addEventListener('click', async () => {
    if (!state.jobId) return;
    await window.adove.cancel(state.jobId);
    log('درخواست توقف فرستاده شد.');
    setBusy(false);
  });

  $('dlAuto').addEventListener('click', startPipeline);
  $('dlStart').addEventListener('click', startDownload);
  $('dlCancel').addEventListener('click', async () => {
    if (!state.jobId) return;
    await window.adove.cancel(state.jobId);
    log('درخواست توقف دانلود فرستاده شد.', dlLog);
  });
  $('dlPick').addEventListener('click', async () => {
    const folder = await window.adove.pickFolder();
    if (!folder) return;
    state.dlFolder = folder;
    localStorage.setItem('adove.dlFolder', folder);
    $('dlFolder').textContent = folder;
  });

  $('btnOllamaStart').addEventListener('click', async () => {
    log('در حال روشن کردن اولما…', settingsLog);
    const status = await window.adove.ollamaStart();
    log(status.online ? `اولما روشن است (پورت ${status.port || 11500}).` : 'اولما روشن نشد.', settingsLog);
    await refreshOllama();
  });

  $('modelSelect').addEventListener('change', (event) => {
    state.model = event.target.value;
    localStorage.setItem('adove.model', state.model);
  });

  $('backendSelect').value = state.backend;
  $('backendSelect').addEventListener('change', (event) => {
    state.backend = event.target.value;
    localStorage.setItem('adove.backend', state.backend);
  });

  $('btnOpenBase').addEventListener('click', async () => {
    const info = await window.adove.info();
    await window.adove.openPath(info.base);
  });

  window.adove.onLog(({ jobId, line }) => {
    if (jobId === 'ollama') log(line, settingsLog);
    else if (String(jobId).startsWith('dl')) log(line, dlLog);
    else log(line, logBox);
  });

  window.adove.onProgress(({ jobId, percent }) => {
    if (String(jobId).startsWith('dl')) setDlProgress(percent, 'در حال دانلود و تبدیل…');
    else setProgress(percent);
  });

  window.adove.onResult(({ jobId, data }) => {
    if (String(jobId).startsWith('dl')) {
      if (data.pdf) log('جزوه ساخته شد: ' + data.pdf, dlLog);
      if (data.folder) log('پوشه خروجی: ' + data.folder, dlLog);
      if (data.audio) log('صدا آماده شد: ' + data.audio, dlLog);
      setDlProgress(100, 'پایان کار');
      return;
    }
    if (data && data.pdf) log('جزوه ساخته شد: ' + data.pdf);
    else if (data && data.txt) log('متن ساخته شد: ' + data.txt);
    if (data && data.course) log(`درس: ${data.course} — استاد: ${data.professor || 'نامشخص'}`);
  });

  // میان‌بر صفحه‌کلید: Ctrl+1 جزوه، Ctrl+2 دانلودر، Ctrl+3 تنظیمات
  document.addEventListener('keydown', (event) => {
    if (!event.ctrlKey || event.altKey) return;
    const target = { '1': 'notes', '2': 'download', '3': 'settings' }[event.key];
    if (!target) return;
    event.preventDefault();
    const tab = document.querySelector(`.tab[data-tab="${target}"]`);
    if (tab) tab.click();
  });

  window.adove.onDone(({ jobId, code }) => {
    if (String(jobId).startsWith('dl')) {
      setDlProgress(code === 0 ? 100 : 0, code === 0 ? 'دانلود تمام شد' : 'دانلود با خطا تمام شد');
      $('dlStart').disabled = false;
      return;
    }
    setProgress(code === 0 ? 100 : 0, code === 0 ? 'پایان کار' : 'با خطا تمام شد');
    setBusy(false);
  });
}

(async function init() {
  wireEvents();
  paintPicked();
  $('btnCancel').disabled = true;
  $('dlCancel').disabled = true;

  $('courseInput').value = localStorage.getItem('adove.course') || '';
  $('profInput').value = localStorage.getItem('adove.professor') || '';

  const info = await window.adove.info();
  $('engineState').textContent = info.hasModel ? 'آماده — Whisper large-v3' : 'مدل پیدا نشد';
  $('basePath').textContent = info.base;
  $('dlFolder').textContent = state.dlFolder || 'پوشه پیش‌فرض: Downloads';
  if (state.baseFolder) $('folderLabel').textContent = state.baseFolder + ' (پوشه پایه درس‌ها)' + (state.folder ? '' : '');
  if (state.folder) $('folderLabel').textContent = state.folder;

  await Promise.all([refreshOllama(), refreshFiles()]);
})();
