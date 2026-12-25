# MiniGit — 与官方 Git 二进制 100% 互通的轻量版 Git（纯 Java 21）

[![Build & Test](https://github.com/yunmmal/MiniGit/actions/workflows/build.yml/badge.svg)](https://github.com/yunmmal/MiniGit/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/yunmmal/MiniGit)](https://github.com/yunmmal/MiniGit/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

**MiniGit** 是一个用纯 **Java 21 LTS（零任何第三方 JAR）** 从底层二进制格式手写的版本控制系统。

> **说人话版本**：它不是「假装像 Git 的玩具」，而是把 Git 最核心的底层黑魔法全部自己实现了一遍——包括 **SHA-1 内容寻址、zlib 压缩对象库、二进制 `.git/index` v2 暂存区、嵌套目录 Tree 对象、Commit 有向无环图** 以及 **Myers $O((N+M)D)$ 最短编辑脚本 Diff 算法**。你用 `MiniGit` 创建仓库、加文件、提交、切分支之后，**直接拿官方 `git fsck --full --strict` / `git status` / `git log` 检查，能直接认出来且零报错通过**！

---

## 核心技术实现

- **真·Git 松散对象库（`.git/objects/xx/yyyy...`）**：严格遵循 `<type> <length>\0<content>` 头部封包、SHA-1 哈希（`"hello\n"` 精准哈希为 `ce013625030ba8dba906f756967f9e9ca394464a`）与 RFC 1950 `zlib` 压缩；支持短 SHA 前缀反查。
- **真·Git Index v2 二进制文件（`.git/index`）**：完整实现 `DIRC` 文件头、大端序 stat/mode/20B-SHA1 字段、严格的无符号 UTF-8 路径排序、1~8 字节 NUL 8 字节对齐填充规则，以及尾部 20 字节全文件 SHA-1 校验和。
- **嵌套 Tree 对象与 Git 排序陷阱处理**：递归生成多级子目录树对象，目录 mode 严格写成 `40000`（不带前导 0）并按 `dirName + "/"` 进行字节序排序（正确处理 `a-b` 排在目录 `a/` 前的经典 Git 边界用例）。
- **手写 Myers $O((N+M)D)$ Diff 算法**：实现 Eugene Myers (1986) 最短编辑脚本（Shortest Edit Script）动态规划回溯，输出标准 Unified Diff（`--- a/`、`+++ b/`、`@@ -l,s +l,s @@` 上下文块）。
- **完整日常工作流命令**：`init`、`hash-object [-w]`、`cat-file (-p|-t|-s)`、`add`、`status`、`commit -m`、`log`、`diff [--cached]`、`branch`、`checkout`、`rev-parse`、`benchmark` 与交互式 `shell`。

---

## 底层数据模型（DAG 与二进制暂存区）

```mermaid
flowchart TB
    HEAD[".git/HEAD<br/>ref: refs/heads/main"] --> REF[".git/refs/heads/main<br/>40-hex Commit SHA-1"]
    REF --> COMMIT["Commit Object (zlib)<br/>tree + parent + author + msg"]
    COMMIT --> TREE["Root Tree Object (zlib)<br/>mode + name + 0x00 + 20B raw SHA-1"]
    TREE --> SUBTREE["Sub-Tree (mode 40000)<br/>按 name + '/' 排序"]
    TREE --> BLOB1["Blob Object (zlib)<br/>'blob <len>\\0<bytes>'"]
    SUBTREE --> BLOB2["Blob Object (zlib)"]
    IDX[".git/index (DIRC v2 Binary)<br/>8-byte aligned + 20B trailing SHA-1"] -.->|"add / checkout"| BLOB1
    IDX -.->|"Myers O(ND) diff"| WT["Working Tree 工作区"]
```

---

## 实测性能基准（Benchmark）

在本地 Windows JDK 21 环境运行 `java -jar minigit.jar benchmark 1000`（1,000 个多级目录源码文件）实测结果：

| 操作 | 实测耗时 | 说明 |
| :--- | :---: | :--- |
| **`add .`（1,000 文件 SHA-1 + zlib + Index v2）** | **2000.55 ms** | **500 files/sec**，写入真实松散对象与 `.git/index` |
| **`commit`（嵌套多级 Git Tree + Commit 对象）** | **70.70 ms** | 递归构建 16 个子目录 Tree 与根 Tree |
| **`status`（扫描比对 1,000 个已追踪文件）** | **231.24 ms** | 工作区 / Index / HEAD 三方比对（`clean=true`） |
| **`Myers O(ND) diff`（2,000 行源码 50 处修改）** | **8.73 ms** | 输出标准 Unified Diff（13,178 bytes） |

---

## 快速体验

### 方式一：双击交互式终端（最简单）
直接双击根目录 **`minigit-shell.bat`**，即可输入 `init`、`add .`、`status`、`commit -m "hello"`、`diff`、`branch`、`checkout`、`benchmark` 等命令。

### 方式二：命令行直接操控真实 Git 仓库
```powershell
# 1. 初始化并提交（完全由 MiniGit 生成 .git 内部结构）
java -jar minigit.jar init demo-repo
cd demo-repo
"hello minigit" | Set-Content README.md
java -jar ..\minigit.jar add .
java -jar ..\minigit.jar commit -m "first commit by MiniGit"
java -jar ..\minigit.jar log

# 2. 用官方 Git 直接检验 MiniGit 写出来的仓库（零报错！）
git fsck --full --strict
git status
git log --oneline

# 3. 复现 1,000 文件压测
java -jar ..\minigit.jar benchmark 1000
```

### 方式三：零依赖本地编译 + 官方 Git 互通自动化测试
```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1 -RunTests -RunBenchmarks
```
或直接双击 `build.bat`。

---

## 自动化验证（含官方 `git fsck --full --strict` 互通测试）

`MiniGitTests.java` 共有 **9 项自动化测试**，其中包含 UTC `+0000` 时区规范校验以及全程仅用 `MiniGit` 构建包含嵌套子目录、`a-b` vs `a/` 排序边界、多提交与多分支的完整仓库，再调用系统真实的 `git fsck --full --strict`、`git status --porcelain`、`git log` 和 `git branch` 验证二进制 100% 兼容（并在 GitHub Actions Ubuntu CI 中每次推送自动复跑）。

## License

MIT License — 详见 [LICENSE](LICENSE)。
