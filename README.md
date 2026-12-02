# 心事卷轴（EmoScroll）

支持 Windows 和 Android 的本地加密日记与写作应用，提供 Markdown 编辑、语法提示和加密备份。

## 下载

[查看最新发行包](https://github.com/tlxxxx/EmoScroll/releases/latest)，选择 Windows x64 安装版、Windows x64 单文件便携版或 Android APK。

Windows 1.4.1 可在「设置 → Markdown 快捷键」直接按下组合键来录入，也支持手动输入。每组快捷键绑定一项命令，可打开语法提示或插入 Markdown 示例。

Android 独立重建版，应用 ID 为 `app.emoscroll.rebuilt`。新版可覆盖更新此前的重建版 APK，也可与原版 `com.xuncorp.emoscroll` 并存。

## Windows x64

Windows 1.4.4 使用三栏桌面布局，支持窗口缩放、Markdown 分屏、正文全屏及键盘快捷键。可直接运行安装版或单文件便携版。使用本地构建的 ZIP 时，解压后运行同目录的「心事卷轴.exe」。首次启动需注册本机账号。Android 重建版记录可通过 .emov 备份迁移。

`windows/build-win.ps1` 构建带 Electron x64 运行库的 ZIP。可用 `-RuntimeZip` 指定官方 Electron x64 ZIP，脚本验证其 SHA-256 校验值。首次执行需安装 Node.js 和 npm。Windows 的原版 .esm 文件迁移请先在 Android 重建版导入，再转成 .emov。

## 安卓 1.4.4

「我的 → 屏幕方向」支持手动选择横屏或跟随系统。平板宽度下，记录详情和章节目录可与正文并排显示。

## 登录和数据保护

- 每个本机账号使用独立的数据库和随机 AES-256 密钥。正文、标题、情绪、时间、歌曲信息和照片使用 AES-GCM 加密。登录密码通过带盐的 PBKDF2 派生密钥，解锁账号的记录密钥。
- 退出会关闭记录空间并回到登录页。应用进程重新启动时也需重新登录。
- 绑定邮箱后界面只显示绑定状态，账号文件仅保存通过 Android Keystore 密钥计算出的邮箱匹配值。绑定时生成一次性显示的恢复密钥，请将它单独妥善保存。
- 已登录时，修改密码需要输入绑定邮箱和当前密码。忘记密码时，在登录页输入绑定邮箱、恢复密钥和新密码。重新绑定会更新恢复密钥。恢复流程在当前设备运行。
- 升级旧版后，用原账号和原密码登录即可加密迁移记录，再重新绑定恢复邮箱。旧版记录没有账号时，从登录页选择「迁移未设账号的旧版记录」。通过普通注册创建的其他账号有自己的空白空间。

## 写作与排版

- 从底部进入「写作」作品库。作品支持创建、改名、搜索和删除。章节可新建、搜索正文、重命名、调整顺序、删除和逐章切换。
- 写作区参考 [NovelWriter Studio](https://github.com/Hurricane0698/novelwriter) 的目录和正文布局。宽屏并排展示，窄屏通过「章节目录」切换。界面和存储为 Android 独立实现，仅提供个人写作功能。
- 日记正文和写作章节共用 Markdown 界面。点正文上方的模式按钮可切换「即时渲染」「源码编辑」和「Markdown 预览」。即时渲染模式在编辑区内显示排版，并提供标题、强调、任务列表、表格、代码、链接和撤销等工具。
- 点「语法提示」可查阅 Markdown 写法，也可把示例插入正文。支持表格、任务列表、脚注、目录、高亮与数学公式。Mermaid 图表需要较新的系统 WebView。编辑资源随 APK 安装，外部链接和图片地址不会在预览中自动访问。
- 正文可以独立上下滑动。正文键盘弹出时，标题、目录和其他工具会收起。也可以手动隐藏工具或开启「正文全屏」。退出全屏后恢复工具和记录详情。
- 可导入 UTF-8 的 `.md` 或 `.txt` 为一个章节。单章最多 180000 个 UTF-16 字符单元。
- 从「作品选项 → 导出整部作品」或「导出本章」选择 TXT、Markdown、EPUB、PDF 或 Word（.docx）。整本导出按作品目录顺序排列章节。
- EPUB 含可跳转的章节目录，适合导入本地电子书阅读器。PDF 含章节书签，Word 使用一级章节标题。TXT 使用常见的「第 N 章」标题，Markdown 使用二级章节标题，自动分章取决于阅读器规则。
- 「我的 → 字体与排版」可在系统字体、衬线、等宽与导入字体间切换，也可调整正文和写作字号。可导入 TTF、OTF 或 TTC 文件，最大 24 MiB。字体和排版偏好按账号加密保存在当前设备。

## 记录和备份

- 可按时间、情绪、关键词以及照片或歌曲筛选；支持自动保存、照片、可展开的歌曲栏、回收站和回顾。
- **本地导入导出**。Windows 和 Android 可互相导入加密 `.emov`，合并日记、照片、作品、章节及删除状态。新备份的密码须为 12 至 128 个字符。也可导入旧版 JSON，原版 `.esm` 可在 Android 导入后转为 `.emov`。
- **本机备份目录**。本机登录后会提醒设置，也可在「设置／我的 → 本机备份目录」更改。每次下载先将当前账号的日记、照片、作品、章节及删除状态打包为 .emov，写入指定目录，再下载并合并云端记录。备份使用本次输入的同步加密密码，可通过「导入备份」恢复。备份写入失败会停止下载。
- **上传和下载**。分别由用户触发，结果会弹窗提示。上传发送本机加密快照。多台设备使用相同的本机用户名和同步加密密码。要汇总多台设备的改动，可以先下载合并，再上传。
- **WebDAV**。通过 HTTPS 连接，地址及登录凭据加密保存在当前本机账号。请填写已存在的目录并测试连接。覆盖旧备份时，服务器需提供强 ETag，且旧备份需能用相同密码解密。
- **OneDrive 和 Google 云盘**。在系统浏览器中使用验证码登录，授权凭据加密保存在当前本机账号。OneDrive 将当前备份保存在应用目录。Google 云盘保留每次上传的快照，下载采用最新一份。两端需使用同一云盘账号和同一 OAuth 应用。
- **其他同步目录**。支持本地或由云盘客户端管理的目录。上传创建加密快照，下载合并匹配的快照。已有的 OneDrive 和 Google 云盘目录快照可从此入口继续使用。请分别选择本机备份目录和同步目录。
- 原版 `.esm` 迁移支持正文、情绪、时间、回收站状态和每条记录的一张照片，并尝试读取歌曲文字资料。

### 云盘 OAuth 配置

仓库未内置 OAuth 凭据。首次连接在应用的登录窗口填入自己的客户端配置。

- OneDrive 在 Microsoft Entra 注册支持所需账号类型的应用，启用公共客户端流程，为 Microsoft Graph 添加委托权限 Files.ReadWrite.AppFolder。在应用内填入客户端 ID。工作或学校账号是否可授权取决于组织策略。[设备代码授权](https://learn.microsoft.com/entra/identity-platform/v2-oauth2-device-code) · [OneDrive 应用目录](https://learn.microsoft.com/graph/onedrive-sharepoint-appfolder)
- Google 云盘在 Google Cloud 启用 Drive API，配置 OAuth 同意屏幕，使用支持设备代码流程的「电视及受限输入设备」客户端。在应用内填入客户端 ID 和客户端密钥。测试状态的应用需要将登录账号加入测试用户。[Google 设备代码授权](https://developers.google.com/identity/protocols/oauth2/limited-input-device) · [Drive 应用数据目录](https://developers.google.com/workspace/drive/api/guides/appdata)

## 构建

运行环境为 Android 6.0 或更新系统。已用 Android Build Tools 34.0.0、Android 34 平台、JDK 25 和 D8 9.6.0-alpha15 编译。Windows PowerShell 7 构建示例如下。

```powershell
./build.ps1 -Jdk 'D:\path\to\jdk' -BuildTools 'D:\path\to\build-tools\34.0.0' -AndroidJar 'D:\path\to\platforms\android-34\android.jar' -D8Jar 'D:\path\to\r8.jar'
```

Markdown 的即时渲染方式参考 [侠客日记](https://github.com/Yu-Core/SwashbucklerDiary)。应用内置 [Vditor](https://github.com/Vanessa219/vditor) 3.11.2，前端资源和许可证位于 `app/src/main/assets/markdown/`。备用渲染器使用 [CommonMark Java](https://github.com/commonmark/commonmark-java) 0.21.0 和表格、删除线扩展，构建依赖与许可证位于 `lib/`。Android PDF 的章节书签由 PdfBox-Android 生成。

可通过 [Android SDK 工具](https://developer.android.com/tools) 获取 SDK。D8 在 [Google Maven R8 9.6.0-alpha15](https://dl.google.com/dl/android/maven2/com/android/tools/r8/9.6.0-alpha15/r8-9.6.0-alpha15.jar) 中。APK 默认生成到 `dist/EmoScroll-Rebuilt.apk`，也可用 `-Output` 指定版本文件名。首次构建会在 `.signing/local.p12` 创建本地开发签名密钥，同一安装的后续更新需继续使用相同密钥。

