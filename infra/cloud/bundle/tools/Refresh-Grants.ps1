[CmdletBinding()]
param([switch]$Once)
$ErrorActionPreference='Stop'
$state=Join-Path (Split-Path $PSScriptRoot -Parent) '.state'
do {
    foreach($file in Get-ChildItem -LiteralPath $state -Filter 'definition-*.json') {
        $grants=@(Get-Content -Raw -LiteralPath $file.FullName | ConvertFrom-Json)
        $bundle=@{schemaVersion=1;validUntil=[DateTime]::UtcNow.AddSeconds(240).ToString('o');grants=$grants}
        $target=Join-Path $state ($file.Name.Replace('definition-','trust-'))
        $temp=$target+'.tmp'
        [IO.File]::WriteAllText($temp,($bundle|ConvertTo-Json -Depth 20),[Text.UTF8Encoding]::new($false))
        if(Test-Path -LiteralPath $target){
            $backup=$target+'.bak'
            [IO.File]::Replace($temp,$target,$backup)
            if(Test-Path -LiteralPath $backup){Remove-Item -LiteralPath $backup -Force}
        }else{[IO.File]::Move($temp,$target)}
    }
    if(-not $Once){Start-Sleep -Seconds 60}
} while(-not $Once)
