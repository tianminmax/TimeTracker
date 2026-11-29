package app.timetracker.plugins.webdav

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivityReader
import app.timetracker.core.ActivitySource
import app.timetracker.core.PLUGIN_API_VERSION
import app.timetracker.core.PluginContext
import app.timetracker.core.PluginInfo
import app.timetracker.core.SyncedDevice
import app.timetracker.core.SyncedActivityReader
import app.timetracker.core.TimeTrackerPlugin
import java.net.InetAddress
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebDavSyncTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun windowsVersionedSnapshotReplacesDeviceCacheOnRepeatedPull() = runBlocking {
        // This JSON is emitted by aw-timetracker-sync's Windows test executable.
        val bytes = checkNotNull(javaClass.getResourceAsStream("/windows-snapshot.json")).use { it.readBytes() }
        TestDav().use { server ->
            val id = "6df27da2-8e76-40e9-86b7-cf327b11e450"
            val dav = server.client(versionedUploads = true)
            val cache = SnapshotCache(folder.newFolder())
            val reader: SyncedActivityReader = cache
            val sync = Sync(dav, cache)
            repeat(2) {
                dav.upload(id, bytes) {}
                assertEquals(PullResult(1, emptyMap()), sync.pull())
                val device = reader.devices().single()
                assertEquals(id, device.id)
                assertEquals("Desktop", device.displayName)
                val records = reader.read(id, device.coverage)
                assertEquals(listOf("193:1", "193:3"), records.sortedBy { it.start }.map { it.sourceRecordId })
                assertEquals(setOf("code.exe"), records.map { it.subjectKey }.toSet())
                assertEquals(20L, records.sumOf { it.end.epochSecond - it.start.epochSecond })
            }
        }
    }

    @Test
    fun twoDevicesReplaceSnapshotsAndKeepLastGoodDataOnFailures() = runBlocking {
        TestDav().use { server ->
            val dav = server.client()
            val idA = UUID.randomUUID().toString()
            dav.testConnection(idA)
            assertTrue(server.files.isEmpty())
            val cacheA = SnapshotCache(folder.newFolder())
            val cacheB = SnapshotCache(folder.newFolder())
            val a = Sync(dav, cacheA)
            val b = Sync(dav, cacheB)
            val idB = UUID.randomUUID().toString()
            val pathA = "/sync%20space/devices/$idA/usage.json"
            val pathB = "/sync%20space/devices/$idB/usage.json"
            val now = Instant.parse("2026-11-28T13:00:00Z")
            val range = ActivityRange(now.minusSeconds(60), now)
            val queriedRange = ActivityRange(range.start.plusSeconds(2), now)
            val analysis = TestAnalysis()
            val source = ActivitySource("local-source-not-exported", "foreground")
            var duration = 10L
            fun context(cache: SnapshotCache) = PluginContext(object : ActivityReader {
                override suspend fun read(source: ActivitySource, range: ActivityRange): List<ActivityInterval> {
                    assertEquals(now.minusSeconds(30 * 86400), range.start)
                    assertEquals(now, range.end)
                    val start = now.minusSeconds(60)
                    return listOf(ActivityInterval(source, "session-1", "app", "App", start, start.plusSeconds(duration)))
                }
            }, source, queriedRange, cache)

            a.upload(context(cacheA), idA, "A", now)
            b.upload(context(cacheB), idB, "B", now)
            assertEquals(setOf(pathA, pathB), server.files.keys)
            val originalA = server.files.getValue(pathA)
            val originalB = server.files.getValue(pathB)
            assertTrue("local-source-not-exported" !in originalA.decodeToString())
            repeat(2) {
                assertEquals(PullResult(2, emptyMap()), a.pull())
                assertEquals("8,8", analysis.run(context(cacheA)))
                assertEquals(1, cacheA.read(idA, range).size)
                assertEquals(1, cacheA.read(idB, range).size)
            }
            assertEquals(PullResult(2, emptyMap()), b.pull())
            assertEquals("8,8", analysis.run(context(cacheB)))

            duration = 20
            server.failMethod = "PUT"
            assertEquals("PUT temporary file: HTTP 507", uploadFailure(a, context(cacheA), idA, now))
            assertArrayEquals(originalA, server.files.getValue(pathA))
            server.failMethod = "MOVE"
            assertEquals("MOVE publish: HTTP 507", uploadFailure(a, context(cacheA), idA, now))
            assertArrayEquals(originalA, server.files.getValue(pathA))
            server.failMethod = null
            a.upload(context(cacheA), idA, "Renamed A", now)
            assertEquals(setOf(pathA, pathB), server.files.keys)
            assertArrayEquals(originalB, server.files.getValue(pathB))

            for ((broken, error) in listOf(
                "broken".toByteArray() to "Invalid snapshot",
                originalB.decodeToString().replace("\"version\":1", "\"version\":2").toByteArray() to "Unsupported",
                originalA to "does not match",
                null to "HTTP 404",
            )) {
                if (broken == null) server.files.remove(pathB) else server.files[pathB] = broken
                val result = a.pull()
                assertEquals(1, result.saved)
                assertEquals(setOf(idB), result.failures.keys)
                assertTrue(result.failures.getValue(idB).contains(error))
                assertEquals("8,18", analysis.run(context(cacheA)))
                assertEquals("Renamed A", cacheA.devices().single { it.id == idA }.displayName)
                assertEquals(idA, cacheA.read(idA, range).single().source.deviceId)
            }

            val unauthorized = Sync(server.client(UUID.randomUUID().toString()), cacheA)
            assertEquals("PROPFIND: HTTP 401", runCatching { unauthorized.pull() }.exceptionOrNull()?.message)
            assertEquals("8,18", analysis.run(context(cacheA)))
            server.stop()
            assertTrue(runCatching { a.pull() }.exceptionOrNull() is SyncFailure)
            assertEquals("8,18", analysis.run(context(cacheA)))
            assertEquals(20L, context(cacheA).activities.read(source, ActivityRange(now.minusSeconds(30 * 86400), now))
                .single().duration.seconds)
        }
    }

    @Test
    fun testsInsideDeviceDirectoryAndIdentifiesTheFailedMove() {
        TestDav().use { server ->
            val id = UUID.randomUUID().toString()
            val dav = server.client()
            val data = """{"snapshot":"original"}""".toByteArray()
            dav.upload(id, data) {}
            val snapshotPath = "/sync%20space/devices/$id/usage.json"
            dav.testConnection(id)
            assertEquals(setOf(snapshotPath), server.files.keys)

            for ((overwrite, step) in listOf(false to "发布新文件", true to "覆盖已有文件")) {
                server.rejectMoveWhenTargetExists = overwrite
                val failure = assertThrows(SyncFailure::class.java) { dav.testConnection(id) }
                assertEquals("测试连接 · $step：MOVE publish: HTTP 409", failure.message)
                assertEquals(setOf(snapshotPath), server.files.keys)
                assertArrayEquals(data, server.files.getValue(snapshotPath))
            }

            val failure = assertThrows(SyncFailure::class.java) {
                dav.upload(id, """{"snapshot":"replacement"}""".toByteArray()) {}
            }
            assertEquals("MOVE publish: HTTP 409", failure.message)
            assertEquals(setOf(snapshotPath), server.files.keys)
            assertArrayEquals(data, dav.download(id))
        }
    }

    @Test
    fun nutstorePublishesAndReadsNewVersionsWithoutMove() = runBlocking {
        TestDav().use { server ->
            val id = UUID.randomUUID().toString()
            val legacy = server.client()
            val dav = server.client(versionedUploads = true)
            val coverage = ActivityRange(Instant.EPOCH, Instant.EPOCH.plusSeconds(10))
            fun bytes(name: String, end: Long) = SnapshotJson.encode(
                Snapshot(SyncedDevice(id, name, coverage.copy(end = Instant.EPOCH.plusSeconds(end))), emptyList())
            )
            val original = bytes("Legacy", 10)
            val first = bytes("First revision", 20)
            val second = bytes("Second revision", 30)
            legacy.upload(id, original) {}
            server.failMove = true
            dav.testConnection(id)
            assertArrayEquals(original, dav.download(id))
            dav.upload(id, first) {}
            dav.upload(id, second) {}
            assertArrayEquals(second, dav.download(id))

            val cache = SnapshotCache(folder.newFolder())
            val sync = Sync(dav, cache)
            assertEquals(1, sync.pull().saved)
            server.interruptRevisionPut = true
            assertThrows(SyncFailure::class.java) { dav.upload(id, bytes("Interrupted", 40)) {} }
            assertArrayEquals(second, dav.download(id))

            val latest = server.files.entries.single { it.value.contentEquals(second) }
            server.files[latest.key] = "corrupt".toByteArray()
            assertArrayEquals(first, dav.download(id))
            val result = sync.pull()
            assertEquals(0, result.saved)
            assertTrue(result.failures.getValue(id).contains("newer local snapshot kept"))
            assertEquals("Second revision", cache.devices().single().displayName)
            server.interruptRevisionPut = false
            val third = bytes("Third revision", 50)
            dav.upload(id, third) {}
            assertArrayEquals(third, dav.download(id))
            assertArrayEquals(original, legacy.download(id))
            assertEquals(3, server.files.size)
            assertTrue(server.files.values.any { it.contentEquals(first) })
        }
    }

    @Test
    fun automaticSyncPullsAfterUploadAndAfterAnUploadFailure() = runBlocking {
        TestDav().use { server ->
            val id = UUID.randomUUID().toString()
            val cache = SnapshotCache(folder.newFolder())
            val sync = Sync(server.client(), cache)
            val source = ActivitySource("local", "foreground")
            val now = Instant.parse("2026-11-28T13:00:00Z")
            val range = ActivityRange(now.minusSeconds(60), now)
            val context = PluginContext(object : ActivityReader {
                override suspend fun read(source: ActivitySource, range: ActivityRange) = emptyList<ActivityInterval>()
            }, source, range)

            val success = sync.uploadThenPull { sync.upload(context, id, "Original", now) }
            assertTrue(success.upload.isSuccess)
            assertEquals(PullResult(1, emptyMap()), success.pull.getOrThrow())
            assertEquals("Original", cache.devices().single().displayName)

            server.failMove = true
            val failed = sync.uploadThenPull { sync.upload(context, id, "Failed update", now.plusSeconds(1)) }
            assertTrue(failed.upload.isFailure)
            assertEquals(PullResult(1, emptyMap()), failed.pull.getOrThrow())
            assertEquals("Original", cache.devices().single().displayName)

            val skipped = sync.uploadThenPull { null }
            assertEquals(null, skipped.upload.getOrThrow())
            assertEquals(PullResult(1, emptyMap()), skipped.pull.getOrThrow())
        }
    }

    @Test
    fun checksConfigurationAndRejectsUnsafeXml() {
        assertThrows(SyncFailure::class.java) {
            DavSettings("http://example.test", "", UUID.randomUUID().toString(), UUID.randomUUID().toString()).collection()
        }
        TestDav().use { server ->
            server.injectDoctype = true
            val failure = assertThrows(SyncFailure::class.java) {
                server.client().testConnection(UUID.randomUUID().toString())
            }
            assertEquals("测试连接 · 枚举设备目录：Invalid WebDAV PROPFIND response", failure.message)
        }
    }

    private suspend fun uploadFailure(sync: Sync, context: PluginContext, id: String, now: Instant): String? =
        runCatching { sync.upload(context, id, "Renamed A", now) }.exceptionOrNull()?.message
}

