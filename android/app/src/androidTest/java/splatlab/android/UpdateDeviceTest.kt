package splatlab.android

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class UpdateDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val hash = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val url = "https://github.com/jazzonaut/splatlab/releases/download/v1/splatlab-123.apk"
    private val metadata = """{"assets":[{"name":"notes.txt"},{"name":"splatlab-123.apk",
        "browser_download_url":"$url","size":3,"digest":"$hash"}]}"""

    @Test fun requiresStableReleaseAndTrustedAsset() {
        assertEquals(Release(123,url,3,hash),parseRelease(JSONObject(metadata)))
        for (invalid in listOf(metadata.replace("github.com","example.org"),metadata.replace(hash,""),
            metadata.replace("123.apk","0.apk"),JSONObject(metadata).put("prerelease",true).toString())) {
            assertTrue(runCatching { parseRelease(JSONObject(invalid)) }.isFailure)
        }
    }

    @Test fun rejectsTruncatedOversizedAndCorruptUpdates() {
        val temp = File.createTempFile("update",".apk",context.cacheDir)
        try {
            fun copy(body: String) = copyVerified(body.byteInputStream(),temp,parseRelease(JSONObject(metadata))) {}
            copy("abc")
            assertEquals("abc",temp.readText())
            for (invalid in listOf("ab","abcd","xyz")) {
                assertTrue(runCatching { copy(invalid) }.exceptionOrNull() is IllegalArgumentException)
            }
        } finally { temp.delete() }
    }

    @Test fun rejectsReinstallAndDifferentPackage() {
        val test = InstrumentationRegistry.getInstrumentation().context
        for (source in listOf(context,test)) {
            val result = runCatching {
                verifyPackage(context.packageManager,context.packageName,File(source.applicationInfo.sourceDir),BuildConfig.VERSION_CODE)
            }
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
