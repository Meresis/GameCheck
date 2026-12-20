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
  Write-Output ("Synced tailwind.min.css (" + (Get-Item $twOutApp).Length + " bytes) and index.html (" + (Get-Item $htmlApp).Length + " bytes) to app and app-core assets.")
} finally {
  Pop-Location
}
