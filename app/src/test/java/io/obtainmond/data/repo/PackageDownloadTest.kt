package io.obtainmond.data.repo

import io.obtainmond.data.model.TrackedApp
import io.obtainmond.rust.ApkCandidateDto
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CancellationException

class PackageDownloadTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()
    private val url = "https://downloads.example.org/app.apk?token=a%2Fb".toHttpUrl()

    @Test
    fun matchesOnlyCurrentSourceAssetsIncludingLegacyDefault() {
        val selected = url.toString()
        val bundle = "https://cdn.example.org/other.apks"
        val app = TrackedApp(
            id = "org.example.app",
            name = "Example",
            url = "https://example.org/releases",
            matchedApkUrl = selected,
            matchedApkName = "app.apk",
            availableApks = listOf(ApkCandidateDto(name = "other.apks", url = bundle))
        )
        assertEquals("app.apk", resolveSelectedAssetName(app, selected))
        assertEquals("other.apks", resolveSelectedAssetName(app, bundle))
        assertNull(resolveSelectedAssetName(app, selected + "&other=1"))
        assertNull(resolveSelectedAssetName(app, ""))
    }

    @Test
    fun writesCompleteResponseAndKeepsTheOriginalRequestQuery() {
        val bytes = byteArrayOf(80, 75, 3, 4, 42, 43)
        val destination = temporaryFolder.newFile()
        response(200, bytes.toResponseBody()).use { downloaded ->
            writePackageDownload(downloaded, destination) { }
            assertEquals("token=a%2Fb", downloaded.request.url.encodedQuery)
        }
        assertArrayEquals(bytes, destination.readBytes())
    }

    @Test
    fun digestAndStrongEtagAreValidated() {
        response(200, "abc".toResponseBody()).use {
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hashPackageResponse(it) { })
        }
        assertNull(strongEntityTag("W/\"abc\""))
        assertEquals("\"abc\"", strongEntityTag("\"abc\""))
    }

    @Test(expected = IOException::class)
    fun rejectsPartialHttpResponseBeforeWriting() {
        response(206, byteArrayOf(1).toResponseBody()).use {
            writePackageDownload(it, temporaryFolder.newFile()) { }
        }
    }

    @Test(expected = IOException::class)
    fun rejectsTruncatedResponse() {
        val body = object : ResponseBody() {
            private val buffer = Buffer().write(byteArrayOf(1, 2))
            override fun contentLength(): Long = 3
            override fun contentType(): MediaType? = null
            override fun source() = buffer
        }
        response(200, body).use {
            writePackageDownload(it, temporaryFolder.newFile()) { }
        }
    }

    @Test(expected = CancellationException::class)
    fun checksForCancellationWhileCopying() {
        response(200, byteArrayOf(1).toResponseBody()).use {
            writePackageDownload(it, temporaryFolder.newFile()) { throw CancellationException() }
        }
    }

    private fun response(code: Int, body: ResponseBody): Response =
        Response.Builder()
            .request(Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Test response")
            .body(body)
            .build()
}
