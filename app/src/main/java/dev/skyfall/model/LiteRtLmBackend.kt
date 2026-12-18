package dev.skyfall.model

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import dev.skyfall.core.ActionSelector
import dev.skyfall.core.Decision
import dev.skyfall.core.ModelResponse
import dev.skyfall.core.Observation
import dev.skyfall.core.Paths
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.SelectionPrompt
import dev.skyfall.core.SelectionRun
import dev.skyfall.core.SelectorBenchmark
import dev.skyfall.core.ToolCallParser
import dev.skyfall.core.Ttft
import dev.skyfall.core.TurnText
import dev.skyfall.prefs.SkyfallPrefs
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

/** One serial engine. A selector proposes a candidate, never an executable tool call. */
class LiteRtLmBackend(
    context: Context,
    private val prefs: SkyfallPrefs,
) : ActionSelector {
    private companion object { const val GPU_NOTE = "Run JSON self-test before routing" }

    override val id = Paths.GEMMA
    private val app = context.applicationContext
    private val dispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "skyfall-litert").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val _status = MutableStateFlow(initialStatus())
    val status: StateFlow<ModelStatus> = _status

    private var engine: Engine? = null
    private var openGpu: Boolean? = null

    @Volatile private var gpuVerified = false
    override val ready: Boolean get() = status.value.ready &&
        status.value.backendLabel == label(prefs.useGpu) && (!prefs.useGpu || gpuVerified)

    fun verifyGpu(passed: Boolean) {
        gpuVerified = passed && status.value.ready && status.value.backendLabel == "GPU"
        if (status.value.ready && status.value.backendLabel == "GPU") {
            _status.value = status.value.copy(detail = if (gpuVerified) "Ready" else GPU_NOTE)
        }
    }

    suspend fun warm() = withContext(dispatcher) { openEngine() }

    suspend fun reload() = withContext(dispatcher) {
        closeEngine()
        openEngine()
    }

    override suspend fun select(input: Observation): Decision = withContext(dispatcher) {
        val current = engine
        if (!ready || current == null) return@withContext Decision(null, detail = "model not ready or GPU unverified")
        choose(current, input)
    }

    /** Optional local v2 conversion stays separate from Gemma. Never load both engines together. */
    suspend fun compare(stopped: () -> Boolean): List<SelectionRun> = withContext(dispatcher) {
        openEngine()
        val gpu = prefs.useGpu
        val backend = label(gpu)
        val results = mutableListOf(SelectorBenchmark.run(this@LiteRtLmBackend, backend, stopped))
        if (stopped()) return@withContext results
        val name = "andy-select-v2-2b"
        val file = File(ModelLocator.external(app).parentFile, "$name.litertlm")
        if (!ModelLocator.usable(file)) {
            results += SelectionRun(name, backend, unavailable = "missing ${file.name}")
            return@withContext results
        }
        closeEngine()
        try {
            val current = start(file.absolutePath, if (gpu) Backend.GPU() else Backend.CPU(), RoutingConfig.MAX_CONTEXT_TOKENS)
            try {
                val selector = object : ActionSelector {
                    override val id = name
                    override val ready = true
                    override suspend fun select(input: Observation) = choose(current, input)
                }
                results += SelectorBenchmark.run(selector, backend, stopped)
            } finally {
                current.close()
            }
        } catch (error: Exception) {
            results += SelectionRun(name, backend, unavailable = error.javaClass.simpleName)
        } finally {
            openEngine()
        }
        results
    }

    private fun choose(current: Engine, input: Observation): Decision {
        val prompt = SelectionPrompt(input)
        return try {
            val (text, timing) = generate(current, SelectionPrompt.system, prompt.user, prompt.pattern)
            val parsed = prompt.parse(text)
            timing.copy(action = parsed.action, detail = parsed.detail)
        } catch (error: Exception) {
            Decision(null, detail = error.javaClass.simpleName)
        }
    }

    /** Exercise unconstrained JSON separately, so a grammar cannot hide corrupted digits. */
    suspend fun complete(system: String, user: String): ModelResponse = withContext(dispatcher) {
        val started = System.nanoTime()
        try {
            openEngine()
            val current = engine ?: return@withContext failed(started, _status.value.detail)
            val (text, timing) = generate(current, system, user, pattern = null)
            val parsed = ToolCallParser.parse(text)
            ModelResponse(text, parsed.calls, parsed.jsonValid, timing.ttftMs ?: 0, elapsedMs(started))
        } catch (error: Exception) {
            failed(started, error.javaClass.simpleName)
        }
    }

    @OptIn(ExperimentalApi::class)
    private fun generate(
        current: Engine, system: String, user: String, pattern: String?,
    ): Pair<String, Decision> {
        val config = ConversationConfig(
            systemInstruction = Contents.of(system),
            automaticToolCalling = false,
            enableResponseFormat = pattern != null,
            samplerConfig = SamplerConfig(
                topK = RoutingConfig.SAMPLER_TOP_K,
                topP = RoutingConfig.SAMPLER_TOP_P,
                temperature = RoutingConfig.SAMPLER_TEMPERATURE,
                seed = RoutingConfig.SAMPLER_SEED,
            ),
            thinkingConfig = ThinkingConfig(
                enableThinking = RoutingConfig.THINKING_ENABLED,
                thinkingTokenBudget = RoutingConfig.THINKING_TOKEN_BUDGET,
            ),
            maxOutputToken = if (pattern == null) 64 else 24,
        )
        val conversation = current.createConversation(config)
        try {
            return completeTurn(conversation, user, pattern)
        } finally {
            conversation.close()
        }
    }

    @OptIn(ExperimentalApi::class)
    private fun completeTurn(conversation: Conversation, user: String, pattern: String?): Pair<String, Decision> {
        val started = System.nanoTime()
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable>(null)
        var first = 0L
        var text = ""
        val callback = object : MessageCallback {
            @Synchronized
            override fun onMessage(message: Message) {
                val chunk = message.contents.contents.mapNotNull { (it as? Content.Text)?.text }.joinToString("")
                if (chunk.isNotBlank() && first == 0L) first = elapsedMs(started).coerceAtLeast(1L)
                text = TurnText.absorb(text, chunk)
            }

            override fun onDone() = done.countDown()

            override fun onError(throwable: Throwable) {
                failure.set(throwable)
                done.countDown()
            }
        }
        conversation.sendMessageStream(user, callback, responseFormat = pattern?.let { ResponseFormat.regex(it) })
        if (!done.await(30, TimeUnit.SECONDS)) {
            conversation.cancelProcess()
            error("model timed out")
        }
        failure.get()?.let { throw it }
        val info = runCatching { conversation.getBenchmarkInfo() }.getOrNull()
        fun duration(tokens: Int, speed: Double): Long? =
            if (tokens > 0 && speed.isFinite() && speed > 0) (1000.0 * tokens / speed).toLong() else null
        return text to Decision(
            action = null,
            ttftMs = Ttft.resolveMs(info?.timeToFirstTokenInSecond, first).takeIf { it > 0 },
            prefillMs = info?.let { duration(it.lastPrefillTokenCount, it.lastPrefillTokensPerSecond) },
            decodeMs = info?.let { duration(it.lastDecodeTokenCount, it.lastDecodeTokensPerSecond) },
        )
    }

    private fun openEngine() {
        val model = ModelLocator.resolve(app)
        val wantGpu = prefs.useGpu
        if (!ModelLocator.usable(model)) {
            closeEngine()
            _status.value = ModelStatus(
                phase = ModelStatus.Phase.MISSING,
                backendLabel = label(wantGpu),
                detail = if (model.exists()) {
                    "Model file is incomplete (${model.length()} bytes)."
                } else {
                    "Missing ${model.absolutePath}"
                },
                modelPath = model.absolutePath,
            )
            return
        }
        if (engine != null && openGpu == wantGpu) return
        closeEngine()
        _status.value = ModelStatus(ModelStatus.Phase.WARMING, label(wantGpu), "Loading model", model.absolutePath)
        Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
        val backend = if (wantGpu) Backend.GPU() else Backend.CPU()
        val opened = runCatching { start(model.absolutePath, backend, RoutingConfig.MAX_CONTEXT_TOKENS) }
            .getOrElse { error ->
                _status.value = ModelStatus(
                    ModelStatus.Phase.FAILED,
                    label(wantGpu),
                    error.message ?: error.javaClass.simpleName,
                    model.absolutePath,
                )
                return
            }
        engine = opened
        openGpu = wantGpu
        _status.value = ModelStatus(
            ModelStatus.Phase.READY, label(wantGpu), if (wantGpu) GPU_NOTE else "Ready", model.absolutePath,
        )
    }

    @OptIn(ExperimentalApi::class)
    private fun start(path: String, backend: Backend, maxTokens: Int): Engine {
        // getBenchmarkInfo() throws, and we used to record that as TTFT 0ms.
        ExperimentalFlags.enableBenchmark = true
        val config = EngineConfig(
            modelPath = path,
            backend = backend,
            cacheDir = app.cacheDir.absolutePath,
            maxNumTokens = maxTokens,
        )
        val created = Engine(config)
        try {
            created.initialize()
        } catch (error: Throwable) {
            runCatching { created.close() }
            throw error
        }
        return created
    }

    private fun closeEngine() {
        runCatching { engine?.close() }
        engine = null
        openGpu = null
        gpuVerified = false
    }

    private fun initialStatus(): ModelStatus {
        val model = ModelLocator.resolve(app)
        val phase = if (ModelLocator.usable(model)) ModelStatus.Phase.WARMING else ModelStatus.Phase.MISSING
        return ModelStatus(phase, label(prefs.useGpu), if (phase == ModelStatus.Phase.MISSING) "Model file not loaded" else "Starting", model.absolutePath)
    }

    private fun failed(started: Long, detail: String) = ModelResponse(
        text = "",
        calls = emptyList(),
        jsonValid = false,
        ttftMs = 0,
        totalMs = elapsedMs(started),
        error = detail.take(300),
    )

    private fun label(gpu: Boolean) = if (gpu) "GPU" else "CPU"

    private fun elapsedMs(started: Long) = (System.nanoTime() - started) / 1_000_000L
}
