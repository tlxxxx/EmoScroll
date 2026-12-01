# 心事卷轴（EmoScroll）

支持 Windows 和 Android 的本地加密日记与写作应用，提供 Markdown 编辑、语法提示和加密备份。

## 下载

[查看 1.4.2 发行版](https://github.com/tlxxxx/EmoScroll/releases/tag/v1.4.2)，选择 Windows x64 安装版、Windows x64 单文件便携版或 Android APK。

Windows 1.4.1 可在「设置 → Markdown 快捷键」直接按下组合键来录入，也支持手动输入。每组快捷键绑定一项命令，可打开语法提示或插入 Markdown 示例。

Android 独立重建版，应用 ID 为 `app.emoscroll.rebuilt`。新版可覆盖更新此前的重建版 APK，也可与原版 `com.xuncorp.emoscroll` 并存。

## Windows x64

Windows 1.4.2 使用三栏桌面布局，支持窗口缩放、Markdown 分屏、正文全屏及键盘快捷键。解压整个 Windows ZIP，运行同目录的「心事卷轴.exe」。首次启动需注册本机账号。Android 重建版记录可通过 .emov 备份迁移。

`windows/build-win.ps1` 构建带 Electron x64 运行库的 ZIP。可用 `-RuntimeZip` 指定官方 Electron x64 ZIP，脚本验证其 SHA-256 校验值。首次执行需安装 Node.js 和 npm。Windows 的原版 .esm 文件迁移请先在 Android 重建版导入，再转成 .emov。

## 安卓 1.4.2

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
- 可导入 UTF-8 的 `.md` 或 `.txt` 为一个章节，并将当前章节或整部作品导出为 Markdown 文件。单章最多 180000 个 UTF-16 字符单元，导出的 Markdown 是单独的普通文本文件。
- 「我的 → 字体与排版」可在系统字体、衬线、等宽与导入字体间切换，也可调整正文和写作字号。可导入 TTF、OTF 或 TTC 文件，最大 24 MiB。字体和排版偏好按账号加密保存在当前设备。

## 记录和备份

- 可按时间、情绪、关键词以及照片或歌曲筛选；支持自动保存、照片、可展开的歌曲栏、回收站和回顾。
- **本地导入导出**。Windows 和 Android 可互相导入加密 `.emov`，合并日记、照片、作品、章节及删除状态。新备份的密码须为 12 至 128 个字符。也可导入旧版 JSON，原版 `.esm` 可在 Android 导入后转为 `.emov`。
- **WebDAV**。各设备使用相同的应用用户名、HTTPS 目录和同步加密密码。远端已有备份时，服务器需提供强 ETag。当其他设备同时写入时，应用会重新下载并合并后重试。
- **OneDrive、Google 云盘及其他同步目录**。在 Windows 选云盘客户端管理的目录，建议设为可离线使用。在 Android 通过系统文件选择器选同一云盘的可写目录，或选由网盘工具同步到本机的目录。系统文件选择器仅提供单文件访问时，可使用同一菜单中的导入、导出。如果无法直接保存到云盘，可先导出到本机，再用云盘客户端上传。
- 目录同步由应用合并加密快照，由所选云盘客户端或文件提供器传输文件。各设备使用相同的应用用户名、同步目录和加密密码。多台设备可以分别生成快照，应用在下次同步时合并。快照会保留在目录内，账号密码、快捷键及排版等设备设置保存在本机。
- 原版 `.esm` 迁移支持正文、情绪、时间、回收站状态和每条记录的一张照片，并尝试读取歌曲文字资料。

## 构建

运行环境为 Android 6.0 或更新系统。已用 Android Build Tools 34.0.0、Android 34 平台、JDK 25 和 D8 9.6.0-alpha15 编译。Windows PowerShell 7 构建示例如下。

```powershell
./build.ps1 -Jdk 'D:\path\to\jdk' -BuildTools 'D:\path\to\build-tools\34.0.0' -AndroidJar 'D:\path\to\platforms\android-34\android.jar' -D8Jar 'D:\path\to\r8.jar'
```

Markdown 的即时渲染方式参考 [侠客日记](https://github.com/Yu-Core/SwashbucklerDiary)。应用内置 [Vditor](https://github.com/Vanessa219/vditor) 3.11.2，前端资源和许可证位于 `app/src/main/assets/markdown/`。备用渲染器使用 [CommonMark Java](https://github.com/commonmark/commonmark-java) 0.21.0 和表格、删除线扩展，构建依赖与许可证位于 `lib/`。

可通过 [Android SDK 工具](https://developer.android.com/tools) 获取 SDK。D8 在 [Google Maven R8 9.6.0-alpha15](https://dl.google.com/dl/android/maven2/com/android/tools/r8/9.6.0-alpha15/r8-9.6.0-alpha15.jar) 中。APK 默认生成到 `dist/EmoScroll-Rebuilt.apk`，也可用 `-Output` 指定版本文件名。首次构建会在 `.signing/local.p12` 创建本地开发签名密钥，同一安装的后续更新需继续使用相同密钥。

