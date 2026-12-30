'use strict';

const { app, BrowserWindow, ipcMain, dialog, shell } = require('electron');
const path = require('path');
const fs = require('fs');
const { spawn } = require('child_process');

// ---------- مسیر پروژه ----------
function resolveBase() {
  const candidates = [
    path.resolve(__dirname, '..'),
    path.resolve(__dirname, '..', '..'),
    path.resolve(__dirname, '..', '..', '..'),
    process.resourcesPath || '',
    path.join(process.resourcesPath || '', '..'),
    process.cwd()
  ].filter(Boolean);
  const configFile = path.join(__dirname, 'adove.config.json');
  try {
    if (fs.existsSync(configFile)) {
      const cfg = JSON.parse(fs.readFileSync(configFile, 'utf8'));
      if (cfg.base) candidates.unshift(cfg.base);
    }
  } catch { /* ignore */ }

  for (const base of candidates) {
    if (fs.existsSync(path.join(base, 'adove_cli', 'app_job.py')) ||
        fs.existsSync(path.join(base, 'tools', 'adove_transcribe.py'))) return base;
  }
  return candidates[0];
}

const BASE = resolveBase();
const PY = process.env.ADOVE_PYTHON || 'python';
const OLLAMA_PORT = 11500;
const OLLAMA_BASE = `http://127.0.0.1:${OLLAMA_PORT}`;
let win = null;
let ollamaProc = null;
const running = new Map();

function send(channel, payload) {
  if (win && !win.isDestroyed()) win.webContents.send(channel, payload);
}

function createWindow() {
  win = new BrowserWindow({
    width: 1280,
    height: 880,
    minWidth: 1020,
    minHeight: 700,
    backgroundColor: '#08101e',
    title: 'ADOVE',
    autoHideMenuBar: true,
    icon: path.join(__dirname, 'logo.ico'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false
    }
  });
  win.setMenuBarVisibility(false);

  win.webContents.on('console-message', (event, level, message) => {
    const text = typeof message === 'string' ? message : event && event.message;
    console.log('[renderer]', text);
  });
  win.webContents.on('preload-error', (_event, file, error) => {
    console.log('[preload-error]', file, error && error.message);
  });
  win.webContents.on('render-process-gone', (_event, details) => {
    console.log('[renderer-gone]', JSON.stringify(details));
  });

  win.loadFile(path.join(__dirname, 'index.html'));
}

app.setAppUserModelId('com.mravlm.adove');

app.whenReady().then(() => {
  createWindow();
  if (process.argv.includes('--smoke')) {
    setTimeout(async () => {
      try {
        const diag = await win.webContents.executeJavaScript(
          `JSON.stringify({kids: document.body.children.length, text: document.body.innerText.length,` +
          ` head: document.body.innerText.slice(0, 60)})`);
        console.log('DIAG ' + diag);

        const tabArg = process.argv.find((arg) => arg.startsWith('--tab='));
        if (tabArg) {
          const tab = tabArg.substring(6);
          await win.webContents.executeJavaScript(
            `(function(){var t=document.querySelector('.tab[data-tab="${tab}"]');if(t)t.click();})()`);
        }

        // تست ظاهری: کلیک روی یک دکمه و صبر تا پایان کار (مثلاً نصب TinyASR)
        const clickArg = process.argv.find((arg) => arg.startsWith('--click='));
        if (clickArg) {
          const selector = clickArg.substring(8);
          await win.webContents.executeJavaScript(
            `(function(){var el=document.getElementById(${JSON.stringify(selector)})||document.querySelector(${JSON.stringify(selector)});if(el&&!el.disabled)el.click();})()`);
          const waitArg = process.argv.find((arg) => arg.startsWith('--wait='));
          const waitMs = waitArg ? Number(waitArg.substring(7)) || 0 : 0;
          if (waitMs > 0) await new Promise((resolve) => setTimeout(resolve, waitMs));
        }

        win.show();
        win.focus();
        win.webContents.setBackgroundThrottling(false);
        await new Promise((resolve) => setTimeout(resolve, 1200));
        const image = await win.webContents.capturePage();
        const target = process.argv.find((arg) => arg.startsWith('--shot='));
        const file = target ? target.substring(7) : path.join(app.getPath('temp'), 'adove-ui.png');
        fs.writeFileSync(file, image.toPNG());
        console.log('SMOKE OK base=' + BASE + ' shot=' + file);
      } catch (error) {
        console.log('SMOKE SHOT FAIL ' + error.message);
      }
      app.exit(0);
    }, 4500);
  }
});

