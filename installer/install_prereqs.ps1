# ADOVE prerequisites helper (Windows)
# Installs Python packages, offers Whisper model download, shows Ollama steps.
# Run from Start Menu shortcut "نصب پیش‌نیازها" or:
#   powershell -NoProfile -ExecutionPolicy Bypass -File install_prereqs.ps1

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$req = Join-Path $root 'adove_cli\requirements.txt'
if (-not (Test-Path $req)) {
  # script can be started from installer folder next to stage
  $root = Split-Path -Parent $root
  $req = Join-Path $root 'adove_cli\requirements.txt'
}

Write-Host ''
Write-Host '=== ADOVE - prerequisites ===' -ForegroundColor Cyan
Write-Host "Install folder: $root"

# ---- 1. Python ----
$py = Get-Command python -ErrorAction SilentlyContinue
$prefix = @()
if (-not $py) {
  $py = Get-Command py -ErrorAction SilentlyContinue
  if ($py) { $prefix = @('-3') }
}
if (-not $py) {
  Write-Host 'Python not found. Install Python 3.10+ from: https://www.python.org/downloads/windows/' -ForegroundColor Yellow
  Write-Host 'Check "Add python.exe to PATH" on the first installer page.'
  $open = Read-Host 'Open the download page now? [y/N]'
  if ($open -match '^(y|yes|بله)$') { Start-Process 'https://www.python.org/downloads/windows/' }
  Read-Host 'Press Enter to close'
  exit 1
}
$pyExe = $py.Source
& $pyExe @prefix --version

# ---- 2. Python packages ----
Write-Host 'Installing Python packages (faster-whisper, aioasr, weasyprint, ...) ...' -ForegroundColor Cyan
& $pyExe @prefix -m pip install --upgrade pip
& $pyExe @prefix -m pip install -r $req
if ($LASTEXITCODE -ne 0) {
  Write-Host 'pip install failed. Check your internet connection and Python version.' -ForegroundColor Red
}

# ---- 2b. TinyASR model (small and fast) ----
Write-Host ''
Write-Host 'TinyASR is the fast, small speech engine (~40 MB Persian + ~32 MB English, runs on CPU).' -ForegroundColor Cyan
$tinyAnswer = Read-Host 'Download TinyASR Persian and English models now? [y/N]'
if ($tinyAnswer -match '^(y|yes|بله)$') {
  & $pyExe @prefix -m aioasr download fa en --detect
  if ($LASTEXITCODE -eq 0) {
    Write-Host 'TinyASR models downloaded.' -ForegroundColor Green
  } else {
    Write-Host 'TinyASR download did not finish. You can also use the download button inside ADOVE.' -ForegroundColor Yellow
  }
}

# ---- 3. Whisper model ----
$modelDir = Join-Path $root 'faster-whisper-large-v3'
if (Test-Path (Join-Path $modelDir 'model.bin')) {
  Write-Host "Whisper large-v3 model found: $modelDir" -ForegroundColor Green
} else {
  Write-Host ''
  Write-Host 'Whisper large-v3 model not found (~3 GB).' -ForegroundColor Yellow
  $answer = Read-Host 'Download it now from HuggingFace? [y/N]'
  if ($answer -match '^(y|yes|بله)$') {
    & $pyExe @prefix -m pip install huggingface_hub
    $code = "from huggingface_hub import snapshot_download; snapshot_download('Systran/faster-whisper-large-v3', local_dir=r'$modelDir')"
    & $pyExe @prefix -c $code
    if (Test-Path (Join-Path $modelDir 'model.bin')) {
      Write-Host 'Whisper model downloaded.' -ForegroundColor Green
    } else {
      Write-Host 'Model download did not finish. See the guide for manual install.' -ForegroundColor Red
    }
  } else {
    Write-Host "Later: put the model files in $modelDir - see the guide (INSTALL_MODELS_FA.html)."
  }
}

# ---- 4. Ollama (optional) ----
$ollama = Get-Command ollama -ErrorAction SilentlyContinue
if (-not $ollama) {
  Write-Host ''
  Write-Host 'Ollama not found (optional, only for local backend).' -ForegroundColor Yellow
  $open = Read-Host 'Open the Ollama download page? [y/N]'
  if ($open -match '^(y|yes|بله)$') { Start-Process 'https://ollama.com/download/windows' }
} else {
  Write-Host ''
  $pull = Read-Host 'Download Ollama model qwen3.5:4b (~2.5 GB)? [y/N]'
  if ($pull -match '^(y|yes|بله)$') { & ollama pull qwen3.5:4b }
}

Write-Host ''
Write-Host 'Done. Open ADOVE from the Desktop shortcut.' -ForegroundColor Green
Read-Host 'Press Enter to close'
