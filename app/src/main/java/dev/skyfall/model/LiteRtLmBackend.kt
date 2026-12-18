package dev.skyfall.model

import android.content.Context
import android.util.Log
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
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolChoice
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import com.google.ai.edge.litertlm.tool
import com.google.gson.JsonPrimitive
import dev.skyfall.core.AgentModelBackend
import dev.skyfall.core.ModelResponse
import dev.skyfall.core.RouterPrompt
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.ToolCallParser
import dev.skyfall.core.Ttft
import dev.skyfall.core.TurnText
import dev.skyfall.prefs.SkyfallPrefs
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
            val turn = generate(current, system, user)
            val sdkCalls = turn.calls.mapNotNull { call ->
                ToolCallParser.validate(call.name, plainArgs(call.arguments))
            }
            val parsed = if (sdkCalls.isNotEmpty()) {
                dev.skyfall.core.ParseOutcome(sdkCalls, syntaxOk = true)
            } else {
                ToolCallParser.parse(turn.text)
            }
            if (parsed.calls.isEmpty()) {
                Log.w(TAG, "no tool call. raw=${turn.text.take(RawPreview)}")
            }
            ModelResponse(
                text = turn.text,
                calls = parsed.calls,
                jsonValid = parsed.jsonValid,
                ttftMs = turn.ttftMs,
                totalMs = elapsedMs(started),
                error = null,
            )
        } catch (error: Throwable) {
            Log.e(TAG, "complete failed", error)
            failed(started, error.message ?: error.javaClass.simpleName)
        }
    }

    private fun generate(current: Engine, system: String, user: String): Generated {
        val formatted = openConversation(current, system, withTools = false, responseFormat = true)
        if (formatted != null) {
            val turned = runCatching { completeTurn(formatted, user, required = false, pattern = true) }
            runCatching { formatted.close() }
            turned.onSuccess { return it }
            Log.w(TAG, "response format failed; retrying with tools", turned.exceptionOrNull())
        }
        armConversation(constrained = true)
        val primary = openConversation(current, system, withTools = true)
        if (primary != null) {
            val turned = runCatching { completeTurn(primary, user, required = true, pattern = false) }
            runCatching { primary.close() }
            turned.onSuccess { return it }
            Log.w(TAG, "forced tool call failed; retrying", turned.exceptionOrNull())
        }
        armConversation(constrained = false)
        val fallback = openConversation(current, system, withTools = true)
            ?: openConversation(current, system, withTools = false)
            ?: error("could not open a conversation")
        try {
            return completeTurn(fallback, user, required = false, pattern = false)
        } finally {
            runCatching { fallback.close() }
        }
    }

    private fun completeTurn(
        conversation: Conversation,
        user: String,
        required: Boolean,
        pattern: Boolean,
    ): Generated {
        val started = System.nanoTime()
        val turn = TurnAccumulator()
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable>(null)
        val callback = object : MessageCallback {
            override fun onMessage(message: Message) {
                turn.add(message, elapsedMs(started))
            }

            override fun onDone() {
                done.countDown()
            }

            override fun onError(throwable: Throwable) {
                failure.set(throwable)
                done.countDown()
            }
        }
        when {
            pattern -> conversation.sendMessageStream(
                user,
                callback,
                responseFormat = ResponseFormat.regex(RouterPrompt.actionRegex),
            )
            required -> conversation.sendMessageStream(user, callback, toolChoice = ToolChoice.Required)
            else -> conversation.sendMessageStream(user, callback)
        }
        if (!done.await(TURN_TIMEOUT_SEC, TimeUnit.SECONDS)) error("model timed out")
        failure.get()?.let { throw it }
        val benchmarkSeconds = readBenchmarkSeconds(conversation)
        return Generated(turn.text(), turn.calls(), Ttft.resolveMs(benchmarkSeconds, turn.firstTokenMs))
    }

    @OptIn(ExperimentalApi::class)
    private fun readBenchmarkSeconds(conversation: Conversation): Double? {
        val info = runCatching { conversation.getBenchmarkInfo() }
            .onFailure { error -> Log.w(TAG, "benchmark TTFT unavailable", error) }
            .getOrNull() ?: return null
        if (info.timeToFirstTokenInSecond <= 0.0) {
            Log.w(
                TAG,
                "benchmark TTFT was 0; prefill=${info.lastPrefillTokenCount} decode=${info.lastDecodeTokenCount}",
            )
        }
        return info.timeToFirstTokenInSecond
    }

    @OptIn(ExperimentalApi::class)
    private fun armConversation(constrained: Boolean) {
        // The published schema is camelCase (openApp, nodeId). The SDK default rewrites
        // those to snake_case, and validate() then drops the call as "no tool call".
        ExperimentalFlags.convertCamelToSnakeCaseInToolDescription = false
        ExperimentalFlags.enableConversationConstrainedDecoding = constrained
    }

    private fun openConversation(
        current: Engine,
        system: String,
        withTools: Boolean,
        responseFormat: Boolean = false,
    ): Conversation? =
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
                    enableResponseFormat = responseFormat,
                ),
            )
        }.onFailure { error ->
            Log.w(TAG, "createConversation tools=$withTools format=$responseFormat failed", error)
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

    @OptIn(ExperimentalApi::class)
    private fun start(path: String, backend: Backend, maxTokens: Int?): Engine {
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

    private fun plainArgs(arguments: Map<String, Any?>): Map<String, Any?> =
        arguments.mapValues { (_, value) ->
            when (value) {
                is JsonPrimitive -> when {
                    value.isBoolean -> value.asBoolean
                    value.isNumber -> value.asNumber
                    value.isString -> value.asString
                    else -> value.toString()
                }
                else -> value
            }
        }

    private class TurnAccumulator {
        private val text = StringBuilder()
        private val calls = ArrayList<ToolCall>()
        private val seen = HashSet<String>()
        private val channels = LinkedHashMap<String, String>()
        var firstTokenMs: Long = 0L
            private set

        @Synchronized
        fun add(message: Message, elapsedMs: Long) {
            val chunk = message.contents.contents.mapNotNull { (it as? Content.Text)?.text }.joinToString("")
            val next = TurnText.absorb(text.toString(), chunk)
            if (next != text.toString()) {
                text.clear()
                text.append(next)
            }
            message.channels.forEach { (name, value) ->
                if (name.equals("thought", ignoreCase = true)) return@forEach
                channels[name] = TurnText.absorb(channels[name].orEmpty(), value)
            }
            for (call in message.toolCalls) {
                val key = call.name + "\u0000" + call.arguments.entries.joinToString(",") { "${it.key}=${it.value}" }
                if (seen.add(key)) calls += call
            }
            val hasContent = chunk.isNotBlank() || message.toolCalls.isNotEmpty() ||
                message.channels.any { !it.key.equals("thought", ignoreCase = true) && it.value.isNotBlank() }
            if (hasContent && firstTokenMs == 0L) firstTokenMs = elapsedMs.coerceAtLeast(1L)
        }

        fun text(): String = buildString {
            append(text)
            channels.values.forEach { value ->
                if (value.isBlank()) return@forEach
                if (isNotEmpty()) append('\n')
                append(value)
            }
        }

        fun calls(): List<ToolCall> = calls.toList()
    }

    private data class Generated(val text: String, val calls: List<ToolCall>, val ttftMs: Long)

    companion object {
        private const val TAG = "Skyfall"
        private const val TURN_TIMEOUT_SEC = 90L
        private const val RawPreview = 240
    }
}
