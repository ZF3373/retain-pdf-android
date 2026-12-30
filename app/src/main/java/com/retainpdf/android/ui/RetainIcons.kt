package com.retainpdf.android.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * 图标照搬电脑版:导航/底栏/徽标用原项目的线条 SVG
 * (LibraryTopTabs.tsx / AppBottomBar.tsx / BookCardCover.tsx),
 * 24x24 viewport、1.8~1.9 描边、圆头,与原版观感一致。
 */
internal fun lineIcon(name: String, width: Float = 1.9f, paths: List<String>): ImageVector {
    val builder = ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f,
    )
    paths.forEach { path ->
        builder.addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
    return builder.build()
}

object RetainIcons {
    /** 图书馆:书脊排列在书架上(LibraryTopTabs IconLibrary) */
    val Library: ImageVector = lineIcon("library", 1.9f, listOf(
        "M16 6 L20 20", "M12 6 V20", "M8 8 V20", "M4 4 V20",
    ))

    /** 合集:多层叠书(LibraryTopTabs IconLayers) */
    val Layers: ImageVector = lineIcon("layers", 1.8f, listOf(
        "M12.83 2.18 a2 2 0 0 0 -1.66 0 L2.6 6.08 a1 1 0 0 0 0 1.83 l8.58 3.91 a2 2 0 0 0 1.66 0 l8.58 -3.9 a1 1 0 0 0 0 -1.83 Z",
        "M22 17.65 L12.83 21.81 a2 2 0 0 1 -1.66 0 L2 17.65",
        "M22 12.65 L12.83 16.81 a2 2 0 0 1 -1.66 0 L2 12.65",
    ))

    /** 收藏:书签(LibraryTopTabs IconBookmark) */
    val Bookmark: ImageVector = lineIcon("bookmark", 1.8f, listOf(
        "M19 21 L12 16 L5 21 V5 a2 2 0 0 1 2 -2 h10 a2 2 0 0 1 2 2 Z",
    ))

    /** AI 问答:星芒(LibraryTopTabs IconSparkles) */
    val Sparkles: ImageVector = lineIcon("sparkles", 1.8f, listOf(
        "M12 3 L13.5 8.5 L19 10 L13.5 11.5 L12 17 L10.5 11.5 L5 10 L10.5 8.5 L12 3 Z",
        "M19 15 L19.6 17.2 L22 18 L19.6 18.6 L19 21 L18.4 18.6 L16 18 L18.4 17.2 L19 15 Z",
    ))

    /** 术语表:打开的书 */
    val Glossary: ImageVector = lineIcon("glossary", 1.8f, listOf(
        "M2 4 h6 a4 4 0 0 1 4 4 v12 a3 3 0 0 0 -3 -3 H2 Z",
        "M22 4 h-6 a4 4 0 0 0 -4 4 v12 a3 3 0 0 1 3 -3 h7 Z",
    ))

    /** 同步:双箭头循环 */
    val Sync: ImageVector = lineIcon("sync", 1.8f, listOf(
        "M21 12 a9 9 0 0 1 -15.5 6.2 M3 12 a9 9 0 0 1 15.5 -6.2",
        "M21 3 v6 h-6", "M3 21 v-6 h6",
    ))

    /** 添加 PDF:加号(AppBottomBar) */
    val Plus: ImageVector = lineIcon("plus", 1.9f, listOf("M12 5 V19", "M5 12 H19"))

    /** 搜索 */
    val Search: ImageVector = lineIcon("search", 1.9f, listOf(
        "M11 4 a7 7 0 1 0 0 14 a7 7 0 0 0 0 -14 Z", "M20 20 L16 16",
    ))

    /** 清除搜索:叉(AppBottomBar) */
    val Close: ImageVector = lineIcon("close", 1.9f, listOf("M6 6 L18 18", "M18 6 L6 18"))

    /** 设置:齿轮(AppBottomBar) */
    val Settings: ImageVector = lineIcon("settings", 1.45f, listOf(
        "M12 8.5 a3.5 3.5 0 1 1 0 7 a3.5 3.5 0 0 1 0 -7 Z",
        "M19.1 13.2 c0.06 -0.39 0.09 -0.79 0.09 -1.2 s-0.03 -0.81 -0.09 -1.2 l2.02 -1.55 -1.9 -3.29 -2.38 0.96 a8.01 8.01 0 0 0 -2.08 -1.2 L14.4 3.2 h-3.8 l-0.36 2.52 c-0.75 0.28 -1.45 0.69 -2.08 1.2 l-2.38 -0.96 -1.9 3.29 L5.9 10.8 c-0.06 0.39 -0.09 0.79 -0.09 1.2 s0.03 0.81 0.09 1.2 l-2.02 1.55 1.9 3.29 2.38 -0.96 c0.63 0.51 1.33 0.92 2.08 1.2 l0.36 2.52 h3.8 l0.36 -2.52 c0.75 -0.28 1.45 -0.69 2.08 -1.2 l2.38 0.96 1.9 -3.29 -2.02 -1.55 Z",
    ))

