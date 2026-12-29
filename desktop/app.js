'use strict';

window.addEventListener('error', (event) => console.log('JSERR ' + event.message));
window.addEventListener('unhandledrejection', (event) =>
  console.log('JSREJ ' + (event.reason && event.reason.message ? event.reason.message : event.reason)));

const $ = (id) => document.getElementById(id);

const state = {
  folder: localStorage.getItem('adove.folder') || '',
  outFolder: localStorage.getItem('adove.outFolder') || '',
  dlFolder: localStorage.getItem('adove.dlFolder') || '',
  baseFolder: localStorage.getItem('adove.baseFolder') || '',
  files: [],
  selected: null,
  jobId: null,
  model: localStorage.getItem('adove.model') || '',
  backend: localStorage.getItem('adove.backend') || 'keyless',
  engine: localStorage.getItem('adove.engine') || 'auto',
  engineInfo: null,
  engineJob: null,
  appInfo: null,
  busy: false,
  dlPkgFolder: '',
  dlFiles: []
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
  if (bytes > 1024 * 1024) return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
  return Math.max(1, Math.round(bytes / 1024)) + ' KB';
}

function faTime(number) {
  return String(number).replace(/[0-9]/g, (d) => '۰۱۲۳۴۵۶۷۸۹'[d]);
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
  paintOutFolder();
  if (!state.folder) {
    $('folderLabel').textContent = 'پوشه‌ای انتخاب نشده';
    return;
  }
  state.files = await window.adove.listAudio(state.folder);
  $('folderLabel').textContent = state.folder;

  const list = $('fileList');
  list.innerHTML = '';
  if (!state.files.length) {
    list.innerHTML = '<div class="empty">فایل صوتی در این پوشه نیست.</div>';
    return;
  }

  state.files.forEach((file) => {
    const row = document.createElement('div');
    row.className = 'file-row' + (state.selected === file.path ? ' selected' : '');
    const name = file.name.replace(/\.(mp3|wav|m4a|ogg|flac|flv|mp4)$/i, '');
    row.innerHTML = `
      <div>
        <div class="file-name">${escapeHtml(name)}</div>
        <div class="file-meta">${formatSize(file.size)}</div>
      </div>
      <div class="badges">
        <span class="badge ${file.txt ? '' : 'off'}">متن</span>
        <span class="badge ${file.pdf ? '' : 'off'}">HTML/PDF</span>
      </div>`;
    row.addEventListener('click', () => {
      state.selected = file.path;
      paintPicked();
      refreshFiles();
    });
    list.appendChild(row);
  });
  paintPicked();
}

function pickedFile() {
  return state.files.find((f) => f.path === state.selected) || null;
}

function paintOutFolder() {
  const label = $('outLabel');
  if (!label) return;
  if (state.outFolder) label.textContent = state.outFolder;
  else if (state.folder) label.textContent = state.folder + ' (همان پوشه جلسه)';
  else label.textContent = 'پوشه‌ای انتخاب نشده';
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
    ['HTML/PDF', file.pdf ? 'آماده' : 'نیست', file.pdf]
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

  const outFolder = (state.outFolder || state.folder || '').replace(/[\\/]+$/, '');
  if (!outFolder) {
    log('پوشه ذخیره خروجی را انتخاب کنید.');
    return;
  }

  const jobId = newJobId('job');
  logBox.innerHTML = '';
  setBusy(true);

  const course = $('courseInput').value.trim();
  const professor = $('profInput').value.trim();
  localStorage.setItem('adove.course', course);
  localStorage.setItem('adove.professor', professor);

  log('پوشه خروجی: ' + outFolder);
  if (mode === 'rebuild') {
    setProgress(0, 'ساخت جزوه از متن موجود…');
    log('ساخت جزوه از متن آماده.');
    await window.adove.rebuild({
      jobId, segments: file.path.replace(/\.[^.]+$/, '.segments.json'),
      out: outFolder, title: file.name.replace(/\.[^.]+$/, ''),
      refine, model: state.model, course, professor, backend: state.backend
    });
  } else {
    setProgress(0, mode === 'text' ? 'شروع تبدیل به متن…' : 'شروع ساخت جزوه…');
    log(mode === 'text' ? 'تبدیل صدا به متن شروع شد.' : 'تبدیل و ساخت جزوه شروع شد.');
    await window.adove.transcribe({
      jobId, file: file.path, out: outFolder, lang: $('langSelect').value,
      pdf: mode !== 'text', title: file.name.replace(/\.[^.]+$/, ''), course, professor,
      backend: state.backend, model: state.model, engine: state.engine
    });
  }

  setBusy(false);
  await refreshFiles();
}

