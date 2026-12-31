[CmdletBinding()]
param([string]$TenantId='', [string]$BranchId='')
$ErrorActionPreference='Stop'
if(-not(Test-Path './settings.gradle')){throw 'Run from Backend repository root; put bundle in ./team-local-config'}
if(($TenantId -eq '') -ne ($BranchId -eq '')){throw 'Provide both local tenant and branch UUIDs, or neither'}
$bundle=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath('./team-local-config')
$state=Join-Path $bundle '.state'
$suffix=if([IO.Path]::DirectorySeparatorChar -eq '\'){'.exe'}else{''}
$java=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME "bin/java$suffix"}else{'java'}
$keytool=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME "bin/keytool$suffix"}else{'keytool'}
$keyArgs=@((Join-Path $PSScriptRoot 'GenerateLocalKeys.java'),$state)
if($TenantId){$keyArgs+=@($TenantId,$BranchId)}
& $java @keyArgs
if($LASTEXITCODE -ne 0){throw 'Key generation failed'}
if(-not(Test-Path (Join-Path $state 'localhost.p12'))){
    & $keytool -genkeypair -alias localhost -keyalg RSA -keysize 2048 -validity 365 -dname 'CN=localhost' -ext 'SAN=dns:localhost,ip:127.0.0.1' -storetype PKCS12 -keystore (Join-Path $state 'localhost.p12') -storepass:env BF_TLS_PASS -keypass:env BF_TLS_PASS -noprompt
    if($LASTEXITCODE -ne 0){throw 'TLS generation failed'}
    & $keytool -exportcert -rfc -alias localhost -keystore (Join-Path $state 'localhost.p12') -storepass:env BF_TLS_PASS -file (Join-Path $state 'localhost.crt')
    if($LASTEXITCODE -ne 0){throw 'TLS export failed'}
    & $keytool -importcert -noprompt -alias team-local -file (Join-Path $state 'localhost.crt') -keystore (Join-Path $state 'truststore.p12') -storetype PKCS12 -storepass:env BF_TLS_PASS
    if($LASTEXITCODE -ne 0){throw 'TLS truststore generation failed'}
}
# Keep all passwords/shared credentials outside src/main/resources.
foreach($template in Get-ChildItem -LiteralPath (Join-Path $bundle 'templates') -Filter '*.development.properties'){
    $service=$template.Name.Replace('.development.properties','')
    $target=Join-Path $state ($service+'.properties')
    if(-not(Test-Path -LiteralPath $target)){throw "Missing generated properties: $service"}
    $dynamic=[IO.File]::ReadAllText($target)
    $constants=[IO.File]::ReadAllText($template.FullName)
    [IO.File]::WriteAllText($target,$dynamic+"`n"+$constants,[Text.UTF8Encoding]::new($false))
}
& (Join-Path $PSScriptRoot 'Refresh-Grants.ps1') -Once
Write-Output 'Prepared per-machine state. Keep .state private. Run Refresh-Grants.ps1 continuously while using protected APIs.'
