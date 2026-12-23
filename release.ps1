# release.ps1 - builds the version in the VERSION file and publishes it, which offers it to users.
$Root = $PSScriptRoot
# Installed copies only accept updates signed with this key. Never change it.
$ExpectedCert = "fb5cf11976c261971e6ad2c9c58147a7c6079166b4ce43ba13e65342b4b5de42"

$version = (Get-Content "$Root\VERSION" -TotalCount 1).Trim()
$tag = "v$version"
# The notes are this version's part of the changelog that the app itself shows.
$notes = @(); $inside = $false
foreach ($line in Get-Content "$Root\res\raw\changes.txt" -Encoding UTF8) {
  if ($line -match '^\d+\.\d+\.\d+\s*$') { $inside = $line.Trim() -eq $version }
  elseif ($inside -and $line.Trim()) { $notes += $line.Trim() }
}
if (-not $notes) { throw "Add what's new in $version to res\raw\changes.txt first." }
if (-not (Test-Path "$Root\signing\reader.jks")) { throw "The signing key is missing. Restore signing\reader.jks first." }

Push-Location $Root
try {
  if (git status --porcelain) { throw "Commit your changes first." }
  if (git ls-remote --tags origin "refs/tags/$tag") { throw "$tag is already released. Raise the number in VERSION." }

  & "$Root\build.ps1"
  $bt = Get-ChildItem "$env:USERPROFILE\android-sdk\build-tools" -Directory | Sort-Object Name -Descending | Select-Object -First 1
  $certs = (& "$($bt.FullName)\apksigner.bat" verify --print-certs "$Root\Kovox.apk") -join "`n"
  if ($LASTEXITCODE -or $certs -notmatch $ExpectedCert) { throw "Kovox.apk is not signed with the release key." }

  git push origin HEAD:main
  if ($LASTEXITCODE) { throw "git push failed" }
  $notesFile = "$Root\out\notes.txt"
  [System.IO.File]::WriteAllLines($notesFile, [string[]]$notes)
  gh release create $tag "$Root\Kovox.apk" --target main --title "Kovox $version" --notes-file $notesFile
  if ($LASTEXITCODE) { throw "gh release create failed" }
  Write-Host "RELEASED -> $tag"
} finally {
  Pop-Location
}
