package com.retainpdf.android.core.sync

import okhttp3.HttpUrl
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

internal data class PaperSource(val repository: String, val branch: String, val folder: String) {
    fun normalized(): PaperSource {
        val repo = repository.trim().removePrefix("https://github.com/").trimEnd('/').removeSuffix(".git")
        val ref = branch.trim()
        val path = folder.trim().trim('/')
        if (!repo.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")) || repo.substringAfter('/') in listOf(".", "..")) {
            throw PaperSyncException("请填写 GitHub 仓库名，格式为 owner/repo")
        }
        if (ref.isNotEmpty() && (ref.contains("..") || ref.endsWith('.') || ref.contains("@{") ||
                ref.any { it <= ' ' || it.isISOControl() || it in "~^:?*[\\" } ||
                ref.split('/').any { it.isBlank() || it.startsWith('.') || it.endsWith(".lock") })) {
            throw PaperSyncException("请检查分支名称，留空使用默认分支")
        }
        if (path.isNotEmpty() && (path.any { it.isISOControl() || it == '\\' } ||
                path.split('/').any { it.isBlank() || it == "." || it == ".." })) {
            throw PaperSyncException("请填写仓库内的相对目录")
        }
        return PaperSource(repo, ref, path)
    }
}

internal class PaperSyncException(message: String) : IOException(message)

internal data class PaperReport(val imported: Int, val existing: Int, val failed: Int) {
    val summary get() = "新增 $imported 篇，已有 $existing 篇，失败 $failed 篇"
}

internal interface PaperLibrary {
    fun hasBlob(sha: String): Boolean
    fun add(file: File, filename: String, sha: String): Boolean
}

/** 仅从固定的 GitHub API 读取树和原始 blob。忽略响应里的 URL，远端路径不参与本机文件寻址。 */
internal class GitHubPapers(
    private val cache: File,
    api: HttpUrl = githubEndpoint,
) {
    private val github = GitHubApi(api)

    fun cancel() = github.cancel()
    private fun checkActive() = github.checkActive()

    private data class Paper(val filename: String, val sha: String, val bytes: Long)

    fun sync(
        settings: PaperSource, token: String, library: PaperLibrary,
        onListed: (PaperSource) -> Unit = {}, progress: (Int, Int) -> Unit = { _, _ -> },
    ): PaperReport {
        val source = settings.normalized()
        val repo = github.Repo(source, token)
        var ref = source.branch.ifEmpty { repo.json().getString("default_branch") }
        if (ref.isBlank() || ref == "." || ref == "..") throw PaperSyncException("找不到默认分支")
        for (name in source.folder.split('/').filter { it.isNotEmpty() }) {
            val entry = repo.tree(ref, false).firstOrNull { it.getString("type") == "tree" && it.getString("path") == name }
                ?: throw PaperSyncException("找不到指定目录，请检查路径和大小写")
            ref = entry.objectId()
        }
        val papers = repo.tree(ref, true).mapNotNull { item ->
            val path = item.getString("path")
            if (!path.endsWith(".pdf", true) || item.getString("type") != "blob" ||
                item.getString("mode") !in listOf("100644", "100755")) return@mapNotNull null
            Paper(path.substringAfterLast('/').dropLast(4) + ".pdf", item.objectId(), item.getLong("size"))
        }
        checkActive()
        onListed(source)
        var imported = 0
        var existing = 0
        var failed = 0
        for ((index, paper) in papers.withIndex()) {
            checkActive()
            progress(index + 1, papers.size)
            if (library.hasBlob(paper.sha)) {
                existing++
                continue
            }
            if (paper.bytes !in 5L..GITHUB_BLOB_LIMIT) {
                failed++
                continue
            }
            val tmp = File.createTempFile("github-paper-", ".pdf", cache)
            try {
                val valid = tmp.outputStream().use { repo.download(paper.sha, paper.bytes, it) }
                checkActive()
                // Git LFS 指针、错误页、截断或不可读的文件均不能加入书库。
                if (!valid || !tmp.inputStream().use { it.buffered().readBytesPrefixIsPdf() }) failed++
                else if (library.add(tmp, paper.filename, paper.sha)) imported++ else existing++
            } catch (e: CancellationException) {
                throw e
            } catch (e: PaperSyncException) {
                throw e
            } catch (_: Exception) {
                checkActive()
                failed++
            } finally {
                tmp.delete()
            }
        }
        checkActive()
        return PaperReport(imported, existing, failed)
    }

    private fun java.io.BufferedInputStream.readBytesPrefixIsPdf(): Boolean =
        "%PDF-".all { read() == it.code }
}
