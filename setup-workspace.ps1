#!/usr/bin/env pwsh
# Creates the shared ferry / feature / adapter worktrees once per clone.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$workspace = Split-Path -Parent $root

function Ensure-Worktree([string]$Path, [string]$Branch, [switch]$AnyBranch) {
    if (Test-Path (Join-Path $Path '.git')) {
        $current = (git -C $Path branch --show-current).Trim()
        if (-not $AnyBranch -and $current -ne $Branch) {
            throw "worktree $Path is on '$current', expected '$Branch'"
        }
        Write-Host "reuse $Path ($Branch)"
        return
    }
    if (Test-Path $Path) {
        throw "$Path exists but is not a git worktree"
    }
    if (git -C $root branch --list $Branch) {
        git -C $root worktree add $Path $Branch
    } else {
        $remote = git -C $root branch -r --list "origin/$Branch"
        if (-not $remote) {
            throw "branch '$Branch' is neither local nor origin/$Branch"
        }
        git -C $root worktree add -b $Branch $Path "origin/$Branch"
    }
    Write-Host "created $Path ($Branch)"
}

Ensure-Worktree (Join-Path $workspace 'Tianshu-ferry') 'ferry'

# One worktree per feature module: the directory is named after the module and the branch carries only that
# module, so each of them is edited and committed on its own. The adapter build compiles them together from
# source; `settings.gradle` maps every Gradle module to its worktree root.
$featureWorktrees = [ordered]@{
    'Tianshu-intake'   = 'feature/intake'
    'Tianshu-echo'     = 'feature/echo'
    'Tianshu-weaving'  = 'feature/weaving'
    'Tianshu-dubhe'    = 'feature/dubhe'
    'Tianshu-presence' = 'feature/presence'
    'Tianshu-lab'      = 'feature/lab'
}
foreach ($name in $featureWorktrees.Keys) {
    Ensure-Worktree (Join-Path $workspace $name) $featureWorktrees[$name]
}

Ensure-Worktree (Join-Path $workspace 'Tianshu-adapter') 'adapter/1.21.1' -AnyBranch

$adapter = Join-Path $workspace 'Tianshu-adapter'
$libs = Join-Path $root 'libs'
$adapterLibs = Join-Path $adapter 'libs'
if ((Test-Path $libs) -and -not (Test-Path $adapterLibs)) {
    New-Item -ItemType Directory -Path $adapterLibs | Out-Null
    Copy-Item (Join-Path $libs '*.jar') $adapterLibs
    Write-Host "copied adapter jars to $adapterLibs"
}

# Every feature worktree is a Gradle build root of its own and reads `libs` from its own directory. The jars
# are the same file seven times over, so the module worktrees link the entry repo's copy.
foreach ($name in $featureWorktrees.Keys) {
    $moduleLibs = Join-Path (Join-Path $workspace $name) 'libs'
    if ((Test-Path $libs) -and -not (Test-Path $moduleLibs)) {
        try {
            New-Item -ItemType Junction -Path $moduleLibs -Target $libs | Out-Null
        } catch {
            New-Item -ItemType Directory -Path $moduleLibs | Out-Null
            Copy-Item (Join-Path $libs '*.jar') $moduleLibs
        }
        Write-Host "linked $name/libs to $libs"
    }
}
Write-Host 'workspace ready'
