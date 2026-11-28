package com.bucket.data.rag

data class EmbeddingModelInfo(
    val dimensions: Int,
    val contextSize: Int,
    val description: String,
    val pooling: String,
)

interface NativeEmbeddingsApi {
    fun getAbi(): String
    fun isRuntimeLoaded(): Boolean
    fun loadRuntime(libDir: String)
    fun loadModel(path: String, threads: Int, contextSize: Int): EmbeddingModelInfo
    fun embed(texts: Array<String>): Array<DoubleArray>
    fun releaseModel()
}

object NativeEmbeddings : NativeEmbeddingsApi {
    init {
        System.loadLibrary("bucket_embeddings")
    }

    external override fun getAbi(): String
    external override fun isRuntimeLoaded(): Boolean
    external override fun loadRuntime(libDir: String)
    external override fun loadModel(path: String, threads: Int, contextSize: Int): EmbeddingModelInfo
    external override fun embed(texts: Array<String>): Array<DoubleArray>
    external override fun releaseModel()
}
