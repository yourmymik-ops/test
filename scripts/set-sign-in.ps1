[CmdletBinding()]
param([switch]$Remove)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'sign-in-settings.ps1')
$startupFolder = [Environment]::GetFolderPath('Startup')
$linkPath = Join-Path $startupFolder 'Sanjaya QA.lnk'
if ($Remove) {
    foreach ($f in @($linkPath,$signInPath)) { if (Test-Path -LiteralPath $f) { Remove-Item -LiteralPath $f } }
    Write-Host 'Sign-in startup removed. Your stories and evidence are still in your data folder.'
    return
}
Import-SanjayaSettings
$values = @{}
foreach ($name in $settingNames) {
    $value = [Environment]::GetEnvironmentVariable($name,'Process')
    if ($value) { $values[$name] = $value }
}
$useJira = ($env:AURA_JIRA_ENABLED -eq 'true')
if (-not $useJira) { $useJira = ((Read-Host 'Connect Jira on sign-in? (y/N)') -eq 'y') }
$token = $null
if ($useJira) {
    $values['AURA_JIRA_ENABLED'] = 'true'
    foreach ($entry in @(@('AURA_JIRA_URL','Jira HTTPS REST base'), @('AURA_JIRA_EMAIL','Jira account email'))) {
        if (-not $values[$entry[0]]) { $values[$entry[0]] = (Read-Host $entry[1]).Trim() }
        if (-not $values[$entry[0]]) { throw "Missing $($entry[1])." }
    }
    if (-not ($values['AURA_JIRA_BOARD_ID'] -or $values['AURA_JIRA_BOARD_NAME'])) {
        $board = (Read-Host 'Exact Jira board name or board number').Trim()
        if (-not $board) { throw 'Enter a Jira board name or number.' }
        if ($board -match '^[1-9][0-9]*$') { $values['AURA_JIRA_BOARD_ID'] = $board }
        else { $values['AURA_JIRA_BOARD_NAME'] = $board }
    }
    if ($env:AURA_JIRA_TOKEN) { $token = ConvertTo-SecureString $env:AURA_JIRA_TOKEN -AsPlainText -Force }
    else { $token = Read-Host 'Jira API token (hidden)' -AsSecureString }
    if ($token.Length -eq 0) { throw 'A Jira token is required when Jira is enabled.' }
}
$null = New-Item -ItemType Directory -Path $signInFolder -Force
[pscustomobject]@{Values=$values;JiraToken=$token} | Export-Clixml -LiteralPath $signInPath
$shell = New-Object -ComObject WScript.Shell
$link = $shell.CreateShortcut($linkPath)
$link.TargetPath = (Get-Command powershell.exe -CommandType Application | Select-Object -First 1).Source
$launcher = Join-Path $PSScriptRoot 'start-aura.ps1'
$link.Arguments = '-NoProfile -File "' + $launcher + '"'
$link.WorkingDirectory = Split-Path -Parent $PSScriptRoot
$link.WindowStyle = 7
$link.Save()
Write-Host 'VyuhaTrace will start when you sign in to this Windows profile. Start it now from Start VyuhaTrace.cmd.'
