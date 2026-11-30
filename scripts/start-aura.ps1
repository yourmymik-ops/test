# Starts the packaged or locally built application in this terminal.
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'sign-in-settings.ps1')
Import-SanjayaSettings
$projectRoot = Split-Path -Parent $PSScriptRoot
$runtimeJar = Join-Path $projectRoot 'runtime\aura.jar'
$libraryDir = Join-Path $projectRoot 'runtime\lib'
$builtJar = Join-Path $projectRoot 'backend\target\aura-1.0.0.jar'

if (Test-Path -LiteralPath $runtimeJar -PathType Leaf) {
    if (Test-Path -LiteralPath $libraryDir -PathType Container) {
        $library = Join-Path $libraryDir '*'
        $launchArgs = @('-cp', "$runtimeJar;$library", 'local.aura.qa.Aura')
    } else {
        $launchArgs = @('-jar', $runtimeJar)
    }
} elseif (Test-Path -LiteralPath $builtJar -PathType Leaf) {
    $launchArgs = @('-jar', $builtJar)
} else {
    throw 'AURA runtime missing. Extract the full portable ZIP, or run mvn clean package in the backend directory.'
}

$java = $null
if ($env:JAVA_HOME) {
    $candidate = Join-Path $env:JAVA_HOME 'bin\java.exe'
    if (Test-Path -LiteralPath $candidate -PathType Leaf) { $java = $candidate }
}
if (-not $java) {
    $command = Get-Command java.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($command) { $java = $command.Source }
}
if (-not $java) { throw 'Java 17 or later is required. Set JAVA_HOME to the installed JDK or add its bin folder to PATH.' }
$versionText = (& $java --version | Out-String)
$versionResult = [regex]::Match($versionText, '(?m)^(?:openjdk|java)\s+(?:version\s+)?"?(\d+)')
if ($LASTEXITCODE -ne 0 -or -not $versionResult.Success) {
    throw 'Unable to identify the installed Java version. Run java --version and check JAVA_HOME.'
}
if ([int]$versionResult.Groups[1].Value -lt 17) { throw 'AURA requires Java 17 or later.' }

$port = 8080
if ($env:AURA_PORT) {
    if (-not [int]::TryParse($env:AURA_PORT, [ref]$port) -or $port -lt 1 -or $port -gt 65535) {
        throw 'AURA_PORT must be a port number between 1 and 65535.'
    }
}
if (-not $env:AURA_HOME) { $env:AURA_HOME = Join-Path $env:USERPROFILE 'AURA-Data' }

if ($env:AURA_CHROMIUM_PATH) {
    if (-not (Test-Path -LiteralPath $env:AURA_CHROMIUM_PATH -PathType Leaf)) {
        throw 'AURA_CHROMIUM_PATH points to a missing executable. Set it to your installed Chrome or Edge application.'
    }
} else {
    $roots = @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA)
    foreach ($browser in @('Google\Chrome\Application\chrome.exe', 'Microsoft\Edge\Application\msedge.exe')) {
        foreach ($root in $roots) {
            if (-not $root) { continue }
            $candidate = Join-Path $root $browser
            if (Test-Path -LiteralPath $candidate -PathType Leaf) {
                $env:AURA_CHROMIUM_PATH = $candidate
                break
            }
        }
        if ($env:AURA_CHROMIUM_PATH) { break }
    }
}

if ($env:AURA_CHROMIUM_PATH) {
    Write-Host "Browser for test execution: $env:AURA_CHROMIUM_PATH"
} else {
    Write-Host 'Browser for test execution: previously installed Playwright Chromium.'
}
Write-Host "Local data: $env:AURA_HOME"
Write-Host "After startup, open http://127.0.0.1:$port . Keep this terminal open. Press Ctrl+C to stop."
$launchArgs += @('--server.address=127.0.0.1', "--server.port=$port")
& $java @launchArgs
exit $LASTEXITCODE