app.on('window-all-closed', () => {
  running.forEach((proc) => { try { proc.kill(); } catch { /* ignore */ } });
  app.quit();
});

// ---------- پوشه و فایل ----------
ipcMain.handle('app:info', () => ({
  base: BASE,
  hasModel: fs.existsSync(path.join(BASE, 'faster-whisper-large-v3', 'model.bin')),
  cpu: require('os').cpus().length
}));

ipcMain.handle('app:pick-folder', async () => {
  const result = await dialog.showOpenDialog(win, { properties: ['openDirectory'] });
  return result.canceled ? null : result.filePaths[0];
});

ipcMain.handle('app:pick-file', async () => {
  const result = await dialog.showOpenDialog(win, {
    properties: ['openFile'],
    filters: [{ name: 'فایل صوتی', extensions: ['mp3', 'wav', 'm4a', 'ogg', 'flac', 'mp4', 'flv'] }]
  });
  return result.canceled ? null : result.filePaths[0];
});

function listFiles(folder) {
  const files = fs.readdirSync(folder)
    .filter((name) => /\.(mp3|wav|m4a|ogg|flac|flv|mp4)$/i.test(name) && !/\.Audio\.mp3$/i.test(name))
    .map((name) => {
      const full = path.join(folder, name);
      const stem = name.replace(/\.[^.]+$/, '');
      return {
        name,
        path: full,
        size: fs.statSync(full).size,
        txt: fs.existsSync(path.join(folder, stem + '.txt')),
        pdf: fs.existsSync(path.join(folder, stem + '.pdf')),
        segments: fs.existsSync(path.join(folder, stem + '.segments.json'))
      };
    });
  return files;
}

ipcMain.handle('app:list-audio', async (_event, folder) => {
  try {
    return listFiles(folder);
  } catch (error) {
    return [];
  }
});

ipcMain.handle('app:open-path', async (_event, target) => {
  if (!target) return false;
  if (fs.existsSync(target)) {
    shell.openPath(target);
    return true;
  }
  return false;
});

ipcMain.handle('app:open-folder-of', async (_event, file) => {
  shell.showItemInFolder(file);
  return true;
});

// ---------- اجرای پایتون ----------
function runPython(script, args, jobId, extraEnv) {
  return new Promise((resolve) => {
    const env = Object.assign({}, process.env, {
      PYTHONIOENCODING: 'utf-8',
      PYTHONUTF8: '1',
      PYTHONUNBUFFERED: '1'
    }, extraEnv || {});
    const proc = spawn(PY, ['-u', script, ...args], { cwd: BASE, windowsHide: true, env });
    running.set(jobId, proc);

    const handle = (chunk) => {
      chunk.toString('utf8').split(/\r?\n/).forEach((line) => {
        const text = line.trim();
        if (!text) return;
        const progress = text.match(/^PROGRESS\s+(\d+)$/);
        if (progress) {
          send('job:progress', { jobId, percent: Number(progress[1]) });
          return;
        }
        const result = text.match(/^RESULT\s+(.+)$/);
        if (result) {
          try { send('job:result', { jobId, data: JSON.parse(result[1]) }); } catch { /* ignore */ }
          return;
        }
        send('job:log', { jobId, line: text });
      });
    };

    proc.stdout.on('data', handle);
    proc.stderr.on('data', handle);
    proc.on('error', (error) => {
      send('job:log', { jobId, line: 'خطا: ' + error.message });
      running.delete(jobId);
      resolve({ ok: false });
    });
    proc.on('close', (code) => {
      running.delete(jobId);
      send('job:done', { jobId, code });
      resolve({ ok: code === 0 });
    });
  });
}

