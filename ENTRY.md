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

并把本机 `libs/*.jar` 复制到 adapter 工作区。模组 worktree 不需要自己的 `libs`：构建时 `rootProject`
是 adapter，`libs` 也从那里取。

每个功能模组一个目录、一个分支。worktree 根上**没有构建文件**：`gradle.properties`、`README.md`、`run.cmd`
在外层，模组工程在 `<模组>/`（`tianshu-echo/` 里才是 `build.gradle` 与 `src/`），和
`Tianshu-adapter/tianshu-adapter/` 同构。

这样分层是为了让 IDE 不把模组目录当成 Gradle 工程去导入：只要 worktree 根上有 `settings.gradle`，导入结果就会
把本模组依赖的 `tianshu-core`、`tianshu-api`、`tianshu-testkit` 一起列在它下面（那些工程在对方 worktree 里，
磁盘上只有一份，但成排出现很吵）。构建根统一留在 adapter。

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

构建根只有 `Tianshu-adapter`。模组 worktree 的根上没有 `settings.gradle`，所以 IDE 的 Gradle 窗口里只有
adapter 一个构建（里面是全部工程），模组目录只用来改代码和提交；不要在模组目录里直接敲 `gradle`，
那会报 `Project with path ':tianshu-core' could not be found` —— 构建根不在这里。

```powershell
# 单个模组
cd ..\Tianshu-intake
..\Tianshu-adapter\gradlew.bat :tianshu-intake:build
..\Tianshu-adapter\gradlew.bat :tianshu-intake:test

# 等价入口，顺带自动切好 adapter 工作区
.\run.cmd -Task build

# 单个模组的开发客户端：自身 + 硬依赖
.\run.cmd

# 全量
cd ..\Tianshu-adapter
.\gradlew.bat build
```
## 共享层

- 改 `ferry`：`cd ..\Tianshu-ferry`
- 改某个功能模组：`cd ..\Tianshu-echo`（每个模组一个目录、一个分支）
- 各目录已固定在对应分支，不需要在主仓库 `git checkout`。

## 文档

文档跟着代码走：

- `Tianshu-ferry/doc/`：舟楫自己的文档；
- `Tianshu-<模组>/tianshu-<模组>/doc/`：每个功能模组的文档，入口是该模组 worktree 根上的 README；
- 入口仓 `doc/`：只留跨仓库的文档（`architecture/`）与本索引；多加载器与多版本、API 弃用清单随舟楫代码在 `Tianshu-ferry/doc/工程/`。

测试按工作区相对路径读文档，和源码同一套规则：`tianshu-intake/doc/...` 落到该模组的 worktree，
`tianshu-core/doc/...` 落到 `Tianshu-ferry`。没有单独的文档根，也不需要额外配置。

模组 README 用 `tianshu-<模组>/doc/...` 指向自己的文档；跨工作区的链接（`../Tianshu/doc/...`、
`../Tianshu-<模组>/tianshu-<模组>/doc/...`）在只看单个仓时是断的，入口仓或模组目录改名时要一并替换。

## 分支

- 版本分支：`adapter/1.20` … `adapter/26.3`，只保留 adapter/common；
- `ferry`：平台层；
- `feature/<模组>`：每个功能模组一个分支（intake / echo / weaving / dubhe / presence / lab），分支根是模组的工作区（不带构建文件），模组工程在 `<模组>/`；
- `features`：拆分前的功能模组合集，保留作历史，不再有工作区；
- `master`：入口脚本，不含源码；
- `archive/*`：历史归档标签。