package com.retainpdf.android

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.File
import java.net.URLDecoder

/**
 * 测试用最小 WebDAV 服务:GET/HEAD/PUT/MKCOL/MOVE/DELETE/PROPFIND(Depth:1),
 * 支持 Range 续传与 Basic 认证。文件落在本地目录,方便断言。
 * noHiddenFiles=true 模拟坚果云:点开头的隐藏文件名一律 409。
 */
class MiniWebDavServer(
    val root: File,
    private val user: String? = null,
    private val password: String? = null,
    private val noHiddenFiles: Boolean = false,
) {
    val server = MockWebServer()

    fun start(): String {
        root.mkdirs()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (user != null) {
                    val expected = okhttp3.Credentials.basic(user, password ?: "")
                    if (request.getHeader("Authorization") != expected) {
                        return MockResponse().setResponseCode(401)
                    }
                }
                val path = URLDecoder.decode(request.path ?: "/", "UTF-8").removePrefix("/")
                val file = File(root, path)
                if (noHiddenFiles && path.split('/').any { it.startsWith(".") }) {
                    return MockResponse().setResponseCode(409)
                }
                return when (request.method) {
                    "GET", "HEAD" -> {
                        if (!file.isFile) {
                            MockResponse().setResponseCode(404)
                        } else {
                            val bytes = file.readBytes()
                            val range = request.getHeader("Range")
                            if (range != null && range.startsWith("bytes=")) {
                                val start = range.removePrefix("bytes=").substringBefore('-').toLongOrNull() ?: 0
                                if (start >= bytes.size) {
                                    MockResponse().setResponseCode(416)
                                } else {
                                    val part = bytes.copyOfRange(start.toInt(), bytes.size)
                                    MockResponse().setResponseCode(206)
                                        .setHeader("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
                                        .setBody(okio.Buffer().write(part))
                                }
                            } else {
                                val response = MockResponse().setResponseCode(200)
                                if (request.method == "GET") response.setBody(okio.Buffer().write(bytes))
                                else response.setHeader("Content-Length", bytes.size.toString())
                                response
                            }
                        }
                    }
                    "PUT" -> {
                        file.parentFile?.mkdirs()
                        file.writeBytes(request.body.readByteArray())
                        MockResponse().setResponseCode(201)
                    }
                    "MKCOL" -> {
                        if (file.exists()) MockResponse().setResponseCode(405)
                        else {
                            if (file.parentFile?.exists() != true) MockResponse().setResponseCode(409)
                            else {
                                file.mkdirs()
                                MockResponse().setResponseCode(201)
                            }
                        }
                    }
                    "MOVE" -> {
                        val destination = request.getHeader("Destination") ?: return MockResponse().setResponseCode(400)
                        val destPath = URLDecoder.decode(java.net.URI(destination).path, "UTF-8").removePrefix("/")
                        if (noHiddenFiles && destPath.split('/').any { it.startsWith(".") }) {
                            return MockResponse().setResponseCode(409)
                        }
                        val dest = File(root, destPath)
                        dest.parentFile?.mkdirs()
                        if (dest.exists()) dest.delete()
                        if (file.renameTo(dest)) MockResponse().setResponseCode(201) else MockResponse().setResponseCode(500)
                    }
                    "DELETE" -> {
                        if (file.exists()) {
                            file.deleteRecursively()
                            MockResponse().setResponseCode(204)
                        } else {
                            MockResponse().setResponseCode(404)
                        }
                    }
                    "PROPFIND" -> {
                        if (!file.isDirectory) {
                            MockResponse().setResponseCode(404)
                        } else {
                            val base = "/" + path.trimEnd('/')
                            val sb = StringBuilder("""<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">""")
                            sb.append("<D:response><D:href>$base/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
                            file.listFiles()?.sortedBy { it.name }?.forEach { child ->
                                val href = "$base/${child.name}" + if (child.isDirectory) "/" else ""
                                val type = if (child.isDirectory) "<D:collection/>" else ""
                                sb.append("<D:response><D:href>$href</D:href><D:propstat><D:prop><D:resourcetype>$type</D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
                            }
                            sb.append("</D:multistatus>")
                            MockResponse().setResponseCode(207)
                                .setHeader("Content-Type", "application/xml")
                                .setBody(sb.toString())
                        }
                    }
                    else -> MockResponse().setResponseCode(405)
                }
            }
        }
        server.start()
        return server.url("/retainpdf/").toString()
    }

    fun stop() {
        server.shutdown()
    }
}