// ---------------- دانلودر ----------------
function dlOptions() {
  return {
    audio: $('dlOptAudio').checked,
    files: $('dlOptFiles').checked,
    zip: $('dlOptZip').checked,
    notes: $('dlOptNotes').checked
  };
}

function setDlButtons(disabled) {
  $('dlAuto').disabled = disabled;
  $('dlStart').disabled = disabled;
  $('dlCancel').disabled = !disabled;
}

function resetDlFiles() {
  state.dlPkgFolder = '';
  state.dlFiles = [];
  $('dlFilesBox').hidden = true;
  $('dlFiles').innerHTML = '';
  $('dlAllFiles').checked = false;
}

function renderDlFiles(folder, files) {
  state.dlPkgFolder = folder || '';
  state.dlFiles = files || [];
  const box = $('dlFiles');
  box.innerHTML = '';
  $('dlAllFiles').checked = false;
  const kindLabel = { slide: 'اسلاید', doc: 'سند', chat: 'چت', audio: 'صدا', other: 'فایل' };
  files.forEach((file) => {
    const row = document.createElement('label');
    row.className = 'file-item';
    row.innerHTML = `
      <input type="checkbox" value="${escapeHtml(file.rel)}" />
      <span class="file-item-name">${escapeHtml(file.rel)}</span>
      <span class="file-item-meta">${kindLabel[file.kind] || 'فایل'} · ${formatSize(file.size)}</span>`;
    box.appendChild(row);
  });
  $('dlFilesBox').hidden = !files.length;
}

async function startPipeline() {
  const url = $('dlUrl').value.trim();
  if (!url) {
    log('لینک جلسه را بگذارید.', dlLog);
    return;
  }
  const opts = dlOptions();
  if (!opts.notes) {
    log('برای ساخت خودکار جزوه، گزینه «جزوه HTML و PDF» را تیک بزنید یا از دکمه دانلود استفاده کنید.', dlLog);
    return;
  }

  const jobId = newJobId('dl');
  dlLog.innerHTML = '';
  resetDlFiles();
  setDlButtons(true);
  setDlProgress(0, 'شروع کار خودکار…');
  log('دانلود، تبدیل و ساخت جزوه شروع شد. این کار چند دقیقه طول می‌کشد.', dlLog);

  const outputs = ['notes'];
  if (opts.audio) outputs.push('mp3');
  if (opts.files) outputs.push('files');
  if (opts.zip) outputs.push('zip');

  await window.adove.pipeline({
    jobId,
    url,
    base: state.dlFolder || state.outFolder || undefined,
    title: $('dlTitle').value.trim() || undefined,
    cookie: $('dlCookie').value.trim() || undefined,
    course: $('courseInput').value.trim() || undefined,
    professor: $('profInput').value.trim() || undefined,
    model: state.model || undefined,
    backend: state.backend,
    engine: state.engine,
    outputs: outputs.join(',')
  });

  setDlButtons(false);
}

async function startDownload() {
  const url = $('dlUrl').value.trim();
  if (!url) {
    log('لینک جلسه را بگذارید.', dlLog);
    return;
  }
  const opts = dlOptions();
  if (!opts.audio && !opts.files && !opts.zip) {
    log('حداقل یک خروجی (MP3، فایل‌ها یا ZIP) انتخاب کنید.', dlLog);
    return;
  }

  const jobId = newJobId('dl');
  dlLog.innerHTML = '';
  resetDlFiles();
  setDlButtons(true);
  setDlProgress(0, 'شروع دانلود…');
  log('دانلود شروع شد.', dlLog);

  await window.adove.download({
    jobId,
    url,
    out: state.dlFolder || state.outFolder || undefined,
    title: $('dlTitle').value.trim() || undefined,
    cookie: $('dlCookie').value.trim() || undefined,
    noAudio: !opts.audio,
    noFiles: !opts.files,
    noZip: !opts.zip
  });

  setDlButtons(false);
}

