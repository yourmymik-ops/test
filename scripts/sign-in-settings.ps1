# Windows protects SecureString fields in this file for the current user on this computer.
$signInFolder = Join-Path $env:LOCALAPPDATA 'SanjayaQA'
$signInPath = Join-Path $signInFolder 'startup.clixml'
$settingNames = @('JAVA_HOME','AURA_HOME','AURA_PORT','AURA_CHROMIUM_PATH','AURA_BROWSER_STATE_PATH','AURA_SCREENSHOT_MASK','AURA_LOCAL_MODEL','AURA_JIRA_ENABLED','AURA_JIRA_URL','AURA_JIRA_BOARD_ID','AURA_JIRA_BOARD_NAME','AURA_JIRA_EMAIL','AURA_JIRA_AC_FIELD','AURA_JIRA_SPRINT_FIELD','AURA_JIRA_DEVELOPER_FIELD','AURA_JIRA_TESTER_FIELD','AURA_JIRA_PLAN_STATUS','AURA_JIRA_RUN_STATUS','AURA_JIRA_POLL_SECONDS','AURA_JIRA_START_AT')

function Import-SanjayaSettings {
    if (-not (Test-Path -LiteralPath $signInPath -PathType Leaf)) { return }
    $saved = Import-Clixml -LiteralPath $signInPath
    foreach ($name in $settingNames) {
        if (-not [Environment]::GetEnvironmentVariable($name,'Process') -and $saved.Values.ContainsKey($name)) {
            [Environment]::SetEnvironmentVariable($name,[string]$saved.Values[$name],'Process')
        }
    }
    if (-not $env:AURA_JIRA_TOKEN -and $saved.JiraToken) {
        $env:AURA_JIRA_TOKEN = [System.Net.NetworkCredential]::new('', $saved.JiraToken).Password
    }
}
