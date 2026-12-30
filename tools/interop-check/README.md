# interop-check:Rust 原版同步引擎对照工具

`InteropTest`、`WebDavInteropTest` 和 `LegacyUpgradeTest` 使用这个命令行工具调用桌面端的 Rust `SyncEngine`，与 Kotlin 引擎通过临时文件夹和本机 WebDAV 服务验证双向同步。测试使用合成书库，无需打开桌面应用或配置真实网盘。

## 构建

1. 在 Android 仓库根目录执行以下命令，获取与同步格式 7 对应的 [桌面端 v2026.12.26](https://github.com/wxyhgk/retain-pdf/tree/v2026.12.26)。若同级目录 `retain-pdf-release` 已存在，先核对其版本。

   ```powershell
   git clone --branch v2026.12.26 --depth 1 https://github.com/wxyhgk/retain-pdf.git ../retain-pdf-release
   git -C ../retain-pdf-release rev-parse HEAD
   ```

   本次验证的提交为 `df301cb870b708e1e5e4237ba19e3635bdf1e6ae`。`runner/Cargo.toml` 以相对路径引用 `../retain-pdf-release/backend/packages/retainpdf-data`（从 Android 仓库根目录算起）。

2. 使用 Rust 和本机 C 工具链构建，再运行 Android 单元测试。

   ```powershell
   cargo build --locked --manifest-path tools/interop-check/Cargo.toml
   gradle :app:testDebugUnitTest --rerun
   ```

   测试会自动查找 `tools/interop-check/target/debug/interop-check(.exe)`。若 Windows MinGW 在含中文的项目路径下提示找不到已生成的 `.rlib`，可把编译产物放到纯英文路径。在临时目录路径符合条件时，可在同一 PowerShell 会话中运行以下命令。

   ```powershell
   $target = Join-Path $env:TEMP 'retainpdf-interop-target'
   cargo build --locked --manifest-path tools/interop-check/Cargo.toml --target-dir $target
   $env:RETAINPDF_INTEROP_EXE = Join-Path $target 'debug/interop-check.exe'
   gradle :app:testDebugUnitTest --rerun
   ```

也可给 Gradle 传 `-Dretainpdf.interopExe=<路径>`。没有找到工具时，JUnit 会跳过 15 项测试。请在 `app/build/test-results/testDebugUnitTest/` 中检查上述三个测试类的 XML，确认 `skipped`、`failures` 和 `errors` 均为 0。

## 命令

- `init` 创建临时数据库，`dump` 导出测试记录。
- `add-book`、`add-note`、`add-highlight`、`add-message` 等命令写入合成书库数据。
- `sync`、`sync-eager`、`sync-webdav` 分别执行文件夹同步、带整理的同步和 WebDAV 同步。

完整命令及参数见 [runner/src/main.rs](runner/src/main.rs)。
