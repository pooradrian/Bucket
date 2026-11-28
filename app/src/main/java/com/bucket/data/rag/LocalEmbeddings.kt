package com.bucket.data.rag

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LocalModelProbe(
    val dimensions: Int,
    val contextSize: Int,
    val description: String,
    val pooling: String,
    val ms: Long,
)

class LocalEmbeddings(
    val runtime: EmbeddingRuntime,
    val models: ModelFiles,
    private val native: NativeEmbeddingsApi = NativeEmbeddings,
) {
    private val lock = Mutex()
    private var activeModel = ""
    private var activeInfo = EmbeddingModelInfo(0, 0, "", "")

    fun activeModel(): String = activeModel

    suspend fun release() = lock.withLock {
        activeModel = ""
        withContext(Dispatchers.IO) { runCatching { native.releaseModel() } }
    }

    private suspend fun ensureModel(name: String) {
        if (activeModel == name && name.isNotEmpty()) return
        if (name.isEmpty()) error("No on-device embedding model selected")
        val path = models.modelPath(name) ?: error("Invalid on-device embedding model name")
        if (!runtime.isInstalled()) {
            error("The on-device runtime is not installed. Install it in Settings → Lorebooks & RAG.")
        }
        if (!models.modelExists(name)) {
            error("Model \"$name\" is missing. Import it again in Settings.")
        }
        activeModel = ""
        runtime.loadRuntime()
        val info = withContext(Dispatchers.IO) { native.loadModel(path.absolutePath, 0, CONTEXT_SIZE) }
        activeInfo = info
        activeModel = name
    }

    suspend fun embed(texts: List<String>, model: String): List<DoubleArray> = lock.withLock {
        ensureModel(model)
        val vectors = withContext(Dispatchers.IO) { native.embed(texts.toTypedArray()) }
        if (vectors.size != texts.size) {
            error("On-device model returned ${vectors.size} vectors for ${texts.size} inputs")
        }
        vectors.toList()
    }

    suspend fun testModel(model: String, text: String = "The quick brown fox jumps over the lazy dog."): LocalModelProbe =
        lock.withLock {
            val started = System.nanoTime()
            ensureModel(model)
            val vectors = withContext(Dispatchers.IO) { native.embed(arrayOf(text)) }
            val ms = (System.nanoTime() - started) / 1_000_000
            LocalModelProbe(
                dimensions = vectors.firstOrNull()?.size ?: 0,
                contextSize = activeInfo.contextSize,
                description = activeInfo.description,
                pooling = activeInfo.pooling,
                ms = ms,
            )
        }

    companion object {
        private const val CONTEXT_SIZE = 512
    }
}
