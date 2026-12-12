#!/usr/bin/env pwsh
# Starts one NeoForge development client for the version the adapter worktree has checked out.
#
# One invocation means one client. A bare `runClient` in the adapter project matches every adapter and starts one
# client per loader, which is why the entry points are named after the loader instead.
[CmdletBinding(PositionalBinding = $false)]
param(
    [string]$Version = '',
    [string]$Feature = '',
    [string]$Task = 'runClient',
    [switch]$Ferry,
    [string[]]$GradleArgs = @(),
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$forward = @{ Loader = 'neoforge'; Task = $Task; GradleArgs = $GradleArgs }
if ($Version) { $forward['Version'] = $Version }
if ($Feature) { $forward['Feature'] = $Feature }
if ($Ferry) { $forward['Ferry'] = $true }
if ($DryRun) { $forward['DryRun'] = $true }
& (Join-Path $PSScriptRoot 'run.ps1') @forward
exit $LASTEXITCODE