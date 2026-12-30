package com.retainpdf.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.core.sync.PaperSyncException
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 独立于书库和系统备份。界面只回显仓库信息，令牌只在发起同步时解密。 */
internal class GitHubAccount(context: Context, forSync: Boolean = false) {
    // 旧版导入令牌只能用于手动读取。网盘使用不同的文件与密钥，互不覆盖。
    private val purpose = if (forSync) "sync" else "papers"
    private val file = AtomicFile(File(context.noBackupFilesDir, "github-$purpose.json"))
    private val alias = "retainpdf.github.$purpose"

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return generator.generateKey()
    }

    private fun read() = JSONObject(file.readFully().decodeToString())

    fun source(): PaperSource? = runCatching {
        val json = read()
        PaperSource(json.getString("repository"), json.getString("branch"), json.getString("folder")).normalized()
    }.getOrNull()

    fun tokenFor(target: PaperSource): String {
        if (!target.repository.equals(source()?.repository, ignoreCase = true)) {
            throw PaperSyncException("请为该仓库填写 GitHub 访问令牌")
        }
        try {
            val json = read()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = Base64.getDecoder().decode(json.getString("iv"))
            cipher.init(Cipher.DECRYPT_MODE, keyStore().getKey(alias, null), GCMParameterSpec(128, iv))
            cipher.updateAAD(target.repository.lowercase().encodeToByteArray())
            return cipher.doFinal(Base64.getDecoder().decode(json.getString("secret"))).decodeToString()
        } catch (_: Exception) {
            throw PaperSyncException("无法读取本机令牌，请清除配置后重新填写")
        }
    }

    fun save(source: PaperSource, token: String) {
        try {
            val key = keyStore().getKey(alias, null) ?: createKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(source.repository.lowercase().encodeToByteArray())
            val data = JSONObject()
                .put("repository", source.repository).put("branch", source.branch).put("folder", source.folder)
                .put("iv", Base64.getEncoder().encodeToString(cipher.iv))
                .put("secret", Base64.getEncoder().encodeToString(cipher.doFinal(token.encodeToByteArray())))
            val stream = file.startWrite()
            try {
                stream.write(data.toString().encodeToByteArray())
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        } catch (_: Exception) {
            throw PaperSyncException("无法在本机加密保存令牌，请检查系统密钥库和存储空间")
        }
    }

    fun clear() {
        file.delete()
        keyStore().deleteEntry(alias)
    }
}
