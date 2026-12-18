package dev.skyfall.model

import android.content.Context
import android.util.Log
import dev.skyfall.core.ActionModel
import dev.skyfall.core.RoutingConfig
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class ModelStatus(
    val phase: Phase,
    val backendLabel: String,
    val detail: String,
    val modelPath: String,
) {
    enum class Phase { MISSING, WARMING, READY, FAILED }

    val ready: Boolean get() = phase == Phase.READY
}

/**
 * Andy-Select v2 through llama.cpp. The weights stay loaded so the next step
 * does not pay the load. Each decision scores the prompt and the common
 * prefixes of the allowed actions once.
 */
class AndyBackend(context: Context) : ActionModel {
    private val app = context.applicationContext
    private val dispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "skyfall-llama").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val session = LlamaSession()
    private val _status = MutableStateFlow(initialStatus())
    val status: StateFlow<ModelStatus> = _status

    override val ready: Boolean get() = _status.value.ready

    suspend fun warm() = withContext(dispatcher) { open() }

    fun close() {
        runCatching { session.close() }
    }

    /** Safe on the UI thread, including while llama.cpp is inside a CPU decode. */
    fun cancel() = session.cancel()

    override suspend fun score(prompt: String, continuations: List<String>): DoubleArray {
        val generation = session.generation
        return withContext(dispatcher) {
            open()
            if (!session.loaded) error(_status.value.detail.ifBlank { "model not ready" })
            suspendCancellableCoroutine { result ->
                result.invokeOnCancellation { session.cancel(generation) }
                result.resumeWith(runCatching { session.score(prompt, continuations, generation) })
            }
        }
    }

    private fun open() {
        if (session.loaded) return
        val model = ModelLocator.resolve(app)
        if (!ModelLocator.usable(model)) {
            _status.value = ModelStatus(
                ModelStatus.Phase.MISSING,
                "CPU",
                if (model.exists()) "Model file is incomplete (${model.length()} bytes)." else "Missing ${model.absolutePath}",
                model.absolutePath,
            )
            return
        }
        _status.value = ModelStatus(ModelStatus.Phase.WARMING, "CPU", "Loading Andy-Select", model.absolutePath)
        val opened = runCatching {
            // Older versions could be interrupted between the move and the integrity check.
            check(model.length() == RoutingConfig.MODEL_BYTES && ModelInstall.checksumMatches(model)) {
                "Andy-Select could not be verified. Import the original model again."
            }
            session.load(model.absolutePath, RoutingConfig.THREADS, RoutingConfig.CONTEXT_TOKENS)
        }
        _status.value = if (opened.isSuccess) {
            ModelStatus(ModelStatus.Phase.READY, "CPU", "Ready", model.absolutePath)
        } else {
            ModelStatus(
                ModelStatus.Phase.FAILED,
                "CPU",
                opened.exceptionOrNull()?.message ?: "could not load the model",
                model.absolutePath,
            )
        }
    }

    private fun initialStatus(): ModelStatus {
        val model = ModelLocator.resolve(app)
        val phase = if (ModelLocator.usable(model)) ModelStatus.Phase.WARMING else ModelStatus.Phase.MISSING
        val detail = if (phase == ModelStatus.Phase.MISSING) "Model file not loaded" else "Starting"
        return ModelStatus(phase, "CPU", detail, model.absolutePath)
    }

    private companion object {
        const val TAG = "Skyfall"
    }
}

/** JNI around llama.cpp. Missing on non-arm64 builds; the status then stays failed. */
class LlamaSession {
    // Load/score/close are mutually exclusive. Stop uses only this short-lived
    // lock so it never waits on model I/O, prefill, or scoring.
    private val cancelLock = Any()
    @Volatile
    private var handle: Long = 0
    @Volatile
    var generation: Long = 0
        private set

    val loaded: Boolean get() = handle != 0L

    @Synchronized
    fun load(path: String, threads: Int, context: Int) {
        if (!available) error("Andy-Select runs on arm64 phones (dotprod and i8mm).")
        close()
        val opened = nativeLoad(path, threads, context)
        if (opened == 0L) error("llama.cpp could not open $path")
        synchronized(cancelLock) { handle = opened }
        Log.i(TAG, "loaded $path threads=$threads ctx=$context")
    }

    fun cancel(expected: Long? = null) {
        synchronized(cancelLock) {
            if (expected != null && expected != generation) return
            generation++
            if (handle != 0L) nativeSetCancelled(handle, true)
        }
    }

    @Synchronized
    fun score(prompt: String, continuations: List<String>, expected: Long = generation): DoubleArray {
        val current = synchronized(cancelLock) {
            check(generation == expected) { "stopped" }
            check(handle != 0L) { "model is not loaded" }
            nativeSetCancelled(handle, false)
            handle
        }
        // Standard UTF-8, including supplementary characters in Android labels.
        return nativeScore(current, prompt.encodeToByteArray(), Array(continuations.size) {
            continuations[it].encodeToByteArray()
        })
    }

    @Synchronized
    fun close() {
        val current = synchronized(cancelLock) { handle.also { handle = 0 } }
        if (current != 0L) nativeClose(current)
    }

    private external fun nativeLoad(path: String, threads: Int, context: Int): Long
    private external fun nativeSetCancelled(handle: Long, cancelled: Boolean)
    private external fun nativeScore(handle: Long, prompt: ByteArray, continuations: Array<ByteArray>): DoubleArray
    private external fun nativeClose(handle: Long)

    companion object {
        private const val TAG = "Skyfall"
        val available: Boolean = runCatching { System.loadLibrary("skyfall_llama") }.isSuccess
    }
}
