# 系统文件选择器与离线阅读验收

「验收版 RetainPDF」的包名是 `com.retainpdf.android.readingqa`，书库、设置和文件共享地址独立。正式版的包名是 `com.retainpdf.android`。测试期间保持离线，不要连接日常同步目录或配置真实账号。只用合成文档和新建的本机测试目录。

## 构建与安装

在项目根目录使用与主应用相同的 JDK、Android SDK 和 Gradle 版本构建。

```powershell
gradle -I tools/smoke/reading/init.gradle :app:assembleRelease
if ($LASTEXITCODE -ne 0) { throw '验收包构建失败' }
$serial = Read-Host '测试设备序列号'
$installed = adb -s $serial shell pm list packages com.retainpdf.android.readingqa
if ($LASTEXITCODE -ne 0 -or $installed) { throw '请检查设备连接及已有验收数据' }
adb -s $serial install app/build/readingqa/outputs/apk/release/app-release.apk
```

安装前确认使用了 `readingqa` 目录下的 APK。如已装有同包名应用，请先核对旧验收数据。启动「验收版 RetainPDF」，首次启动应显示空书架。不要在真机运行其他目录里的模拟器脚本。

## 验收步骤

1. 准备两份内容不同的四页 PDF，分别命名为 `Legacy057.pdf` 和 `PaperB057.pdf`。将第一份原样复制为 `Renamed057.pdf`，保留完全相同的文件字节。把三份文件放入设备本机的空目录。
2. 点「导入 PDF」，在系统文件选择器中长按第一份，再勾选另外两份。确认结果为「成功 2 · 重复 1 · 失败 0」。书架只应出现两本书。两份同内容文件中，先导入的那份保留书名。
3. 打开 `PaperB057`，跳到第 3 页，点「收藏本页」。原文摘录填 `BookQuote057`，备注填 `BookNote057`，点「收藏」。横屏时若键盘遮住备注栏，先收起键盘。
4. 打开阅读侧栏的「汇总」，点「导出 Markdown」。选择本机空目录，第一次按系统返回键取消，确认没有生成文件且汇总仍在。再次导出并保存为 `PaperB057.md`。
5. 在离线状态用本机文本编辑器按 UTF-8 打开文件。核对书名、标题「第 3 页」、栏位「原文 · 笔记」、摘录和备注，确认没有其他书的内容。
6. 在系统设置中仅强行停止「验收版 RetainPDF」，重新打开，点「继续阅读」。应恢复第 3 页，汇总中仍能看到备注。日常版书架不应出现这两本测试书。

记录设备型号、Android 版本、文件选择器名称和未通过的步骤即可。若要清理，只移除本次验收版和专用目录中的测试文件，保留日常版及其书库。