// خط لوله جدید: adove_cli/app_job.py (بک‌اند وب دیپ‌سیک یا مدل محلی)
ipcMain.handle('job:transcribe', async (_event, options) => {
  const script = path.join(BASE, 'adove_cli', 'app_job.py');
  const args = ['notes', '--audio', options.file, '--out', options.out || path.dirname(options.file),
    '--lang', options.lang || 'fa', '--backend', options.backend || 'keyless'];
  if (options.title) args.push('--title', options.title);
  if (options.course) args.push('--course', options.course);
  if (options.professor) args.push('--professor', options.professor);
  if (options.model) args.push('--model', options.model);
  if (options.engine) args.push('--engine', options.engine);
  if (!options.pdf) args.push('--text-only');
  return runPython(script, args, options.jobId, { ADOVE_THREADS: String(options.threads || 0) });
});

ipcMain.handle('job:rebuild', async (_event, options) => {
  const script = path.join(BASE, 'adove_cli', 'app_job.py');
  const args = ['notes', '--segments', options.segments,
    '--out', options.out || path.dirname(options.segments),
    '--backend', options.backend || 'keyless'];
  if (options.title) args.push('--title', options.title);
  if (options.course) args.push('--course', options.course);
  if (options.professor) args.push('--professor', options.professor);
  if (options.model) args.push('--model', options.model);
  return runPython(script, args, options.jobId);
});

// ---------- دانلودر ----------
ipcMain.handle('pipe:start', async (_event, options) => {
  const script = path.join(BASE, 'adove_cli', 'app_job.py');
  const args = ['pipeline', '--url', options.url, '--backend', options.backend || 'keyless'];
  args.push('--out', options.base || app.getPath('downloads'));
  if (options.title) args.push('--title', options.title);
  if (options.cookie) args.push('--cookie', options.cookie);
  if (options.course) args.push('--course', options.course);
  if (options.professor) args.push('--professor', options.professor);
  if (options.model) args.push('--model', options.model);
  if (options.engine) args.push('--engine', options.engine);
  if (options.outputs) args.push('--outputs', options.outputs);
  return runPython(script, args, options.jobId);
});

ipcMain.handle('dl:start', async (_event, options) => {
  const script = path.join(BASE, 'tools', 'adove_download.py');
  const args = ['--url', options.url, '--out', options.out || app.getPath('downloads')];
  if (options.title) args.push('--title', options.title);
  if (options.cookie) args.push('--cookie', options.cookie);
  if (options.noAudio) args.push('--no-audio');
  if (options.noFiles) args.push('--no-files');
  if (options.noZip) args.push('--no-zip');
  if (options.clean) args.push('--clean');
  return runPython(script, args, options.jobId);
});

ipcMain.handle('dl:export', async (_event, options) => {
  const folder = path.resolve(String(options.folder || ''));
  const dest = path.resolve(String(options.dest || app.getPath('downloads')));
  const files = Array.isArray(options.files) ? options.files : [];
  fs.mkdirSync(dest, { recursive: true });
  let count = 0;
  for (const rel of files) {
    const source = path.resolve(folder, String(rel));
    if (source !== folder && !source.startsWith(folder + path.sep)) continue;
    if (!fs.existsSync(source) || !fs.statSync(source).isFile()) continue;
    const target = path.join(dest, path.relative(folder, source));
    fs.mkdirSync(path.dirname(target), { recursive: true });
    fs.copyFileSync(source, target);
    count += 1;
  }
  return { count, dest };
});

