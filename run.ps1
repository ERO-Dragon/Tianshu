#!/usr/bin/env pwsh
# Runs a development client/server for one adapter.
#
# Which Minecraft version is "the" version is a property of the adapter worktree: its branch is the answer. Passing
# -Version switches that branch first; leaving it out uses what is already checked out, so a run never moves files
# under a client that is still open.
[CmdletBinding(PositionalBinding = $false)]
param(
    [string]$Version = '',
    [ValidateSet('neoforge', 'fabric')]
    [string]$Loader = 'neoforge',
    [string]$Feature = '',
    [string]$Task = 'runClient',
    [switch]$Ferry,
    # Extra Gradle arguments, verbatim: `-GradleArgs '-PfeatureMods=', '--info'`.
    [string[]]$GradleArgs = @(),
    # Resolves the task graph and prints it instead of starting anything.
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
& (Join-Path $root 'setup-workspace.ps1')
$adapter = Join-Path (Split-Path -Parent $root) 'Tianshu-adapter'
if (-not (Test-Path $adapter)) { throw "adapter worktree missing: $adapter" }

if ($Version) {
    cmd /c "git -C `"$adapter`" checkout adapter/$Version >nul 2>&1"
    if ($LASTEXITCODE -ne 0) { throw "cannot checkout $Version in adapter worktree" }
} else {
    $branch = (git -C $adapter branch --show-current).Trim()
    if ($branch -notmatch '^adapter/(?<version>.+)$') {
        throw "adapter worktree is on '$branch'; check out an adapter/<version> branch or pass -Version"
    }
    $Version = $Matches['version']
}

$extra = @($GradleArgs)
if ($DryRun) { $extra += '--dry-run' }

$gradlew = Join-Path $adapter 'gradlew.bat'
Push-Location $adapter
try {
    if ($Ferry) {
        & $gradlew ":tianshu-adapter:${Version}-${Loader}:${Task}" "-PfeatureMods=" @extra
    } elseif ($Feature) {
        & $gradlew ":${Feature}:${Task}" "-Ploader=$Loader" @extra
    } else {
        & $gradlew ":tianshu-adapter:${Version}-${Loader}:${Task}" @extra
    }
} finally {
    Pop-Location
}
exit $LASTEXITCODE