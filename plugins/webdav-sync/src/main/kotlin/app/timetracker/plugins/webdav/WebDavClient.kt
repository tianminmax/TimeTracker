package app.timetracker.plugins.webdav

import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

internal class DavSettings(
    val address: String,
    val directory: String,
    val username: String,
    val password: String,
) {
    fun collection(httpsOnly: Boolean = true): HttpUrl {
        val url = address.toHttpUrlOrNull()
        if (url == null || (httpsOnly && !url.isHttps) || '@' in address.substringAfter("://").substringBefore('/') ||
            url.query != null || url.fragment != null || url.username.isNotEmpty() || url.password.isNotEmpty()
        ) {
            throw SyncFailure("Enter an HTTPS service URL without credentials, query, or fragment")
        }
        val segments = directory.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.any { it == "." || it == ".." || '\\' in it || it.any(Char::isISOControl) }) {
            throw SyncFailure("Invalid remote directory")
        }
        if (username.isBlank() || ':' in username || username.any(Char::isISOControl) || password.isEmpty()) {
            throw SyncFailure("Enter a valid account and password")
        }
        val builder = url.newBuilder()
        if (url.pathSegments.last().isEmpty()) builder.removePathSegment(url.pathSegments.lastIndex)
        segments.forEach { builder.addPathSegment(it) }
        return builder.addPathSegment("").build()
    }
}

