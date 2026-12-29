#Requires -Version 7.4
param([string]$Workspace = "$PSScriptRoot/../../..")

$ErrorActionPreference = 'Stop'
$scripts = Join-Path $Workspace '.local/launcher/scripts'
$launcher = Join-Path $scripts 'local.ps1'
$source = Get-Content -LiteralPath $launcher -Raw

# The distributed launcher and the QA launcher have different process options.
# Apply the override only to Catalog, after the launcher's local S3 defaults.
$hook = @'
 if ($n -eq 'catalog') {
  . "$PSScriptRoot/photos-r2.ps1"
  $photoPath = Get-PhotoR2Path
  if (Test-Path -LiteralPath $photoPath) {
   $photoOptions.Environment = Get-PhotoR2Environment (Import-Clixml -LiteralPath $photoPath)
   $photoTrust = Get-PhotoTrustStore $state $pass
   $cmd = $cmd.Replace("$state/truststore.p12", $photoTrust)
   Info 'Catalog product photos: private Cloudflare R2'
  }
 }
'@
$updated = $source
if (!$source.Contains('Get-PhotoR2Path')) {
    $anchor = '$proc=Start-Process $exe -ArgumentList $cmd'
    if ($source.Contains('$proc=Start-Process @salesOptions $exe -ArgumentList $cmd')) {
        $anchor = '$proc=Start-Process @salesOptions $exe -ArgumentList $cmd'
        $hook = $hook.Replace('$photoOptions', '$salesOptions')
        $start = $anchor
    } else {
        $hook = " `$photoOptions = @{}`n" + $hook
        $start = '$proc=Start-Process @photoOptions $exe -ArgumentList $cmd'
    }
    if ([regex]::Matches($source, [regex]::Escape($anchor)).Count -ne 1 -or
        !$source.Contains('-Djavax.net.ssl.trustStore=$state/truststore.p12')) {
        throw 'Unsupported launcher. Check the local.ps1 version before installing.'
    }
    $updated = $source.Replace($anchor, "$hook`n $start")
    [void][scriptblock]::Create($updated)
}

foreach ($file in 'photos-r2.ps1', 'PhotoStorageProbe.java', 'setup-r2.cmd') {
    $destination = if ($file -eq 'setup-r2.cmd') { $Workspace } else { $scripts }
    Copy-Item -LiteralPath "$PSScriptRoot/$file" -Destination $destination
}
if ($updated -cne $source) {
    $temp = "$launcher.$([guid]::NewGuid()).tmp"
    [IO.File]::WriteAllText($temp, $updated)
    [IO.File]::Replace($temp, $launcher, "$launcher.before-r2")
}
Write-Host 'Installed. Run setup-r2.cmd from the workspace root.'
