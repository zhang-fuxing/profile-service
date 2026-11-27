param(
    [string]$RepoPath = 'H:\zhangfx\github\profile-service',
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $RepoPath)) {
    throw "Project not found: $RepoPath"
}
$resolved = (Resolve-Path -LiteralPath $RepoPath).Path
if (-not (Test-Path -LiteralPath (Join-Path $resolved 'pom.xml'))) {
    throw "pom.xml not found in: $resolved"
}

$javaHome = 'D:\env\java\17'
if (Test-Path -LiteralPath $javaHome) {
    $env:JAVA_HOME = $javaHome
}

$mvn = 'D:\env\maven\3.9.9\bin\mvn.cmd'
if (-not (Test-Path -LiteralPath $mvn)) {
    $mvn = (Get-Command mvn -ErrorAction Stop).Source
}

$git = 'D:\tools\git\Git\cmd\git.exe'
if (-not (Test-Path -LiteralPath $git)) {
    $git = (Get-Command git -ErrorAction Stop).Source
}

Push-Location -LiteralPath $resolved
try {
    Write-Output "Repository: $resolved"
    Write-Output "JAVA_HOME: $env:JAVA_HOME"
    Write-Output "Maven: $mvn"

    & $mvn -B -ntp -DskipTests compile
    if ($LASTEXITCODE -ne 0) {
        throw "Compile failed with exit code $LASTEXITCODE"
    }

    if (-not $SkipTests) {
        & $mvn -B -ntp test
        if ($LASTEXITCODE -ne 0) {
            throw "Tests failed with exit code $LASTEXITCODE"
        }
    } else {
        Write-Output 'Tests skipped.'
    }

    Write-Output '--- git status ---'
    & $git status --short
    if ($LASTEXITCODE -ne 0) {
        throw "git status failed with exit code $LASTEXITCODE"
    }
} finally {
    Pop-Location
}