    /** 任务中心:脉搏线(AppBottomBar) */
    val Pulse: ImageVector = lineIcon("pulse", 1.9f, listOf("M3 12 H7 L10 20 L14 4 L17 12 H21"))

    /** 文件占位(BookCardCover IconFile) */
    val File: ImageVector = lineIcon("file", 1.3f, listOf(
        "M7 3 h7 l4 4 v13 a1 1 0 0 1 -1 1 H7 a1 1 0 0 1 -1 -1 V4 a1 1 0 0 1 1 -1 Z",
        "M14 3 v4 h4",
    ))

    /** 网格视图(LibraryToolbar IconGrid) */
    val Grid: ImageVector = lineIcon("grid", 1.9f, listOf(
        "M4.5 3 h4 a1.5 1.5 0 0 1 1.5 1.5 v4 a1.5 1.5 0 0 1 -1.5 1.5 h-4 a1.5 1.5 0 0 1 -1.5 -1.5 v-4 a1.5 1.5 0 0 1 1.5 -1.5 Z",
        "M15.5 3 h4 a1.5 1.5 0 0 1 1.5 1.5 v4 a1.5 1.5 0 0 1 -1.5 1.5 h-4 a1.5 1.5 0 0 1 -1.5 -1.5 v-4 a1.5 1.5 0 0 1 1.5 -1.5 Z",
        "M4.5 14 h4 a1.5 1.5 0 0 1 1.5 1.5 v4 a1.5 1.5 0 0 1 -1.5 1.5 h-4 a1.5 1.5 0 0 1 -1.5 -1.5 v-4 a1.5 1.5 0 0 1 1.5 -1.5 Z",
        "M15.5 14 h4 a1.5 1.5 0 0 1 1.5 1.5 v4 a1.5 1.5 0 0 1 -1.5 1.5 h-4 a1.5 1.5 0 0 1 -1.5 -1.5 v-4 a1.5 1.5 0 0 1 1.5 -1.5 Z",
    ))

    /** 列表视图(LibraryToolbar IconList) */
    val List: ImageVector = lineIcon("list", 1.9f, listOf(
        "M8 6 H21", "M8 12 H21", "M8 18 H21", "M3.5 6 h0.01", "M3.5 12 h0.01", "M3.5 18 h0.01",
    ))

    /** 筛选:漏斗 */
    val Filter: ImageVector = lineIcon("filter", 1.8f, listOf(
        "M3 5 h18 l-7 8 v6 l-4 -2 v-4 Z",
    ))

    /** 排序:上下箭头 */
    val Sort: ImageVector = lineIcon("sort", 1.8f, listOf(
        "M7 4 V20", "M4 7 L7 4 L10 7", "M17 20 V4", "M14 17 L17 20 L20 17",
    ))

    /** 更多:竖三点 */
    val More: ImageVector = lineIcon("more", 2.2f, listOf(
        "M12 5 h0.01", "M12 12 h0.01", "M12 19 h0.01",
    ))

    /** 返回 */
    val Back: ImageVector = lineIcon("back", 1.9f, listOf("M15 5 L8 12 L15 19"))
    val Forward: ImageVector = lineIcon("forward", 1.9f, listOf("M9 5 L16 12 L9 19"))
    val Down: ImageVector = lineIcon("down", 1.9f, listOf("M5 9 L12 16 L19 9"))

    /** 警示(徽标 alert) */
    val Alert: ImageVector = lineIcon("alert", 1.8f, listOf(
        "M12 3 L22 20 H2 Z", "M12 10 V14", "M12 17 h0.01",
    ))

    /** 存档(徽标 archive) */
    val Archive: ImageVector = lineIcon("archive", 1.8f, listOf(
        "M3 4 h18 v4 h-18 Z", "M5 8 v11 a1 1 0 0 0 1 1 h12 a1 1 0 0 0 1 -1 V8", "M10 12 h4",
    ))

    /** OCR 完成(徽标 scan-text) */
    val ScanText: ImageVector = lineIcon("scan-text", 1.8f, listOf(
        "M3 7 V5 a2 2 0 0 1 2 -2 h2", "M17 3 h2 a2 2 0 0 1 2 2 v2",
        "M21 17 v2 a2 2 0 0 1 -2 2 h-2", "M7 21 H5 a2 2 0 0 1 -2 -2 v-2",
        "M7 8 h10", "M7 12 h10", "M7 16 h6",
    ))

    /** 时钟(徽标 clock) */
    val Clock: ImageVector = lineIcon("clock", 1.8f, listOf(
        "M12 3 a9 9 0 1 0 0 18 a9 9 0 0 0 0 -18 Z", "M12 7 V12 L15.5 14",
    ))

    /** 勾选 */
    val Check: ImageVector = lineIcon("check", 2f, listOf("M4.5 12.5 L9.5 17.5 L19.5 7"))

    /** 翻译(文/A) */
    val Translate: ImageVector = lineIcon("translate", 1.8f, listOf(
        "M4 5 h8", "M8 3 v2", "M6 5 c0 4 2.5 7.5 6 9", "M10 5 c0 4 -2.5 7.5 -6 9",
        "M13 21 L17.5 10 L22 21", "M14.6 17 h5.8",
    ))

