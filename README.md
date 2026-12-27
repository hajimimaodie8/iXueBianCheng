# i学编程

> 本项目由 DeepSeek 生成。

Android 端 C++ 学习与题库应用，当前版本 **1.0.0**。

应用使用本地 WebView 页面提供编辑器和学习界面，Android 层负责文件读写、本地编译器模块、下载、AI 转换服务和签名安装等能力。

## 功能

- C++ / C / Java / C# / Python / Go / Rust 代码编辑与本地运行（按需下载对应模块）
- 学习中心：题目、章节、我的错题、我的笔记、考试模式、题库模式
- 题库导入、预览、练习、多题库抽取和标记题权重
- 章节内容、笔记、学习模式、沉浸学习
- Word / PDF / 图片 / Markdown / TXT / ZIP 导入和 AI 题库转换
- 题目模式只有“网站题目”和“导入题目”两个来源标签；题目栏不再在底部重复展示样例摘要，但保留并测试全部测试点，测试结果以圆角状态块显示；可在学习中心题目列表编辑题目
- AI 功能使用用户自己的 API Key（BYOK），Key 只在用户勾选“记住在本机”时保存在本机
- 支持浅色、深色主题和多种配色方案
- 内容编辑器的“AI 优化”支持编辑优化要求；考试、题库、章节、学习题目和题目编辑均可填写，题库页“优化当前题库”保留原有要求窗口
- Windows 桌面原型（Electron，复用同一套界面与题库；支持桌面文件保存、剪贴板和网站题目抓取）

## 安装

下载 [release/CppOnlineCompiler.apk](release/CppOnlineCompiler.apk) 安装。

- 包名：`com.example.codelab`
- versionName：`1.0.0`
- versionCode：`185`
- 最低 Android：5.0（API 21）
- 目标 Android：6.0（API 23）

如果已安装旧版，直接覆盖安装即可（需使用同一签名密钥）。当前仓库中的发布 APK 使用本地 debug keystore 签名；如果重新构建并发布更新，请保留原签名密钥，否则旧版本无法覆盖安装。

## 项目结构

```text
AndroidManifest.xml       Android 清单，应用权限、入口 Activity、服务
src/                      Android Java 代码（WebView、模块、服务等）
res/                      图标和资源
assets/index.html         主要界面和前端逻辑（单文件）
assets/katex/             数学公式渲染
assets/sample-*           示例题库、考试、学习内容
examples/spiral-matrix.json  螺旋矩阵普通编程题示例（含 20 个测试点）
release/CppOnlineCompiler.apk  已构建安装包
desktop/                  Windows Electron 桌面原型源码
```

## Windows 桌面原型

桌面版源码位于 [desktop/](desktop/)，使用 Electron 复用现有网页界面。当前原型已实现：

- 桌面窗口、文件导入、保存对话框、剪贴板和网页抓取桥接；
- 普通题 JSON 导入、样例/测试点、题目内联测试；
- 代码运行与测试暂时仍使用原 Godbolt 网络接口，本机编译器接入是下一步。

构建方式见 [desktop/README.md](desktop/README.md)。便携版 exe 体积较大，未提交到仓库，构建产物放在手机的下载目录。

## 构建

当前项目未包含 Gradle 包装。发布 APK 已放在 `release/`，源码可用于审阅或自行使用 Android SDK 构建。

构建工具链（本次发布使用）：

- Android SDK Platform 23
- Android SDK Build-Tools 29.0.3（`aapt2`、`dx`、`zipalign`、`apksigner`）
- JDK 8 或更高版本

关键步骤是编译 `src/` 中的 Java 类、将 `assets/` 和 `res/` 打包进 APK，然后把生成的 `classes.dex` 放入 APK 并签名。建议使用 Android Studio 创建标准 Gradle 工程后复用 `src/`、`res/`、`assets/` 和 `AndroidManifest.xml`。

## 数据与隐私

- 不包含账号登录功能。
- API Key 只在本地保存；代码中没有硬编码的 API Key。
- 题目、笔记、考试和题库数据保存在 Android WebView 的本地存储中。
- AI 请求只在用户触发的功能中发送；具体请求内容见应用内说明。

## 第三方与许可

- 界面主题配色和 AI 解析思路部分改编自 [Naatsumeee/ShuaLeGeTi](https://github.com/Naatsumeee/ShuaLeGeTi)（MIT License, Copyright (c) 2026 Naatsumeee）；许可证全文保留在 `assets/index.html` 顶部。
- 数学公式使用 [KaTeX](https://katex.org/)；许可证见 `assets/katex/LICENSE`。
- UI review method: unslop, by Damir Sokolovsky (@heydamir), CC BY 4.0；通过 `dsh-unslop` 应用，说明保留在 `assets/index.html` 顶部。
- 其他素材和示例数据的版权归各自作者所有。

## 说明

本仓库目前包含 Android 应用源码和发布 APK；1–10 章题库数据、Word 文档等训练资料不在此上传范围内。
