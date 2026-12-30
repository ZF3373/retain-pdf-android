//! 互通测试只使用桌面端的数据库和同步引擎。

// 桌面端的 sync 模块通过 crate::db 访问数据库，沿用原有的导出路径。
pub use retainpdf_db::db;

// 从上游 src 目录加载 sync.rs 及其子模块，避免引入 OCR 和 ZIP 解压依赖。
// 跳过外部源码的格式化，保持桌面端检出目录只读。
#[rustfmt::skip]
#[path = "../../../../../retain-pdf-release/backend/packages/retainpdf-data/src"]
mod desktop {
    pub mod sync;
}

pub use desktop::sync;