async function exportDlFiles() {
  if (!state.dlPkgFolder) {
    log('اول بسته جلسه را دانلود کنید.', dlLog);
    return;
  }
  const chosen = Array.from($('dlFiles').querySelectorAll('input:checked')).map((box) => box.value);
  if (!chosen.length) {
    log('هیچ فایلی انتخاب نشده.', dlLog);
    return;
  }
  const result = await window.adove.exportFiles({
    folder: state.dlPkgFolder,
    files: chosen,
    dest: state.dlFolder || state.outFolder || undefined
  });
  log(`فایل‌های انتخاب‌شده ذخیره شد: ${result.count} فایل در ${result.dest}`, dlLog);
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

// ---------------- موتور تبدیل صدا به متن ----------------
async function refreshEngine() {
  const info = (await window.adove.engineStatus()) || {};
  state.engineInfo = info;
  const whisper = !!(state.appInfo && state.appInfo.hasModel);
  $('engineState').textContent = whisper ? 'Whisper large-v3: آماده' : 'Whisper large-v3: نصب نیست';

  const tinyReady = !!(info.installed && info.ready && info.ready_auto && info.ready_en);
  let tinyText;
  if (!info.installed) {
    tinyText = 'TinyASR: نصب نیست — با یک کلیک نصب می‌شود';
  } else if (tinyReady) {
    tinyText = 'TinyASR: آماده (فارسی و انگلیسی)' + (info.version ? ' — ' + info.version : '');
  } else {
    tinyText = 'TinyASR: بسته نصب است ولی مدل‌ها کامل نیستند';
  }
  $('tinyState').textContent = tinyText;

  const needBox = state.engine !== 'whisper' && !tinyReady;
  $('tinyBox').hidden = !needBox;
  if (needBox) {
    $('tinyBoxText').textContent = info.installed
      ? 'مدل‌های TinyASR (فارسی و انگلیسی) کامل نیستند. با یک کلیک از اینترنت دانلود می‌شوند (حدود ۸۰ مگابایت).'
      : 'موتور TinyASR نصب نیست. با یک کلیک نصب و مدل‌های فارسی و انگلیسی دانلود می‌شوند (حدود ۸۰ مگابایت).';
    $('tinyBoxProg').hidden = true;
  }
  if (!state.engineJob) {
    $('btnTinyInstall').disabled = tinyReady;
    $('tinyInstallMini').disabled = tinyReady;
  }
  $('btnTinyInstall').textContent = tinyReady ? 'TinyASR نصب است' : 'دانلود موتور TinyASR';
}

async function installTiny() {
  if (state.engineJob) return;
  const jobId = 'engine-' + Date.now();
  state.engineJob = jobId;
  $('btnTinyInstall').disabled = true;
  $('tinyInstallMini').disabled = true;
  $('tinyBox').hidden = false;
  $('tinyBoxProg').hidden = false;
  $('tinyBoxBar').style.width = '2%';
  $('tinyBoxText').textContent = 'در حال دانلود و نصب موتور TinyASR (فارسی و انگلیسی)…';
  log('شروع نصب موتور TinyASR (بسته aioasr و مدل‌های فارسی و انگلیسی)…', settingsLog);
  await window.adove.engineInstall({ jobId });
  state.engineJob = null;
  await refreshEngine();
  log('وضعیت موتور TinyASR به‌روز شد.', settingsLog);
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

  $('pickFile').addEventListener('click', async () => {
    const file = await window.adove.pickFile();
    if (!file) return;
    const dir = file.replace(/[\\/][^\\/]+$/, '');
    if (dir && dir !== state.folder) {
      state.folder = dir;
      localStorage.setItem('adove.folder', dir);
    }
    state.selected = file;
    await refreshFiles();
    state.selected = file;
    paintPicked();
  });

  $('pickOut').addEventListener('click', async () => {
    const folder = await window.adove.pickFolder();
    if (!folder) return;
    state.outFolder = folder;
    localStorage.setItem('adove.outFolder', folder);
    paintOutFolder();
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

  $('dlAllFiles').addEventListener('change', (event) => {
    $('dlFiles').querySelectorAll('input[type="checkbox"]').forEach((box) => {
      box.checked = event.target.checked;
    });
  });
  $('dlExport').addEventListener('click', exportDlFiles);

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

  $('engineSelect').value = state.engine;
  $('engineSelect').addEventListener('change', async (event) => {
    state.engine = event.target.value;
    localStorage.setItem('adove.engine', state.engine);
    await refreshEngine();
  });
  $('btnTinyInstall').addEventListener('click', installTiny);
  $('tinyInstallMini').addEventListener('click', installTiny);

  $('btnOpenBase').addEventListener('click', async () => {
    const info = await window.adove.info();
    await window.adove.openPath(info.base);
  });

  window.adove.onLog(({ jobId, line }) => {
    if (jobId === 'ollama' || String(jobId).startsWith('engine')) log(line, settingsLog);
    else if (String(jobId).startsWith('dl')) log(line, dlLog);
    else log(line, logBox);
  });

  window.adove.onProgress(({ jobId, percent }) => {
    if (String(jobId).startsWith('engine')) {
      $('tinyBoxProg').hidden = false;
      $('tinyBoxBar').style.width = Math.max(0, Math.min(100, Math.round(percent))) + '%';
      return;
    }
    if (String(jobId).startsWith('dl')) setDlProgress(percent, 'در حال دانلود و تبدیل…');
    else setProgress(percent);
  });

  window.adove.onResult(({ jobId, data }) => {
    if (String(jobId).startsWith('dl')) {
      if (data.pdf) log('جزوه ساخته شد: ' + data.pdf, dlLog);
      if (data.html && !data.pdf) log('HTML ساخته شد: ' + data.html, dlLog);
      if (data.audio) log('صدا آماده شد: ' + data.audio, dlLog);
      if (data.zip) log('بسته ZIP: ' + data.zip, dlLog);
      if (Array.isArray(data.files) && data.files.length && data.folder && data.folder !== data.out) {
        renderDlFiles(data.folder, data.files);
        log('فایل‌های بسته: ' + data.files.length + ' مورد. می‌توانید در فهرست پایین انتخاب کنید.', dlLog);
      }
      if (data.folder) log('پوشه خروجی: ' + data.folder, dlLog);
      setDlProgress(100, 'پایان کار');
      return;
    }
    if (data && data.pdf) log('جزوه ساخته شد: ' + data.pdf);
    else if (data && data.html) log('HTML ساخته شد: ' + data.html);
    if (data && data.txt) log('متن ساخته شد: ' + data.txt);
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
    if (String(jobId).startsWith('engine')) {
      if (code !== 0) log('نصب TinyASR با خطا تمام شد.', settingsLog);
      return;
    }
    if (String(jobId).startsWith('dl')) {
      setDlProgress(code === 0 ? 100 : 0, code === 0 ? 'دانلود تمام شد' : 'دانلود با خطا تمام شد');
      setDlButtons(false);
      return;
    }
    setProgress(code === 0 ? 100 : 0, code === 0 ? 'پایان کار' : 'با خطا تمام شد');
    setBusy(false);
  });
}

(async function init() {
  wireEvents();
  paintPicked();
  paintOutFolder();
  $('btnCancel').disabled = true;
  $('dlCancel').disabled = true;

  $('courseInput').value = localStorage.getItem('adove.course') || '';
  $('profInput').value = localStorage.getItem('adove.professor') || '';

  const info = await window.adove.info();
  state.appInfo = info;
  $('basePath').textContent = info.base;
  $('dlFolder').textContent = state.dlFolder || 'پوشه خروجی: Downloads';
  $('folderLabel').textContent = state.folder || 'پوشه‌ای انتخاب نشده';

  await Promise.all([refreshOllama(), refreshFiles(), refreshEngine()]);
})();
