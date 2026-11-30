package com.mewbox.tv.api.sync

import com.mewbox.tv.bean.WebDavConfig
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WebDavSyncStorageTest {

    private fun testConfig(server: MockWebServer, remoteDir: String = "/MewBox"): WebDavConfig =
        WebDavConfig(
            enabled = true,
            serverUrl = server.url("/dav/").toString(),
            username = "user@nutstore.com",
            password = "app-specific-password",
            remoteDir = remoteDir,
        )

    @Test
    fun ensureDirectory_neverSendsMkcolToDavRootAndTreats405AsReady() = runBlocking {
        val server = MockWebServer()
        // 1. /dav/MewBox/ 返回 405（坚果云已存在目录常见响应）
        server.enqueue(MockResponse().setResponseCode(405))
        // 2. /dav/MewBox/backups/ 返回 201 Created
        server.enqueue(MockResponse().setResponseCode(201))
        server.start()
        try {
            val storage = WebDavSyncStorage(OkHttpClient())
            storage.ensureDirectory(testConfig(server), "backups")

            val req1 = server.takeRequest()
            val req2 = server.takeRequest()
            assertEquals("MKCOL", req1.method)
            assertEquals("/dav/MewBox/", req1.path)
            assertEquals("MKCOL", req2.method)
            assertEquals("/dav/MewBox/backups/", req2.path)
            assertTrue("必须使用 UTF-8 Basic Auth", req1.getHeader("Authorization").orEmpty().startsWith("Basic "))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testConnection_propfind404CreatesSubdirAndRunsReadWriteProbe() = runBlocking {
        val server = MockWebServer()
        // 1. PROPFIND /dav/MewBox/ -> 404
        server.enqueue(MockResponse().setResponseCode(404))
        // 2. MKCOL /dav/MewBox/ -> 201
        server.enqueue(MockResponse().setResponseCode(201))
        // 3. PUT /dav/MewBox/.mewbox_probe -> 201
        server.enqueue(MockResponse().setResponseCode(201))
        // 4. DELETE /dav/MewBox/.mewbox_probe -> 204
        server.enqueue(MockResponse().setResponseCode(204))
        server.start()
        try {
            val storage = WebDavSyncStorage(OkHttpClient())
            val res = storage.testConnection(testConfig(server))
            assertTrue(res.isSuccess)
            assertTrue(res.getOrNull().orEmpty().contains("连接成功"))

            val r1 = server.takeRequest()
            val r2 = server.takeRequest()
            val r3 = server.takeRequest()
            val r4 = server.takeRequest()
            assertEquals("PROPFIND", r1.method)
            assertEquals("/dav/MewBox/", r1.path)
            assertEquals("0", r1.getHeader("Depth"))
            assertEquals("MKCOL", r2.method)
            assertEquals("/dav/MewBox/", r2.path)
            assertEquals("PUT", r3.method)
            assertEquals("/dav/MewBox/.mewbox_probe", r3.path)
            assertEquals("DELETE", r4.method)
            assertEquals("/dav/MewBox/.mewbox_probe", r4.path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testConnection_detectsReadOnly403AndAuth401() = runBlocking {
        val server = MockWebServer()
        // Case A: 只读账号 PROPFIND 207，但 PUT 探针返回 403
        server.enqueue(MockResponse().setResponseCode(207).setBody("<d:multistatus/>"))
        server.enqueue(MockResponse().setResponseCode(403))
        // Case B: 密码错误 PROPFIND 返回 401
        server.enqueue(MockResponse().setResponseCode(401))
        server.start()
        try {
            val storage = WebDavSyncStorage(OkHttpClient())
            val readOnlyRes = storage.testConnection(testConfig(server))
            assertTrue(readOnlyRes.isFailure)
            assertTrue(readOnlyRes.exceptionOrNull() is RemoteStorageException.ReadOnlyException)

            val authRes = storage.testConnection(testConfig(server))
            assertTrue(authRes.isFailure)
            assertTrue(authRes.exceptionOrNull() is RemoteStorageException.AuthException)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchFile_handles304NotModifiedAnd429RetryAfter() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(304).addHeader("ETag", "\"etag-1\""))
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "180"))
        server.start()
        try {
            val storage = WebDavSyncStorage(OkHttpClient())
            val cfg = testConfig(server)

            val notModified = storage.fetchFile(cfg, "archive.json", ifNoneMatch = "\"etag-1\"")
            assertEquals(RemoteFetchResult.NotModified("\"etag-1\""), notModified)
            val req1 = server.takeRequest()
            assertEquals("\"etag-1\"", req1.getHeader("If-None-Match"))

            try {
                storage.fetchFile(cfg, "archive.json", ifNoneMatch = null)
                fail("Expected RateLimitException")
            } catch (e: RemoteStorageException.RateLimitException) {
                assertEquals(429, e.statusCode)
                assertEquals(180L, e.retryAfterSeconds)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun putFile_returns409ConflictAnd412PreconditionFailed() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setResponseCode(412))
        server.enqueue(MockResponse().setResponseCode(201).addHeader("ETag", "\"etag-2\""))
        server.start()
        try {
            val storage = WebDavSyncStorage(OkHttpClient())
            val cfg = testConfig(server)

            assertEquals(
                RemotePutResult.Conflict,
                storage.putFile(cfg, "archive.json", "{}", ifMatch = null),
            )
            assertEquals(
                RemotePutResult.PreconditionFailed,
                storage.putFile(cfg, "archive.json", "{}", ifMatch = "\"old-etag\""),
            )
            val success = storage.putFile(cfg, "archive.json", "{}", ifMatch = "\"fresh-etag\"")
            assertEquals(RemotePutResult.Success("\"etag-2\""), success)

            val req2 = server.takeRequest() // 409 req
            val req3 = server.takeRequest() // 412 req
            assertFalse(req2.getHeader("Authorization").isNullOrBlank())
            assertEquals("\"old-etag\"", req3.getHeader("If-Match"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun listFiles_parsesPropfindResponseCorrectly() = runBlocking {
        val server = MockWebServer()
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/dav/MewBox/backups/</d:href></d:response>
              <d:response><d:href>/dav/MewBox/backups/2026-10.json</d:href></d:response>
              <d:response><d:href>/dav/MewBox/backups/2026-11.json</d:href></d:response>
            </d:multistatus>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(207).setBody(xml))
        server.start()
        try {
            val storage = WebDavSyncStorage(OkHttpClient())
            val files = storage.listFiles(testConfig(server), "backups")
            assertEquals(listOf("2026-10.json", "2026-11.json"), files)
        } finally {
            server.shutdown()
        }
    }
}
