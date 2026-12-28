package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.sync.SyncFiles
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.nio.file.InvalidPathException

internal enum class TranslationIssue { PREVIOUS_PDF, FILE_CHANGED, UNKNOWN_VERSION }

/** 同一任务可以重新生成文件，也可能只剩上一版可读。保留任务号用于区分笔迹。 */
internal data class TranslationPdf(
    val jobId: String,
    val file: File,
    val generation: Long?,
    val issue: TranslationIssue?,
)

internal fun Sql.translationPdf(root: File, jobId: String): TranslationPdf? {
    val row = query(
        """SELECT j.run_generation, e.relative_path, e.ready, a.artifacts_json
           FROM jobs j
           LEFT JOIN job_artifact_entries e ON e.job_id=j.job_id AND e.artifact_key='translated_pdf'
           LEFT JOIN artifacts a ON a.job_id=j.job_id
           WHERE j.job_id=?""", listOf(jobId),
    ).rows.singleOrNull() ?: return null
    fun resolve(value: Any?): File? = try {
        (value as? String)?.takeIf { it.isNotBlank() }?.let { SyncFiles.resolveStored(root, it) }
    } catch (_: InvalidPathException) {
        null
    }
    val registered = resolve(row[1])
    val ready = (row[2] as? Number)?.toInt() == 1
    val manifest = try {
        (row[3] as? String)?.let { JSONObject(it) }
    } catch (_: JSONException) {
        null
    }
    val output = resolve(manifest?.opt("output_pdf"))
    val previous = resolve(manifest?.opt("previous_output_pdf"))
    // 沿用阅读器的打开顺序。清单相互矛盾时仍允许阅读，但不推断坐标所属的版本。
    val preferred = registered?.takeIf { ready && it.isFile } ?: output?.takeIf { it.isFile }
    val file = preferred ?: previous?.takeIf { it.isFile } ?: return null
    val generation = (row[0] as? Number)?.toLong()
    val registrationMatches = row[1] == null || (ready && file == registered)
    val manifestMatches = row[3] == null || (manifest != null && (manifest.isNull("output_pdf") || file == output))
    val issue = when {
        preferred == null -> TranslationIssue.PREVIOUS_PDF
        generation == null || file == previous || !registrationMatches || !manifestMatches -> TranslationIssue.UNKNOWN_VERSION
        else -> null
    }
    return TranslationPdf(jobId, file, generation, issue)
}
