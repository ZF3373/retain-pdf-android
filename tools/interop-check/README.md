# interop-check:Rust 原版同步引擎对照工具

`InteropTest`、`WebDavInteropTest` 和 `LegacyUpgradeTest` 使用这个命令行工具调用桌面端的 Rust `SyncEngine`，与 Kotlin 引擎通过临时文件夹和本机 WebDAV 服务验证双向同步。测试使用合成书库，无需打开桌面应用或配置真实网盘。

## 构建

1. 在 Android 仓库根目录执行以下命令，获取与同步格式 7 对应的 [桌面端 v2026.12.26](https://github.com/wxyhgk/retain-pdf/tree/v2026.12.26)。若同级目录 `retain-pdf-release` 已存在，先核对其版本。

   ```powershell
   git clone --branch v2026.12.26 --depth 1 https://github.com/wxyhgk/retain-pdf.git ../retain-pdf-release
   git -C ../retain-pdf-release rev-parse HEAD
   ```

   本次验证的提交为 `df301cb870b708e1e5e4237ba19e3635bdf1e6ae`。[runner/Cargo.toml](runner/Cargo.toml) 引用桌面端的 `retainpdf-core` 和 `retainpdf-db`。[runner/src/lib.rs](runner/src/lib.rs) 直接编译同一次检出中的 `backend/packages/retainpdf-data/src/sync.rs` 和子模块，保留原版同步引擎，省去 OCR 和 ZIP 解压依赖。请保持两个仓库的相对位置，升级桌面端时同时复核模块路径、依赖和互通测试。

2. 使用 Rust 和本机 C 工具链构建，再运行 Android 单元测试。

   ```powershell
   cargo build --locked --manifest-path tools/interop-check/Cargo.toml
   gradle :app:testDebugUnitTest --rerun
   ```

   测试会自动查找 `tools/interop-check/target/debug/interop-check(.exe)`。若 Windows MinGW 在含中文的项目路径下提示找不到已生成的 `.rlib`，把编译产物放到实际路径全为 ASCII 的目录。指向中文目录的联接会被 Cargo 解析回原路径。在临时目录路径符合条件时，可在同一 PowerShell 会话中运行以下命令。

   ```powershell
   $target = Join-Path $env:TEMP 'retainpdf-interop-target'
   cargo build --locked --manifest-path tools/interop-check/Cargo.toml --target-dir $target
   if ($LASTEXITCODE -ne 0) { throw 'Rust 对照工具构建失败' }
   $env:RETAINPDF_INTEROP_EXE = Join-Path $target 'debug/interop-check.exe'
   gradle :app:testDebugUnitTest --rerun
   ```

也可给 Gradle 传 `-Dretainpdf.interopExe=<路径>`。没有找到工具时，JUnit 会跳过 15 项测试。请在 `app/build/test-results/testDebugUnitTest/` 中检查上述三个测试类的 XML，确认 `skipped`、`failures` 和 `errors` 均为 0。

## 复核依赖和上游测试

从 Android 仓库根目录运行 `cargo tree --locked --manifest-path tools/interop-check/Cargo.toml --target all --prefix none`。当前依赖树包含 `retainpdf-core` 和 `retainpdf-db`，锁文件和依赖树中均无 `zip`。对照工具只供 JVM 测试调用。

另行执行 `cargo test --locked --manifest-path tools/interop-check/Cargo.toml --lib` 会运行桌面端自带的同步测试。v2026.12.26 的测试在 Windows 上有两处平台限制。复制设备目录时调用的 `cp -R` 需要支持本机路径，另有三个用例在 SQLite 连接关闭前删除临时目录，会触发 Windows 文件占用错误。排查时请区分测试准备、清理和同步断言，保留上游检出目录原样。

## 命令

- `init` 创建临时数据库，`dump` 导出测试记录。
- `add-book`、`add-note`、`add-highlight`、`add-message` 等命令写入合成书库数据。
- `sync`、`sync-eager`、`sync-webdav` 分别执行文件夹同步、带整理的同步和 WebDAV 同步。

完整命令及参数见 [runner/src/main.rs](runner/src/main.rs)。
