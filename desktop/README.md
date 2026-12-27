# i学编程 Windows 桌面版（原型）

这是 i学编程的 Windows 便携版原型，复用手机版单文件网页界面，通过 Electron 提供桌面窗口和文件/剪贴板/网页抓取桥接。

## 当前能力

- 原有学习中心、题目、题库、考试、错题、笔记页面。
- 桌面窗口：大屏三栏、鼠标、键盘、剪贴板。
- 本地文件导入（文件选择器），JSON/Markdown/Word/PDF/图片流程沿用现有网页逻辑。
- 普通题保存文件、导出 JSON/笔记等会弹出桌面保存对话框。
- 网站题目抓取走桌面网络，不受浏览器 CORS 限制。
- 代码运行/测试沿用原有 Godbolt 网络编译接口，需要联网；本机 g++/python 离线编译尚未接入。

## 开发运行

```bash
npm install
npm start
```

## 打包 Windows x64 便携版

```bash
npm install
npx electron-builder --win portable --x64
```

在无外网环境构建时，可先准备 Electron Windows 包，并通过 `electronDist` 指向该 zip 或解压目录。Electron Builder 在 ARM64 Linux 上使用自带的 x86 makensis 会失败，本次打包已改为系统原生 makensis。

## 已知限制

- 这是原型，不是完整桌面重写版。
- exe 未做代码签名，Windows 可能显示 SmartScreen 提示。
- 尚未接入本机编译器；代码运行和测试点执行依赖网络 Godbolt。
- Android 的模块下载、后台 AI 服务和考试安全标志在桌面端不适用。
- 数据保存在 Electron 用户目录；与手机版需要手动导入导出。

## 双击无窗口时排查

- 1.0.2 起窗口会立即创建显示，不再等 `ready-to-show` 才显示。
- 启动日志：`%APPDATA%\iXueBianCheng-desktop\desktop.log`。
- 如果日志里出现 `single-instance lock not acquired`，说明旧版本进程还在后台；先结束所有 `i学编程` / `electron` 进程，或重启电脑后再试。
- 便携版外壳无法启动时，可解压 `iXueBianCheng-1.0.2-win-unpacked.zip`，直接运行里面的 `i学编程.exe`。
