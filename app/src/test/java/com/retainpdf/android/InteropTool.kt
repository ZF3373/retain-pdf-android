package com.retainpdf.android

import java.io.File

/**
 * Rust 对照工具 interop-check 的定位:
 * 1. 系统属性 retainpdf.interopExe(Gradle 传 -Dretainpdf.interopExe=…)
 * 2. 环境变量 RETAINPDF_INTEROP_EXE
 * 3. 本仓库 tools/interop-check/target/debug/ 下的默认构建产物
 * 找不到时返回 null,互通测试用 Assume 跳过(纯 Kotlin 测试不受影响)。
 */
object InteropTool {
    fun find(): File? {
        val name = if (System.getProperty("os.name", "").lowercase().contains("windows")) "interop-check.exe" else "interop-check"
        val candidates = listOfNotNull(
            System.getProperty("retainpdf.interopExe"),
            System.getenv("RETAINPDF_INTEROP_EXE"),
            defaultBuild()?.resolve(name)?.absolutePath,
        )
        return candidates.map { File(it) }.firstOrNull { it.isFile }
    }

    private fun defaultBuild(): File? {
        var dir: File? = File(System.getProperty("user.dir", ".")).absoluteFile
        while (dir != null) {
            val tool = File(dir, "tools/interop-check")
            if (tool.isDirectory) return File(tool, "target/debug")
            dir = dir.parentFile
        }
        return null
    }
}
