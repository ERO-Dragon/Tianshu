#!/usr/bin/env pwsh
# Runs this module in a development client: the module itself plus the dependencies it declares, on the
# Minecraft version the adapter worktree currently has checked out. Version and loader belong to the entry
# worktree, so this script only forwards the module's Gradle project name.
param(
    [ValidateSet('neoforge', 'fabric')]
    $Loader = 'neoforge',
    [string]$Task = 'runClient'
)
$ErrorActionPreference = 'Stop'
# A feature worktree is named after the module it carries (`Tianshu-echo` <-> Gradle project `tianshu-echo`),
# so the name is derived here instead of being copied into every module.
$feature = 'tianshu-' + ((Split-Path -Leaf $PSScriptRoot) -replace '^Tianshu-', '').ToLowerInvariant()
$entry = Join-Path (Split-Path -Parent $PSScriptRoot) 'Tianshu\run.ps1'
if (-not (Test-Path $entry)) {
    throw "entry worktree not found: $entry - the workspace keeps it next to this worktree"
}
& $entry -Feature $feature -Loader $Loader -Task $Task
exit $LASTEXITCODE