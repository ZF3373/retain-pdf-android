# interop-check:Rust 原版同步引擎对照工具

互通测试(`InteropTest` / `WebDavInteropTest`)用它扮演「电脑版」:
直接 path 依赖 Windows 版源码仓库的 `retainpdf-data`,调用**原版 SyncEngine**,
与 Kotlin 移植引擎经同一文件夹 / WebDAV 双向同步,验证协议兼容。

## 构建

1. 把 Windows 版源码克隆到本仓库旁边(默认相对路径 `../../../../retain-pdf-src`):

   ```
   D:\retain-pdf\
     retain-pdf-android\   ← 本仓库
     retain-pdf-src\       ← git clone https://github.com/ZF3373/retain-pdf
   ```

   放在别处就改 `runner/Cargo.toml` 里 `retainpdf-data` 的 path。

2. 构建:

   ```powershell
   cargo build --manifest-path tools/interop-check/Cargo.toml
   ```

   产物在 `tools/interop-check/target/debug/interop-check(.exe)`,测试会自动找到。
   产物在别处时,设环境变量 `RETAINPDF_INTEROP_EXE=<exe 绝对路径>`,
   或给 Gradle 传 `-Dretainpdf.interopExe=<路径>`。

没有构建对照工具时,互通测试自动跳过(Assume),纯 Kotlin 的 `SyncKotlinTest` 不受影响。

## 命令

`init / add-book / add-glossary / edit-title / edit-status / delete-doc / sync / sync-eager / sync-webdav / dump`,
详见 `runner/src/main.rs`。
