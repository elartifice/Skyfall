package dev.skyfall.model

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import com.google.ai.edge.litertlm.tool
import dev.skyfall.core.AgentModelBackend
import dev.skyfall.core.ModelResponse
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.ToolCallParser
import dev.skyfall.prefs.SkyfallPrefs
import java.util.concurrent.Executors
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

/**
 * Tools are declared so Gemma sees a tiny schema. Side effects stay in
 * [dev.skyfall.agent.SkyfallAgent] after the write-action safeguard.
 * automaticToolCalling is false, so these methods are not invoked.
 */
class SkyfallToolSet : ToolSet {
    @Tool(description = "Tap a numbered UI node.")
    fun tap(@ToolParam(description = "Node id from the UI tree.") nodeId: Int): String = "queued"

    @Tool(description = "Scroll the screen.")
    fun scroll(@ToolParam(description = "up or down.") direction: String): String = "queued"

    @Tool(description = "Type into a numbered field.")
    fun type(
        @ToolParam(description = "Editable node id.") nodeId: Int,
        @ToolParam(description = "Text to insert.") text: String,
    ): String = "queued"

    @Tool(description = "Press the system back button.")
    fun back(): String = "queued"

    @Tool(description = "Open an app by its launcher name or package.")
    fun openApp(@ToolParam(description = "App name or package.") name: String): String = "queued"

    @Tool(description = "Answer the user. Do not touch the screen.")
    fun answer(@ToolParam(description = "Short answer.") text: String): String = "queued"
}

/**
 * LiteRT-LM 0.21.0 backend. Public shapes were checked against the AAR:
 * SamplerConfig takes primitive topK/topP/temperature/seed, thinking is
 * ThinkingConfig, and GPU is Backend.GPU(). CPU is the default because
 * Mali-G715 has corrupted JSON digits on Tensor G3.
 */
class LiteRtLmBackend(
    context: Context,
    private val prefs: SkyfallPrefs,
) : AgentModelBackend {
    private val app = context.applicationContext
    private val dispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "skyfall-litert").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val _status = MutableStateFlow(initialStatus())
    val status: StateFlow<ModelStatus> = _status

    private var engine: Engine? = null
    private var openGpu: Boolean? = null

    override val ready: Boolean get() = _status.value.ready

    suspend fun warm() = withContext(dispatcher) { openEngine() }

    suspend fun reload() = withContext(dispatcher) {
        closeEngine()
        openEngine()
    }

    fun close() {
        // Best-effort. The process is going away with the accessibility service.
        runCatching { engine?.close() }
        engine = null
    }

    override suspend fun complete(system: String, user: String): ModelResponse = withContext(dispatcher) {
        val started = System.nanoTime()
        try {
            openEngine()
            val current = engine ?: return@withContext failed(started, _status.value.detail)
            val message = generate(current, system, user)
            val text = message.plainText()
            val sdkCalls = message.toolCalls.mapNotNull { call ->
                ToolCallParser.validate(call.name, call.arguments)
            }
            val parsed = if (sdkCalls.isNotEmpty()) {
                dev.skyfall.core.ParseOutcome(sdkCalls, syntaxOk = true)
            } else {
                ToolCallParser.parse(text)
            }
            ModelResponse(
                text = text,
                calls = parsed.calls,
                jsonValid = parsed.jsonValid,
                ttftMs = (lastTtftSeconds * 1000).toLong().coerceAtLeast(0),
                totalMs = elapsedMs(started),
                error = null,
            )
        } catch (error: Throwable) {
            Log.e(TAG, "complete failed", error)
            failed(started, error.message ?: error.javaClass.simpleName)
        }
    }

    private var lastTtftSeconds: Double = 0.0

    private fun generate(current: Engine, system: String, user: String): Message {
        val conversation = openConversation(current, system, withTools = true)
            ?: openConversation(current, system, withTools = false)
            ?: error("could not open a conversation")
        try {
            val message = conversation.sendMessage(user)
            lastTtftSeconds = readTtftSeconds(conversation)
            return message
        } finally {
            runCatching { conversation.close() }
        }
    }

    @OptIn(ExperimentalApi::class)
    private fun readTtftSeconds(conversation: Conversation): Double =
        runCatching { conversation.getBenchmarkInfo().timeToFirstTokenInSecond }.getOrDefault(0.0)

    private fun openConversation(current: Engine, system: String, withTools: Boolean): Conversation? =
        runCatching {
            current.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    tools = if (withTools) listOf(tool(SkyfallToolSet())) else emptyList(),
                    automaticToolCalling = false,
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
                    maxOutputToken = RoutingConfig.MAX_OUTPUT_TOKENS,
                ),
            )
        }.onFailure { error ->
            Log.w(TAG, "createConversation tools=$withTools failed", error)
        }.getOrNull()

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
            .recoverCatching { start(model.absolutePath, backend, maxTokens = null) }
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
        _status.value = ModelStatus(ModelStatus.Phase.READY, label(wantGpu), "Ready", model.absolutePath)
    }

    private fun start(path: String, backend: Backend, maxTokens: Int?): Engine {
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

    private fun Message.plainText(): String =
        contents.contents.mapNotNull { content -> (content as? Content.Text)?.text }.joinToString("")

    companion object {
        private const val TAG = "Skyfall"
    }
}
