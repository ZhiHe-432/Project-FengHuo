# 烽火山河（Project-FengHuo）

《烽火山河》是一款二战题材即时战略（RTS）单机原型，使用 Java 17 + libGDX 1.13.1 + LWJGL 3.3.3 开发，包含多阵营单位、建筑、地形与海战/空战等玩法要素。

> 当前版本：**v0.1.0（2026-12-20 可运行测试版）**

## 直接游玩（推荐测试者使用）

1. 打开右侧 **Releases** 页面，或直接点击：[最新可运行版 Release](https://github.com/ZhiHe-432/Project-FengHuo/releases/latest)
2. 下载 `FenghuoShanhe-Windows-x64-v0.1.0.zip`（约 631 MB）
3. 解压到本地任意目录（不要在压缩包内直接运行）
4. 双击 `烽火山河-可运行版-Windows-x64\启动游戏.bat`
5. 等待启动小窗加载完成后自动进入游戏；想用窗口模式可双击 `启动游戏-窗口化.bat`

**环境要求**：Windows 10 / 11 64 位；不需要安装 JDK（压缩包内 `runtime\` 已自带 Java 17 运行时）；显卡需支持 OpenGL 3.2。

压缩包 SHA-256：`2B2F01526B2EC9422A8FD9A9E12FB5956E3E9B2F1E29E4DB93ED8BC4B9573284`

### 压缩包内容

| 文件 | 说明 |
| --- | --- |
| `启动游戏.bat` | 默认全屏启动入口 |
| `启动游戏-窗口化.bat` | 1280×720 窗口模式入口 |
| `core-0.1.0.jar` | 游戏主体（已内置模型、贴图、音频、字体等全部运行资源，约 587 MB） |
| `desktop-0.1.0.jar` | 桌面启动器 |
| `lib\` | 第三方运行库（libGDX、LWJGL、JLayer、JOrbis 等 20 个 jar） |
| `runtime\` | 自带 Java 17 运行时（Temurin 17.0.21.1，约 78 MB） |
| `cache\mappaper\` | 预生成的地图底图缓存，加快首次启动 |
| `运行说明.txt` | 给测试者的说明文字 |

如启动异常，请查看解压目录下的 `crash.log` 与 `run.log`，并将这两个日志发给开发者。

## 仓库内容（源码）

由于游戏运行时资源库约 **1.4 GB**，受 GitHub 单文件 100 MB 限制，二进制构建产物与资源不直接放入普通 Git 历史，而是作为 Release 附件发布。本仓库包含可维护的完整源码与工程配置：

```text
core/                核心逻辑与渲染（Java，32 个源文件）
desktop/             桌面端启动器（LWJGL3）
android/             安卓端工程配置（默认不参与构建）
docs/                设计文档与改动记录
gradle/ + gradlew     Gradle 8.14.8 Wrapper
build.gradle         工程构建脚本
settings.gradle      模块声明（core、desktop、android 可选）
```

## 从源码构建

需要 JDK 17（Gradle Wrapper 8.14.8）。由于资源库体积较大，构建前需要准备运行时资源目录（`20_美术资产/模型总库/01_游戏运行时资源`，约 1.4 GB），再执行：

```bash
# 方式一：指定资源目录构建
./gradlew :core:jar :desktop:classes -PfhResourcesDir="D:/path/to/01_游戏运行时资源"

# 方式二：默认按本机原有 F 盘目录布局构建（仅作者环境）
./gradlew :core:jar :desktop:classes
```

构建产物为 `core/build/libs/core-0.1.0.jar`，其中已打包 `models/`、`audio/`、`images/`、`fonts/` 等全部资源。发布包中的 `启动游戏.bat` 通过 `-classpath core-0.1.0.jar;desktop-0.1.0.jar;lib\*` 直接加载该 jar 即可运行，不依赖外部资源目录。

## 版本说明

- v0.1.0（2026-12-20）：Windows x64 解压即玩可运行版；源码、Gradle 工程配置、设计文档同步入仓；大文件通过 Release 附件分发。