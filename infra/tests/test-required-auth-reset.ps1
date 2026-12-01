$ErrorActionPreference='Stop'
# Existing guards exercise exact ownership/endpoint/mount rejection with no live fixture.
. (Join-Path $PSScriptRoot 'test-required-auth-revocation.ps1')
. (Join-Path $PSScriptRoot 'test-required-postgres.ps1')
$runner=Get-Content -Raw -LiteralPath (Join-Path (Split-Path $PSScriptRoot -Parent) 'test-required-auth-reset.ps1')
foreach($guard in @('Assert-QaLocalEndpoint','Assert-QaContainer','Assert-AuthRedis','Remove-QaOwnedFixture','Export-QaReports','verify_auth_reset_results.py','Baseline mode is forbidden on CI.')){
    if(-not $runner.Contains($guard)){throw ('Reset fixture guard missing: '+$guard)}
}
Write-Output 'Reset runner wiring guards: 7 PASS'
