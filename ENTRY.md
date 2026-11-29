# Tianshu 入口仓库

`master` 是入口分支，不包含源码；源码在固定工作区的分支里。

## 首次初始化

```powershell
.\setup-workspace.cmd
```

会创建：

```text
..\Tianshu-ferry\      ferry 分支（平台层）
..\Tianshu-intake\     feature/intake 分支（听澜）
..\Tianshu-echo\       feature/echo 分支（回响）
..\Tianshu-weaving\    feature/weaving 分支（织言）
..\Tianshu-dubhe\      feature/dubhe 分支（天枢）
..\Tianshu-presence\   feature/presence 分支（映迹）
..\Tianshu-lab\        feature/lab 分支（实验室，仅开发用）
..\Tianshu-adapter\    当前 adapter 分支（默认 1.21.1）
```

并把本机 `libs/*.jar` 复制到 adapter 工作区，给每个模组 worktree 挂一个指向 `Tianshu\libs` 的 `libs` 目录联接
（一份二进制，七个构建共用）。

每个功能模组一个目录、一个分支。worktree 根是一个**独立的 slice 构建**：`settings.gradle`、`build.gradle`、
`gradle.properties` 在根上，模组工程在 `<模组>/`（`tianshu-echo/` 里才是 `build.gradle` 与 `src/`）。
这和 adapter 的形态一致（`Tianshu-adapter/tianshu-adapter/`），也是唯一可行的形态：Gradle 不允许工程和构建根
共用一个目录，而 `tianshu-testkit`、`tianshu-dubhe` 会按工程路径引用各功能模组。

这些目录在本地新建时只有本机有分支：先把 `feature/*` 推到远端，别的克隆才能 `setup-workspace`。

## 启动

```powershell
# adapter 启动：全部功能模组
.\run.cmd -Version 1.21.1
.\run.cmd -Version 26.3 -Loader neoforge

# 纯舟楫：不安装功能模组
.\run.cmd -Version 1.21.1 -Ferry

# 从功能模组自己的 worktree 启动：自身 + 硬依赖
cd ..\Tianshu-echo
.\run.cmd

# 从 ferry 目录启动：纯舟楫
cd ..\Tianshu-ferry
.\run-ferry.cmd
```

- `run.ps1` 会先初始化工作区，再切 `Tianshu-adapter` 到指定版本；
- 加载器由 `-Loader` 决定，默认 NeoForge；
- 功能模组入口委托给 adapter，加载器来自当前 adapter。

## 构建

每个 worktree 自己就是构建根，命令在它自己的目录里跑（wrapper 用 adapter 那份）：

```powershell
cd ..\Tianshu-echo
..\Tianshu-adapter\gradlew.bat build          # 整个工作区
..\Tianshu-adapter\gradlew.bat :tianshu-echo:build   # 只这个模组
```

slice 构建只会跑本模组的测试：舟楫的边界门禁要读 adapter 工作区，那属于 `Tianshu-adapter` 的全量构建。
IDE 直接把 `..\Tianshu-echo` 当 Gradle 工程导入即可，不需要再指向 adapter。

## 共享层

- 改 `ferry`：`cd ..\Tianshu-ferry`
- 改某个功能模组：`cd ..\Tianshu-echo`（每个模组一个目录、一个分支）
- 各目录已固定在对应分支，不需要在主仓库 `git checkout`。

## 文档

文档跟着代码走：

- `Tianshu-ferry/doc/`：舟楫自己的文档；
- `Tianshu-<模组>/tianshu-<模组>/doc/`：每个功能模组的文档，入口是该模组 worktree 根上的 README；
- 入口仓 `doc/`：只留跨仓库的平台与适配层文档（`architecture/`、`history/`、`api-deprecations.md`）与本索引。

测试按工作区相对路径读文档，和源码同一套规则：`tianshu-intake/doc/...` 落到该模组的 worktree，
`tianshu-core/doc/...` 落到 `Tianshu-ferry`。没有单独的文档根，也不需要额外配置。

模组 README 用 `tianshu-<模组>/doc/...` 指向自己的文档；跨工作区的链接（`../Tianshu/doc/...`、
`../Tianshu-<模组>/tianshu-<模组>/doc/...`）在只看单个仓时是断的，入口仓或模组目录改名时要一并替换。

## 分支

- 版本分支：`adapter/1.20` … `adapter/26.3`，只保留 adapter/common；
- `ferry`：平台层；
- `feature/<模组>`：每个功能模组一个分支（intake / echo / weaving / dubhe / presence / lab），分支根是该模组的 slice 构建根，模组工程在 `<模组>/`；
- `features`：拆分前的功能模组合集，保留作历史，不再有工作区；
- `master`：入口脚本，不含源码；
- `archive/*`：历史归档标签。