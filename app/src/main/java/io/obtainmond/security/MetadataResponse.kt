package io.obtainmond.security

import okhttp3.ResponseBody
import java.io.IOException

private const val MAX_METADATA_BYTES = 8L * 1024 * 1024

internal fun ResponseBody.readBoundedMetadata(maxBytes: Long = MAX_METADATA_BYTES): String {
    if (contentLength() > maxBytes || source().request(maxBytes + 1)) {
        throw IOException("Response exceeds the metadata size limit.")
    }
    return string()
}
