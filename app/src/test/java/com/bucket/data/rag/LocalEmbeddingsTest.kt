package com.bucket.data.rag

import com.bucket.chat.Endpoint
import com.bucket.prompt.PromptConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private class FakeNativeEmbeddings(private val abi: String = "arm64-v8a") : NativeEmbeddingsApi {
    var loaded = false
    var modelLoaded: String? = null
    var embedCalls = 0

    override fun getAbi() = abi
    override fun isRuntimeLoaded() = loaded
    override fun loadRuntime(libDir: String) {
        loaded = true
    }

    override fun loadModel(path: String, threads: Int, contextSize: Int): EmbeddingModelInfo {
        modelLoaded = path
        return EmbeddingModelInfo(384, contextSize, "bert 22M Q8_0", "mean")
    }

    override fun embed(texts: Array<String>): Array<DoubleArray> {
        embedCalls++
        return texts.map { t -> doubleArrayOf(t.length.toDouble(), 1.0) }.toTypedArray()
    }

    override fun releaseModel() {
        modelLoaded = null
    }
}

class LocalEmbeddingsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun modelFileSanitizationAndGgufMagic() {
        assertEquals("all-MiniLM.gguf", ModelFiles.modelFileName("/tmp/all-MiniLM"))
        assertEquals("model_name.GGUF", ModelFiles.modelFileName("../model:name.GGUF"))
        assertEquals("24.0 MB", ModelFiles.formatBytes(24L * 1024 * 1024))

        val files = ModelFiles(tmp.root)
        assertNull(files.modelPath("../secret.gguf"))
        assertNull(files.modelPath("a/b.gguf"))

        val valid = tmp.newFile("ok.gguf").apply { writeBytes("GGUF\u0003\u0000\u0000\u0000".toByteArray()) }
        val invalid = tmp.newFile("bad.gguf").apply { writeBytes("NOTG".toByteArray()) }
        assertTrue(ModelFiles.hasGgufMagic(valid))
        assertFalse(ModelFiles.hasGgufMagic(invalid))
    }

    @Test
    fun runtimePackageExportAndInstallRoundTrip() = runBlocking {
        val native = FakeNativeEmbeddings("arm64-v8a")
        val srcFiles = tmp.newFolder("src")
        val dstFiles = tmp.newFolder("dst")
        val srcRuntime = EmbeddingRuntime(srcFiles, native)
        val dir = srcRuntime.runtimeDir().apply { mkdirs() }
        EmbeddingRuntime.LIBS.forEach { File(dir, it).writeBytes("ELF-$it".toByteArray()) }
        assertTrue(srcRuntime.isInstalled())

        val pkgFile = srcRuntime.exportPackage(tmp.newFolder("cache"))
        val pkgBytes = pkgFile.readBytes()
        val parsed = EmbeddingRuntime.readPackage(pkgBytes)
        assertNotNull(parsed)
        assertEquals(1, parsed?.version)
        assertEquals("arm64-v8a", parsed?.abi)

        val dstRuntime = EmbeddingRuntime(dstFiles, native)
        assertFalse(dstRuntime.isInstalled())
        dstRuntime.installFromPackage(pkgBytes)
        assertTrue(dstRuntime.isInstalled())
        assertTrue(native.loaded)

        val wrongAbi = EmbeddingRuntime(tmp.newFolder("x86"), FakeNativeEmbeddings("armeabi-v7a"))
        val err = runCatching { wrongAbi.installFromPackage(pkgBytes) }.exceptionOrNull()
        assertTrue(err?.message?.contains("armeabi-v7a") == true)
    }

    @Test
    fun embedderUsesLocalEmbeddingsAndCaches() = runBlocking {
        val root = tmp.newFolder("app")
        val native = FakeNativeEmbeddings()
        val runtime = EmbeddingRuntime(root, native)
        runtime.runtimeDir().apply { mkdirs() }.let { dir ->
            EmbeddingRuntime.LIBS.forEach { File(dir, it).writeBytes(byteArrayOf(1, 2, 3)) }
        }
        val models = ModelFiles(root)
        models.modelsDir.mkdirs()
        File(models.modelsDir, "mini.gguf").writeBytes("GGUF1234".toByteArray())

        val local = LocalEmbeddings(runtime, models, native)
        val embedder = Embedder(Endpoint(), local)
        val rag = RagConfig(source = "local", localModel = "mini.gguf")
        val cfg = PromptConfig.defaults()

        val first = embedder.embed(listOf("hello", "world"), rag, cfg)
        assertEquals(2, first.size)
        assertArrayEquals(doubleArrayOf(5.0, 1.0), first[0], 0.0001)
        assertEquals(1, native.embedCalls)

        val second = embedder.embed(listOf("hello"), rag, cfg)
        assertArrayEquals(doubleArrayOf(5.0, 1.0), second[0], 0.0001)
        assertEquals(1, native.embedCalls)

        val probe = local.testModel("mini.gguf")
        assertEquals(2, probe.dimensions)
        assertEquals(512, probe.contextSize)
        assertEquals("mean", probe.pooling)
    }
}
