package io.obtainmond.data.repo

import io.obtainmond.data.model.TrackedApp
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection.HTTP_OK

private const val MAX_PACKAGE_BYTES = 3L * 1024L * 1024L * 1024L

internal fun resolveSelectedAssetName(app: TrackedApp, url: String): String? {
    if (url.isBlank()) return null
    return if (url == app.matchedApkUrl) {
        app.matchedApkName
    } else {
        app.availableApks.firstOrNull { it.url == url }?.name
    }
}

internal fun writePackageDownload(
    response: Response,
    destination: File,
    checkActive: () -> Unit
) {
    if (response.code != HTTP_OK) {
        throw IOException("Package download failed with HTTP ${response.code}")
    }
    val body = response.body
    val declaredSize = body.contentLength()
    if (declaredSize > MAX_PACKAGE_BYTES) throw IOException("Package exceeds download size limit.")

    var received = 0L
    val buffer = ByteArray(64 * 1024)
    destination.outputStream().use { output ->
        body.byteStream().use { input ->
            while (true) {
                checkActive()
                val read = input.read(buffer)
                if (read < 0) break
                received += read
                if (received > MAX_PACKAGE_BYTES) throw IOException("Package exceeds download size limit.")
                output.write(buffer, 0, read)
            }
        }
    }
    if (received == 0L || (declaredSize >= 0L && received != declaredSize)) {
        throw IOException("Package download is empty or incomplete.")
    }
}