    /** 对照:左右两栏 */
    val Compare: ImageVector = lineIcon("compare", 1.8f, listOf(
        "M3 5 a1 1 0 0 1 1 -1 h6 a1 1 0 0 1 1 1 v14 a1 1 0 0 1 -1 1 H4 a1 1 0 0 1 -1 -1 Z",
        "M13 5 a1 1 0 0 1 1 -1 h6 a1 1 0 0 1 1 1 v14 a1 1 0 0 1 -1 1 h-6 a1 1 0 0 1 -1 -1 Z",
    ))

    /** 阅读:打开的书 */
    val BookOpen: ImageVector = lineIcon("book-open", 1.8f, listOf(
        "M2 4 h6 a4 4 0 0 1 4 4 v12 a3 3 0 0 0 -3 -3 H2 Z",
        "M22 4 h-6 a4 4 0 0 0 -4 4 v12 a3 3 0 0 1 3 -3 h7 Z",
    ))

    /** 书签加号(收藏本页) */
    val BookmarkPlus: ImageVector = lineIcon("bookmark-plus", 1.8f, listOf(
        "M19 21 L12 16 L5 21 V5 a2 2 0 0 1 2 -2 h10 a2 2 0 0 1 2 2 Z",
        "M12 7 v6", "M9 10 h6",
    ))

    /** 编辑:铅笔 */
    val Edit: ImageVector = lineIcon("edit", 1.8f, listOf(
        "M17 3 a2.8 2.8 0 1 1 4 4 L7.5 20.5 L2 22 L3.5 16.5 Z",
    ))

    /** 删除:垃圾桶 */
    val Trash: ImageVector = lineIcon("trash", 1.8f, listOf(
        "M3 6 h18", "M8 6 V4 a1 1 0 0 1 1 -1 h6 a1 1 0 0 1 1 1 v2",
        "M19 6 v14 a2 2 0 0 1 -2 2 H7 a2 2 0 0 1 -2 -2 V6", "M10 11 v6", "M14 11 v6",
    ))

    /** 云同步 */
    val CloudSync: ImageVector = lineIcon("cloud-sync", 1.8f, listOf(
        "M17.5 19 a4.5 4.5 0 0 0 0.4 -9 A6 6 0 0 0 6.2 8.5 A4.5 4.5 0 0 0 6.5 19 Z",
        "M9.5 14.5 a2.8 2.8 0 0 1 5 -1", "M14.5 13 v1.8 h-1.8",
    ))

    /** 文件夹 */
    val Folder: ImageVector = lineIcon("folder", 1.8f, listOf(
        "M3 7 a2 2 0 0 1 2 -2 h4 l2 2 h8 a2 2 0 0 1 2 2 v9 a2 2 0 0 1 -2 2 H5 a2 2 0 0 1 -2 -2 Z",
    ))

    /** 消息/对话(用于 AI 问答) */
    val Message: ImageVector = lineIcon("message", 1.8f, listOf(
        "M21 15 a2 2 0 0 1 -2 2 H7 l-4 4 V5 a2 2 0 0 1 2 -2 h14 a2 2 0 0 1 2 2 Z",
        "M7 8 h10", "M7 12 h8",
    ))

    /** 发送消息 */
    val Send: ImageVector = lineIcon("send", 1.8f, listOf(
        "M3 5 L21 12 L3 19 L7 12 Z", "M7 12 H21",
    ))

    /** 复制文本 */
    val Copy: ImageVector = lineIcon("copy", 1.7f, listOf(
        "M8 8 H19 A2 2 0 0 1 21 10 V19 A2 2 0 0 1 19 21 H10 A2 2 0 0 1 8 19 Z",
        "M16 8 V5 A2 2 0 0 0 14 3 H5 A2 2 0 0 0 3 5 V14 A2 2 0 0 0 5 16 H8",
    ))

    /** 显示密码 */
    val Eye: ImageVector = lineIcon("eye", 1.8f, listOf(
        "M2 12 s3.5 -6.5 10 -6.5 s10 6.5 10 6.5 s-3.5 6.5 -10 6.5 s-10 -6.5 -10 -6.5 Z",
        "M12 14.5 a2.5 2.5 0 1 0 0 -5 a2.5 2.5 0 0 0 0 5 Z",
    ))

    /** 隐藏密码 */
    val EyeOff: ImageVector = lineIcon("eye-off", 1.8f, listOf(
        "M4 4 L20 20",
        "M10.6 5.1 A10.8 10.8 0 0 1 12 5 c6.5 0 10 6.5 10 6.5 a17.4 17.4 0 0 1 -2.8 3.6",
        "M6.6 6.6 A17.2 17.2 0 0 0 2 11.5 s3.5 6.5 10 6.5 a10.6 10.6 0 0 0 4.4 -0.9",
        "M9.9 9.9 a2.5 2.5 0 0 0 3.5 3.5",
    ))
}