// ---------- موتور TinyASR (تبدیل صدا به متن) ----------
function engineScript() {
  return path.join(BASE, 'adove_cli', 'tinyasr_setup.py');
}

function engineStatus() {
  return new Promise((resolve) => {
    const env = Object.assign({}, process.env, {
      PYTHONIOENCODING: 'utf-8', PYTHONUTF8: '1'
    });
    let proc;
    try {
      proc = spawn(PY, ['-u', engineScript(), 'status'], { cwd: BASE, windowsHide: true, env });
    } catch (error) {
      resolve({ installed: false, error: String(error) });
      return;
    }
    let out = '';
    let done = false;
    const finish = (value) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      resolve(value);
    };
    const timer = setTimeout(() => {
      try { proc.kill(); } catch { /* ignore */ }
      finish({ installed: false, error: 'timeout' });
    }, 20000);
    proc.stdout.on('data', (chunk) => { out += chunk.toString('utf8'); });
    proc.stderr.on('data', (chunk) => { out += chunk.toString('utf8'); });
    proc.on('error', (error) => finish({ installed: false, error: error.message }));
    proc.on('close', () => {
      const lines = out.split(/\r?\n/).reverse();
      const line = lines.find((row) => row.startsWith('STATUS '));
      if (!line) {
        finish({ installed: false, error: out.trim().slice(-200) });
        return;
      }
      try {
        finish(JSON.parse(line.substring(7)));
      } catch (error) {
        finish({ installed: false, error: error.message });
      }
    });
  });
}

ipcMain.handle('engine:status', async () => engineStatus());

ipcMain.handle('engine:install', async (_event, options) => {
  const jobId = (options && options.jobId) || 'engine';
  return runPython(engineScript(), ['install'], jobId);
});

ipcMain.handle('job:cancel', async (_event, jobId) => {
  const proc = running.get(jobId);
  if (!proc) return false;
  try { proc.kill(); } catch { /* ignore */ }
  running.delete(jobId);
  return true;
});

// ---------- اولما ----------
async function tags(base) {
  try {
    const response = await fetch(base + '/api/tags', { signal: AbortSignal.timeout(2500) });
    if (!response.ok) return [];
    const data = await response.json();
    return (data.models || []).map((m) => m.name);
  } catch {
    return [];
  }
}

async function ollamaModels() {
  const primary = await tags(OLLAMA_BASE);
  if (primary.length) return { online: true, models: primary, base: OLLAMA_BASE, port: OLLAMA_PORT };
  const fallback = await tags('http://127.0.0.1:11434');
  if (fallback.length) return { online: true, models: fallback, base: 'http://127.0.0.1:11434', port: 11434 };
  return { online: false, models: [], base: OLLAMA_BASE, port: OLLAMA_PORT };
}

ipcMain.handle('ollama:status', ollamaModels);

ipcMain.handle('ollama:start', async () => {
  const current = await ollamaModels();
  if (current.online) return current;

  try {
    const script = path.join(BASE, 'tools', 'ollama_client.py');
    const env = Object.assign({}, process.env, {
      PYTHONIOENCODING: 'utf-8', PYTHONUTF8: '1', ADOVE_OLLAMA_PORT: String(OLLAMA_PORT)
    });
    ollamaProc = spawn(PY, ['-u', script, 'serve'], { cwd: BASE, windowsHide: true, env });
    ollamaProc.on('error', (error) => send('job:log', { jobId: 'ollama', line: 'اولما باز نشد: ' + error.message }));
    ollamaProc.on('close', () => { ollamaProc = null; });
  } catch (error) {
    send('job:log', { jobId: 'ollama', line: String(error) });
  }

  for (let i = 0; i < 40; i++) {
    await new Promise((r) => setTimeout(r, 1000));
    const status = await ollamaModels();
    if (status.online) return status;
  }
  return { online: false, models: [], base: OLLAMA_BASE };
});
