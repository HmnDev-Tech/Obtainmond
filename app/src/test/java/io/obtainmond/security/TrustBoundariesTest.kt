package io.obtainmond.security

import com.google.crypto.tink.Aead
import com.google.crypto.tink.BinaryKeysetReader
import com.google.crypto.tink.BinaryKeysetWriter
import com.google.crypto.tink.CleartextKeysetHandle
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import io.obtainmond.data.repo.AppRepository
import io.obtainmond.data.repo.loadProtectedKeyset
import okhttp3.MediaType
import okhttp3.ResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import javax.xml.parsers.DocumentBuilderFactory

class TrustBoundariesTest {
    @Test
    fun importedSourcesCannotSupplyLocalInstallStateOrOverrideApiEndpoint() {
        val app = AppRepository.decodeImportedSources(
            """
            [{
              "id":"org.example.app",
              "name":"Example",
              "url":"https://github.com/example/app",
              "apiUrl":"https://other.example/releases.json",
              "matchedApkUrl":"https://other.example/example.apk",
              "pinnedSigningCertSha256":"foreign-pin",
              "installedVersion":"2.1",
              "installedReleaseVersionCode":21,
              "backupApkPath":"/some/path",
              "silentAutoUpdate":true,
              "allowDowngrade":true,
              "trackOnly":true
            }]
            """.trimIndent()
        ).single()

        assertEquals("org.example.app", app.expectedPackageId)
        assertTrue(app.apiUrl.startsWith("https://api.github.com/repos/example/app/"))
        assertEquals("", app.matchedApkUrl)
        assertEquals("", app.pinnedSigningCertSha256)
        assertEquals("", app.installedVersion)
        assertEquals(null, app.installedReleaseVersionCode)
        assertEquals("", app.backupApkPath)
        assertFalse(app.allowDowngrade)
        assertFalse(app.silentAutoUpdate)
        assertTrue(app.trackOnly)
    }

    @Test
    fun legacyImportKeepsSourcesButRejectsCleartextAndCredentialsInUrls() {
        val imported = AppRepository.decodeImportedSources(
            """
            {"apps":[
              {"url":"http://example.org/app.apk"},
              {"url":"https://user:password@example.org/app.apk"},
              {"url":"https://github.com/example/app","installedVersion":"9"}
            ]}
            """.trimIndent()
        ).single()
        assertEquals("https://github.com/example/app", imported.url)
        assertEquals("", imported.installedVersion)
        assertFalse(imported.silentAutoUpdate)
    }

    @Test
    fun metadataLimitAppliesWithoutContentLength() {
        fun body(value: String): ResponseBody = object : ResponseBody() {
            private val buffer = Buffer().writeUtf8(value)
            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = -1
            override fun source() = buffer
        }

        assertEquals("1234", body("1234").use { it.readBoundedMetadata(4) })
        assertThrows(IOException::class.java) {
            body("12345").use { it.readBoundedMetadata(4) }
        }
    }

    @Test
    fun keystoreFailureCannotWriteAnUnprotectedKeyset() {
        AeadConfig.register()
        val output = ByteArrayOutputStream()
        val unavailableMasterKey = object : Aead {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                throw GeneralSecurityException("Keystore unavailable")
            override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray =
                throw GeneralSecurityException("Keystore unavailable")
        }
        assertThrows(GeneralSecurityException::class.java) {
            loadProtectedKeyset(
                { BinaryKeysetReader.withBytes(byteArrayOf()) },
                BinaryKeysetWriter.withOutputStream(output),
                unavailableMasterKey,
                exists = false
            )
        }
        assertEquals(0, output.size())
    }

    @Test
    fun existingPlaintextKeysetIsWrappedBeforeReuse() {
        AeadConfig.register()
        val template = KeyTemplates.get("AES256_GCM")
        val master = KeysetHandle.generateNew(template)
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        val previous = KeysetHandle.generateNew(template)
        val legacy = ByteArrayOutputStream()
        CleartextKeysetHandle.write(previous, BinaryKeysetWriter.withOutputStream(legacy))
        val migrated = ByteArrayOutputStream()

        val handle = loadProtectedKeyset(
            { BinaryKeysetReader.withBytes(legacy.toByteArray()) },
            BinaryKeysetWriter.withOutputStream(migrated),
            master,
            exists = true
        )

        assertTrue(previous.equalsKeyset(handle))
        assertTrue(previous.equalsKeyset(KeysetHandle.read(BinaryKeysetReader.withBytes(migrated.toByteArray()), master)))
    }

    @Test
    fun bootReceiverIsPrivateAndNetworkPolicyDisablesCleartext() {
        val manifest = sequenceOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first(File::isFile)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(manifest)
        val android = "http://schemas.android.com/apk/res/android"
        val receivers = document.getElementsByTagName("receiver")
        val bootReceiver = (0 until receivers.length)
            .map { receivers.item(it) as Element }
            .single { it.getAttributeNS(android, "name") == ".worker.BootAndPackageReceiver" }
        assertEquals("false", bootReceiver.getAttributeNS(android, "exported"))
        val application = document.getElementsByTagName("application").item(0) as Element
        assertEquals("false", application.getAttributeNS(android, "usesCleartextTraffic"))
    }
}
