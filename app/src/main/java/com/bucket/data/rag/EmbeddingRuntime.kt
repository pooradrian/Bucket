package com.bucket.data.rag

import com.bucket.data.transfer.BucketZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class RuntimePackage(val version: Int, val abi: String)

data class RuntimeInstallProgress(
    val file: String,
    val index: Int,
    val total: Int,
    val bytesWritten: Long,
    val bytesExpected: Long,
)

class EmbeddingRuntime(
    private val filesDir: File,
    private val native: NativeEmbeddingsApi = NativeEmbeddings,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build(),
) {
    fun abi(): String = native.getAbi()

    fun runtimeDir(): File = File(filesDir, "embedding-runtime/v$RUNTIME_VERSION/${abi()}")

    fun runtimeUrl(file: String): String = "$RUNTIME_BASE_URL/${abi()}-$file"

    fun isInstalled(): Boolean {
        val dir = runtimeDir()
        return LIBS.all { lib ->
            val f = File(dir, lib)
            f.isFile && f.length() > 0
        }
    }

    suspend fun install(onProgress: ((RuntimeInstallProgress) -> Unit)? = null) = withContext(Dispatchers.IO) {
        val dir = runtimeDir()
        dir.mkdirs()
        for (i in LIBS.indices) {
            val lib = LIBS[i]
            val target = File(dir, lib)
            try {
                val req = Request.Builder().url(runtimeUrl(lib)).build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val body = resp.body
                    val expected = body.contentLength()
                    var written = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(target).use { output ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                written += n
                                onProgress?.invoke(RuntimeInstallProgress(lib, i, LIBS.size, written, expected))
                            }
                        }
                    }
                    if (!target.isFile || target.length() <= 0) error("downloaded file is empty")
                }
            } catch (e: Exception) {
                dir.deleteRecursively()
                throw RuntimeException("Could not download the on-device runtime ($lib): ${e.message ?: e}")
            }
        }
        loadRuntime()
    }

    suspend fun loadRuntime() = withContext(Dispatchers.IO) {
        native.loadRuntime(runtimeDir().absolutePath)
    }

    suspend fun remove() = withContext(Dispatchers.IO) {
        runCatching { native.releaseModel() }
        File(filesDir, "embedding-runtime").deleteRecursively()
    }

    fun packageName(): String = "embedding-runtime-v$RUNTIME_VERSION-${abi()}.buk"

    fun packageWarning(pkg: RuntimePackage): String = listOf(
        "This .buk file is an on-device embedding runtime module (v${pkg.version}, ${pkg.abi}), not a save backup.",
        "",
        "It contains native code that Bucket will load and run with full access to the app. A malicious package could execute arbitrary code on this device.",
        "",
        "Only install it if you got it from a source you trust.",
    ).joinToString("\n")

    suspend fun installFromPackage(bytes: ByteArray): RuntimePackage = withContext(Dispatchers.IO) {
        if (isInstalled()) {
            error("The on-device runtime is already installed. Remove it in Settings → Lorebooks & RAG before installing a different one.")
        }
        val zip = BucketZip.read(bytes)
        val manifest = readManifest(zip) ?: error("That .buk file is not an embedding runtime package.")
        if (manifest.version != RUNTIME_VERSION) {
            error("This runtime is version ${manifest.version}, but this app needs version $RUNTIME_VERSION.")
        }
        val deviceAbi = abi()
        if (manifest.abi != deviceAbi) {
            error("This runtime was built for ${manifest.abi}, but this device uses $deviceAbi.")
        }
        val libs = LinkedHashMap<String, ByteArray>()
        for (lib in LIBS) {
            val data = zip["$PACKAGE_LIB_DIR/$lib"] ?: error("The runtime package is missing $lib.")
            if (data.isEmpty()) error("The runtime package's $lib is empty.")
            libs[lib] = data
        }
        val dir = runtimeDir()
        dir.mkdirs()
        try {
            libs.forEach { (lib, data) -> File(dir, lib).writeBytes(data) }
            loadRuntime()
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw RuntimeException("Could not install the runtime: ${e.message ?: e}")
        }
        manifest
    }

    suspend fun exportPackage(cacheDir: File): File = withContext(Dispatchers.IO) {
        if (!isInstalled()) error("Install the on-device runtime before saving it.")
        val manifest = buildJsonObject {
            put("type", "embedding-runtime")
            put("version", RUNTIME_VERSION)
            put("abi", abi())
        }.toString()
        val out = File(cacheDir, packageName())
        out.parentFile?.mkdirs()
        BucketZip.Writer(out).use { zip ->
            zip.addText(PACKAGE_MANIFEST, manifest)
            for (lib in LIBS) {
                zip.addStored("$PACKAGE_LIB_DIR/$lib", File(runtimeDir(), lib).readBytes())
            }
        }
        out
    }

    companion object {
        const val RUNTIME_VERSION = 1
        private const val RUNTIME_TAG = "embedding-runtime-v$RUNTIME_VERSION"
        private const val RUNTIME_BASE_URL = "https://github.com/pooradrian/Bucket/releases/download/$RUNTIME_TAG"
        val LIBS = listOf("libggml-base.so", "libggml-cpu.so", "libggml.so", "libllama.so")
        const val PACKAGE_MANIFEST = "Bucket/runtime.json"
        const val PACKAGE_LIB_DIR = "runtime"
        private val json = Json { ignoreUnknownKeys = true }

        fun readPackage(bytes: ByteArray): RuntimePackage? = runCatching {
            readManifest(BucketZip.read(bytes))
        }.getOrNull()

        private fun readManifest(zip: Map<String, ByteArray>): RuntimePackage? {
            val raw = zip[PACKAGE_MANIFEST] ?: return null
            val obj = runCatching { json.parseToJsonElement(raw.toString(Charsets.UTF_8)) as? JsonObject }.getOrNull() ?: return null
            val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (type != "embedding-runtime") return null
            val version = (obj["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
            val abi = (obj["abi"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            return RuntimePackage(version, abi)
        }
    }
}
