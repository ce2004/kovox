# release.ps1 - builds the version in the VERSION file and publishes it, which offers it to users.
param([Parameter(Mandatory = $true)][string]$NotesFile)
$Root = $PSScriptRoot
# Installed copies only accept updates signed with this key. Never change it.
$ExpectedCert = "fb5cf11976c261971e6ad2c9c58147a7c6079166b4ce43ba13e65342b4b5de42"

$NotesFile = (Resolve-Path $NotesFile -ErrorAction Stop).Path
$version = (Get-Content "$Root\VERSION" -TotalCount 1).Trim()
$tag = "v$version"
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
  gh release create $tag "$Root\Kovox.apk" --target main --title "Kovox $version" --notes-file $NotesFile
  if ($LASTEXITCODE) { throw "gh release create failed" }
  Write-Host "RELEASED -> $tag"
} finally {
  Pop-Location
}