internal class WebDavClient(
    private val collection: HttpUrl,
    settings: DavSettings,
    val versionedUploads: Boolean = collection.host == "dav.jianguoyun.com",
) {
    private val authorization = Credentials.basic(settings.username, settings.password, Charsets.UTF_8)
    private val devices = collection.child("devices", "")

    fun testConnection(id: String) {
        val directory = probeStep("准备本机设备目录") { prepareDeviceDirectory(id) }
        probeStep("枚举设备目录") {
            if (id !in deviceIds()) throw SyncFailure("设备列表中找不到本机目录")
        }
        val probe = directory.child("timetracker-probe-${UUID.randomUUID()}.json")
        try {
            val initial = """{"probe":1}""".toByteArray()
            val replacement = """{"probe":2}""".toByteArray()
            if (versionedUploads) {
                val next = directory.child("timetracker-probe-${UUID.randomUUID()}.json")
                try {
                    probeStep("发布并核对第一个版本") { putAndCheck(probe, initial) }
                    probeStep("发布并核对新版本") { putAndCheck(next, replacement) }
                    probeStep("枚举已发布文件") {
                        if (!filesIn(directory).containsAll(listOf(probe, next))) {
                            throw SyncFailure("设备目录中找不到刚发布的探测文件")
                        }
                    }
                    probeStep("确认旧版本仍可读取") { checkProbe(probe, initial) }
                } finally {
                    removeTemporary(next)
                }
            } else {
                probeStep("发布新文件") { publish(probe, initial) }
                probeStep("读取新文件") { checkProbe(probe, initial) }
                probeStep("覆盖已有文件") { publish(probe, replacement) }
                probeStep("读取覆盖后的文件") { checkProbe(probe, replacement) }
            }
        } finally {
            removeTemporary(probe)
        }
    }

    private fun checkProbe(url: HttpUrl, expected: ByteArray) {
        if (!get(url).contentEquals(expected)) throw SyncFailure("读回的内容与写入内容不一致")
    }

    private inline fun <T> probeStep(step: String, operation: () -> T): T = try {
        operation()
    } catch (failure: SyncFailure) {
        throw SyncFailure("测试连接 · $step：${failure.message}")
    }

    private fun prepareDeviceDirectory(id: String): HttpUrl {
        require(deviceIdPattern.matches(id))
        ensureCollection(devices)
        val directory = devices.child(id, "")
        ensureCollection(directory)
        return directory
    }

    fun upload(id: String, bytes: ByteArray, beforePublish: () -> Unit) {
        val directory = prepareDeviceDirectory(id)
        if (versionedUploads) {
            val existing = revisions(directory)
            val now = Instant.now().toEpochMilli()
            val latest = existing.firstOrNull()?.pathSegments?.last()?.substring(6, 25)?.toLongOrNull()
            val timestamp = if (latest != null && latest in now until Long.MAX_VALUE) latest + 1 else now
            val name = "usage-${timestamp.toString().padStart(19, '0')}-${UUID.randomUUID()}-${digest(bytes)}.json"
            beforePublish()
            putAndCheck(directory.child(name), bytes)
            if (existing.size > 1) pruneRevisions(existing, id)
        } else {
            publish(directory.child("usage.json"), bytes, beforePublish)
        }
    }

    fun deviceIds(): List<String> {
        val entries = properties(devices, 1, allowMissing = true) ?: run {
            checkCollection(collection)
            return emptyList()
        }
        if (entries.none { (url, isCollection) -> isCollection && samePath(url, devices) }) {
            throw SyncFailure("PROPFIND did not return the devices collection")
        }
        val parent = devices.pathSegments.dropLast(1)
        return entries.mapNotNull { (url, isCollection) ->
            val path = url.pathSegments.let { if (it.last().isEmpty()) it.dropLast(1) else it }
            val id = path.lastOrNull() ?: return@mapNotNull null
            if (isCollection && path.dropLast(1) == parent && deviceIdPattern.matches(id)) id else null
        }.distinct().sorted()
    }

    fun download(id: String): ByteArray {
        require(deviceIdPattern.matches(id))
        val directory = devices.child(id, "")
        if (!versionedUploads) return get(directory.child("usage.json"))
        val versions = revisions(directory)
        var failure: SyncFailure? = null
        for (revision in versions) {
            try {
                return readRevision(revision, id)
            } catch (error: SyncFailure) {
                if (failure == null) failure = error
            }
        }
        return try {
            get(directory.child("usage.json"))
        } catch (error: SyncFailure) {
            throw failure ?: error
        }
    }

    private fun readRevision(revision: HttpUrl, id: String): ByteArray {
        val bytes = get(revision)
        val expected = revision.pathSegments.last().substringAfterLast('-').removeSuffix(".json")
        if (digest(bytes) != expected) throw SyncFailure("Snapshot revision checksum mismatch")
        SnapshotJson.decode(bytes, id)
        return bytes
    }

    private fun pruneRevisions(existing: List<HttpUrl>, id: String) {
        // Retain a verified previous snapshot. If it cannot be identified, leave the history in place.
        val previous = existing.firstOrNull {
            try {
                readRevision(it, id)
                true
            } catch (_: SyncFailure) {
                false
            }
        } ?: return
        existing.filterNot { it == previous }.forEach(::removeTemporary)
    }

    private fun revisions(directory: HttpUrl): List<HttpUrl> = filesIn(directory)
        .filter { REVISION.matches(it.pathSegments.last()) }
        .sortedByDescending { it.pathSegments.last() }

    private fun filesIn(directory: HttpUrl): List<HttpUrl> {
        val parent = directory.pathSegments.dropLast(1)
        return properties(directory, 1).mapNotNull { (url, isCollection) ->
            url.takeIf { !isCollection && it.pathSegments.dropLast(1) == parent }
        }.distinct()
    }

    private fun putAndCheck(url: HttpUrl, bytes: ByteArray) {
        putNew(url, bytes)
        checkProbe(url, bytes)
    }

    private fun putNew(url: HttpUrl, bytes: ByteArray) {
        request("PUT", url, bytes.toRequestBody(JSON), mapOf("If-None-Match" to "*")) {
            it.expect("PUT new file", 200, 201, 204)
        }
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun ensureCollection(url: HttpUrl) {
        request("MKCOL", url) { response ->
            if (response.code != 405) {
                response.expect("MKCOL", 201)
                return
            }
        }
        // Some servers report 405 for both an existing collection and an existing file.
        checkCollection(url)
    }

    private fun checkCollection(url: HttpUrl) {
        if (properties(url, 0).none { (href, isCollection) ->
                isCollection && samePath(href, url)
            }
        ) throw SyncFailure("PROPFIND did not confirm the requested collection")
    }

    private fun publish(
        destination: HttpUrl,
        bytes: ByteArray,
        beforePublish: () -> Unit = {},
    ) {
        val temporary = destination.newBuilder()
            .setPathSegment(destination.pathSegments.lastIndex, ".timetracker-upload-${UUID.randomUUID()}")
            .build()
        var published = false
        try {
            request("PUT", temporary, bytes.toRequestBody(JSON), mapOf("If-None-Match" to "*")) {
                it.expect("PUT temporary file", 201, 204)
            }
            beforePublish()
            request("MOVE", temporary, headers = mapOf("Destination" to destination.toString(), "Overwrite" to "T")) {
                it.expect("MOVE publish", 201, 204)
            }
            published = true
        } finally {
            if (!published) removeTemporary(temporary)
        }
    }

    private fun removeTemporary(url: HttpUrl) {
        try {
            request("DELETE", url) { it.expect("DELETE temporary file", 200, 204, 404) }
        } catch (_: SyncFailure) {
            // An interrupted transfer may leave an unreferenced temporary file.
        }
    }

    private fun get(url: HttpUrl): ByteArray = request("GET", url) {
        it.expect("GET usage snapshot", 200)
        it.readLimited(MAX_SNAPSHOT_BYTES)
    }

    private fun properties(url: HttpUrl, depth: Int): List<Pair<HttpUrl, Boolean>> =
        checkNotNull(properties(url, depth, allowMissing = false))

    private fun properties(url: HttpUrl, depth: Int, allowMissing: Boolean): List<Pair<HttpUrl, Boolean>>? =
        request("PROPFIND", url, PROPERTIES, mapOf("Depth" to depth.toString())) {
            if (allowMissing && it.code == 404) return@request null
            it.expect("PROPFIND", 207)
            parseProperties(url, it.readLimited(2 * 1024 * 1024))
        }

    private fun parseProperties(url: HttpUrl, bytes: ByteArray): List<Pair<HttpUrl, Boolean>> {
        try {
            val xml = decodeUtf8(bytes).removePrefix("\uFEFF")
            require("<!DOCTYPE" !in xml)
            val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> throw SyncFailure("External WebDAV XML entity") }
            builder.setErrorHandler(DefaultHandler())
            val root = builder.parse(InputSource(xml.reader())).documentElement
            require(root.namespaceURI == "DAV:" && root.localName == "multistatus")
            return root.children("response").mapNotNull { response ->
                val value = response.children("href").singleOrNull()?.textContent?.trim() ?: return@mapNotNull null
                val href = url.resolve(value) ?: return@mapNotNull null
                if (href.scheme != url.scheme || href.host != url.host || href.port != url.port ||
                    href.query != null || href.fragment != null || href.username.isNotEmpty() || href.password.isNotEmpty()
                ) return@mapNotNull null
                val type = response.children("propstat").filter {
                    it.children("status").any { status -> status.textContent.trim().split(' ').getOrNull(1) == "200" }
                }.flatMap { it.children("prop") }.flatMap { it.children("resourcetype") }
                href to type.any { it.children("collection").isNotEmpty() }
            }
        } catch (_: Exception) {
            throw SyncFailure("Invalid WebDAV PROPFIND response")
        }
    }

    private inline fun <T> request(
        method: String,
        url: HttpUrl,
        body: RequestBody? = null,
        headers: Map<String, String> = emptyMap(),
        result: (Response) -> T,
    ): T {
        val request = Request.Builder().url(url).method(method, body).header("Authorization", authorization)
        headers.forEach { (key, value) -> request.header(key, value) }
        try {
            HTTP.newCall(request.build()).execute().use { return result(it) }
        } catch (_: SocketTimeoutException) {
            throw SyncFailure("$method timed out")
        } catch (_: IOException) {
            throw SyncFailure("$method network or TLS error")
        }
    }

    private fun Response.expect(operation: String, vararg accepted: Int) {
        if (code !in accepted) throw SyncFailure("$operation: HTTP $code")
    }

    private fun Response.readLimited(limit: Int): ByteArray {
        val source = body?.source() ?: throw SyncFailure("Missing WebDAV response body")
        if (source.request(limit.toLong() + 1)) throw SyncFailure("WebDAV response exceeds size limit")
        return source.readByteArray()
    }

    private fun Element.children(name: String): List<Element> = (0 until childNodes.length).mapNotNull {
        (childNodes.item(it) as? Element)?.takeIf { child -> child.namespaceURI == "DAV:" && child.localName == name }
    }

    private fun HttpUrl.child(vararg segments: String): HttpUrl =
        newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    private fun samePath(left: HttpUrl, right: HttpUrl): Boolean =
        left.encodedPath.trimEnd('/').equals(right.encodedPath.trimEnd('/'))

    private companion object {
        val HTTP = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
        val JSON = "application/json".toMediaType()
        val REVISION = Regex("usage-[0-9]{19}-${deviceIdPattern.pattern}-[0-9a-f]{64}\\.json")
        val PROPERTIES = """<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""
            .toRequestBody("application/xml; charset=utf-8".toMediaType())
    }
}
