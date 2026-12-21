param(
  [string]$Root = "e:\Antigravity\GameCheck"
)
$ErrorActionPreference = "Stop"

$twExe = Join-Path $Root ".audit_tmp\tailwindcss.exe"
if (-not (Test-Path $twExe)) {
  throw "Tailwind CLI not found at $twExe"
}

$twOutApp = Join-Path $Root "android-light\app\src\main\assets\tailwind.min.css"
$twOutCore = Join-Path $Root "android-light\app-core\src\main\assets\tailwind.min.css"
$htmlSrc = Join-Path $Root "Index.html"
$htmlApp = Join-Path $Root "android-light\app\src\main\assets\index.html"
$htmlCore = Join-Path $Root "android-light\app-core\src\main\assets\index.html"

Push-Location $Root
try {
  & $twExe -c "tailwind.config.js" -i "tailwind.input.css" -o $twOutApp --minify
  if ($LASTEXITCODE -ne 0) { throw "Tailwind compilation failed" }
  Copy-Item -Path $twOutApp -Destination $twOutCore -Force
  Copy-Item -Path $htmlSrc -Destination $htmlApp -Force
  Copy-Item -Path $htmlSrc -Destination $htmlCore -Force

  # Générer aussi la version prête à déployer sur Google Apps Script Web App (CSS Tailwind inliné + Lucide CDN)
  $gasDir = Join-Path $Root "gas-dist"
  if (-not (Test-Path $gasDir)) { New-Item -ItemType Directory -Path $gasDir -Force | Out-Null }
  $twCss = [System.IO.File]::ReadAllText($twOutApp, [System.Text.Encoding]::UTF8)
  $rawHtml = [System.IO.File]::ReadAllText($htmlSrc, [System.Text.Encoding]::UTF8)
  $gasHtml = $rawHtml.Replace('<link rel="stylesheet" href="tailwind.min.css" />', "<style>`n$twCss`n  </style>")
  $gasHtml = $gasHtml.Replace('<script src="lucide.min.js"></script>', '<script src="https://unpkg.com/lucide@0.469.0/dist/umd/lucide.min.js"></script>')
  $gasIndexOut = Join-Path $gasDir "Index.html"
  [System.IO.File]::WriteAllText($gasIndexOut, $gasHtml, (New-Object System.Text.UTF8Encoding($false)))

  Write-Output ("Synced tailwind.min.css (" + (Get-Item $twOutApp).Length + " bytes), index.html (" + (Get-Item $htmlApp).Length + " bytes) and gas-dist/Index.html (" + (Get-Item $gasIndexOut).Length + " bytes).")
} finally {
  Pop-Location
}