private class TestAnalysis : TimeTrackerPlugin {
    override val info = PluginInfo("test-analysis", "Test analysis", PLUGIN_API_VERSION, requiresUsageAccess = false)

    override suspend fun run(context: PluginContext): String {
        val reader = requireNotNull(context.syncedActivities)
        return reader.devices().map { device ->
            reader.read(device.id, context.range).single().duration.seconds
        }.sorted().joinToString(",")
    }
}

private class TestDav : AutoCloseable {
    private val account = UUID.randomUUID().toString()
    private val password = UUID.randomUUID().toString()
    private val credentials = Credentials.basic(account, password)
    private val server = MockWebServer()
    private val collections = linkedSetOf("/sync%20space/")
    val files = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    @Volatile var failMethod: String? = null
    @Volatile var failMove = false
    @Volatile var interruptRevisionPut = false
    @Volatile var rejectMoveWhenTargetExists: Boolean? = null
    @Volatile var injectDoctype = false
    private var stopped = false

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = handle(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    fun client(secret: String = password, versionedUploads: Boolean = false): WebDavClient {
        val settings = DavSettings(server.url("/").toString(), "sync space", account, secret)
        return WebDavClient(settings.collection(httpsOnly = false), settings, versionedUploads)
    }

    @Synchronized
    private fun handle(request: RecordedRequest): MockResponse {
        val path = checkNotNull(request.requestUrl).encodedPath
        val method = request.method
        val body = request.body.readByteArray()
        if (request.getHeader("Authorization") != credentials) return respond(401)
        if (method == failMethod) return respond(507)
        return when (method) {
            "MKCOL" -> respond(when {
                path in collections -> 405
                parent(path) !in collections -> 409
                else -> { collections.add(path); 201 }
            })
            "PROPFIND" -> {
                if (path !in collections) return respond(404)
                val depth = request.getHeader("Depth")
                val children = if (depth == "1") (collections + files.keys).filter { parent(it) == path } else emptyList()
                val paths = listOf(path) + children
                val responses = paths.joinToString("") {
                    val type = if (it in collections) "<d:collection/>" else ""
                    """<d:response><d:href>$it</d:href><d:propstat><d:prop><d:resourcetype>$type</d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
                }
                val prefix = if (injectDoctype) "<!DOCTYPE ignored>" else ""
                respond(207, """$prefix<d:multistatus xmlns:d="DAV:">$responses</d:multistatus>""".toByteArray())
            }
            "PUT" -> respond(when {
                parent(path) !in collections -> 409
                interruptRevisionPut && path.substringAfterLast('/').startsWith("usage-") -> {
                    files[path] = body.copyOf(body.size / 2)
                    507
                }
                request.getHeader("If-None-Match") != "*" || files.putIfAbsent(path, body) != null -> 412
                else -> 201
            })
            "MOVE" -> {
                if (failMove) return respond(409)
                val destination = request.getHeader("Destination")?.let { java.net.URI(it) }
                val newPath = destination?.rawPath ?: return respond(400)
                if (destination.authority != request.getHeader("Host") ||
                    request.getHeader("Overwrite") != "T" || parent(newPath) != parent(path)
                ) return respond(409)
                // This service rejects publish targets directly under devices/ and targets without .json.
                if (!newPath.endsWith(".json") || parent(newPath).trimEnd('/').endsWith("/devices")) {
                    return respond(409)
                }
                if (rejectMoveWhenTargetExists == files.containsKey(newPath)) return respond(409)
                val bytes = files.remove(path) ?: return respond(404)
                val previous = files.put(newPath, bytes)
                respond(if (previous == null) 201 else 204)
            }
            "GET" -> files[path]?.let { respond(200, it) } ?: respond(404)
            "DELETE" -> respond(if (files.remove(path) == null) 404 else 204)
            else -> respond(405)
        }
    }

    private fun parent(path: String) = path.trimEnd('/').substringBeforeLast('/') + "/"

    private fun respond(code: Int, bytes: ByteArray? = null) = MockResponse().setResponseCode(code).apply {
        if (bytes != null) setBody(Buffer().write(bytes))
    }

    fun stop() {
        if (!stopped) server.shutdown()
        stopped = true
    }

    override fun close() = stop()
}
