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
import dev.skyfall.core.ModelOutput
import dev.skyfall.core.ModelPrompt
import dev.skyfall.core.Paths
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.TextModel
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
 * LiteRT-LM 0.21.0 as a [TextModel]: plain text in, one short line out.
 *
 * Three things keep a step short on a phone CPU, and each one falls back on
 * its own if this model file or this SDK build refuses it:
 *  - the system prompt and the examples are run through the model once, and
 *    every step clones that conversation instead of reading them again;
 *  - the reply is constrained to the prompt's grammar, so it cannot name an
 *    element that is not on screen;
 *  - there are no tool schemas, so the reply is a few tokens, not a JSON call.
 *
 * CPU is the default because Mali-G715 has corrupted digits on Tensor G3. The
 * model benchmark in Settings is the test that says whether GPU can be trusted.
 */
@OptIn(ExperimentalApi::class)
class LiteRtLmBackend(
    context: Context,
    private val prefs: SkyfallPrefs,
) : TextModel {
    private val app = context.applicationContext
    private val dispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "skyfall-litert").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val _status = MutableStateFlow(initialStatus())
    val status: StateFlow<ModelStatus> = _status

    private var engine: Engine? = null
    private var openGpu: Boolean? = null

    /** The conversation that already holds the system prompt and examples. Steps clone it. */
    private var warm: Conversation? = null
    private var warmKey = 0
    private var warmConstrained = false

    /** Sticky for this engine: a feature that failed once is not asked for again. */
    private var constrainedOk = true
    private var cloneOk = true

    override val id: String get() = prefs.modelLabel.ifBlank { Paths.GEMMA }

    override val ready: Boolean get() = _status.value.ready

    /** Which shortcuts this model accepted. Exported with the log so a slow run can be explained. */
    val features: String
        get() = "grammar=${if (constrainedOk) "on" else "off"} warm-prefix=${if (cloneOk) "on" else "off"}"

    suspend fun warm() = withContext(dispatcher) { openEngine() }

    suspend fun reload() = withContext(dispatcher) {
        closeEngine()
        openEngine()
    }

    fun close() {
        // Best-effort. The process is going away with the accessibility service.
        runCatching { warm?.close() }
        warm = null
        runCatching { engine?.close() }
        engine = null
    }

    override suspend fun generate(prompt: ModelPrompt): ModelOutput = withContext(dispatcher) {
        val started = System.nanoTime()
        if (prompt.image != null) return@withContext failed(started, "this runtime reads text, not screenshots")
        try {
            openEngine()
            val current = engine ?: return@withContext failed(started, _status.value.detail)
            val turn = turn(current, prompt)
            if (turn.text.isBlank()) Log.w(TAG, "empty reply")
            turn.output.copy(totalMs = elapsedMs(started))
        } catch (error: Throwable) {
            Log.e(TAG, "generate failed", error)
            failed(started, error.message ?: error.javaClass.simpleName)
        }
    }

    private fun turn(current: Engine, prompt: ModelPrompt): Generated {
        val grammar = prompt.grammar?.takeIf { constrainedOk }
        if (grammar != null) {
            val constrained = runCatching { once(current, prompt, grammar) }
            constrained.onSuccess { return it }
            Log.w(TAG, "constrained reply failed; continuing without a grammar", constrained.exceptionOrNull())
            constrainedOk = false
            // The refusal may have been the grammar and not the clone, so the warm prefix gets another try.
            cloneOk = true
            dropWarm()
        }
        return once(current, prompt, grammar = null)
    }

    private fun once(current: Engine, prompt: ModelPrompt, grammar: String?): Generated {
        val conversation = fork(current, prompt, constrained = grammar != null)
        try {
            return send(conversation, prompt.user, grammar)
        } finally {
            runCatching { conversation.close() }
        }
    }

    /** A conversation that already contains the system prompt and the examples. */
    private fun fork(current: Engine, prompt: ModelPrompt, constrained: Boolean): Conversation {
        if (cloneOk) {
            val key = 31 * prompt.system.hashCode() + prompt.shots.hashCode()
            if (warm == null || warmKey != key || warmConstrained != constrained) {
                dropWarm()
                warm = runCatching { open(current, prompt, constrained, prefill = true) }.getOrNull()
                warmKey = key
                warmConstrained = constrained
            }
            val copy = warm?.let { base -> runCatching { base.clone() }.getOrNull() }
            if (copy != null) return copy
            Log.w(TAG, "warm prefix unavailable; opening a conversation per step")
            cloneOk = false
            dropWarm()
        }
        return open(current, prompt, constrained, prefill = false)
    }

    private fun open(current: Engine, prompt: ModelPrompt, constrained: Boolean, prefill: Boolean): Conversation {
        // That flag constrains tool calls. There are no tools here; the grammar goes through ResponseFormat.
        ExperimentalFlags.enableConversationConstrainedDecoding = false
        return current.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(prompt.system),
                initialMessages = prompt.shots.flatMap { listOf(Message.user(it.user), Message.model(it.model)) },
                samplerConfig = SamplerConfig(
                    topK = RoutingConfig.SAMPLER_TOP_K,
                    topP = RoutingConfig.SAMPLER_TOP_P,
                    temperature = RoutingConfig.SAMPLER_TEMPERATURE,
                    seed = RoutingConfig.SAMPLER_SEED,
                ),
                automaticToolCalling = false,
                prefillPrefaceOnInit = prefill,
                maxOutputToken = RoutingConfig.MAX_OUTPUT_TOKENS,
                thinkingConfig = ThinkingConfig(
                    enableThinking = RoutingConfig.THINKING_ENABLED,
                    thinkingTokenBudget = RoutingConfig.THINKING_TOKEN_BUDGET,
                ),
                enableResponseFormat = constrained,
            ),
        )
    }

    private fun send(conversation: Conversation, user: String, grammar: String?): Generated {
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
        if (grammar != null) {
            conversation.sendMessageStream(user, callback, responseFormat = ResponseFormat.regex(grammar))
        } else {
            conversation.sendMessageStream(user, callback)
        }
        if (!done.await(TURN_TIMEOUT_SEC, TimeUnit.SECONDS)) {
            runCatching { conversation.cancelProcess() }
            error("model timed out")
        }
        failure.get()?.let { throw it }
        val info = runCatching { conversation.getBenchmarkInfo() }
            .onFailure { error -> Log.w(TAG, "benchmark info unavailable", error) }
            .getOrNull()
        val text = turn.text().trim()
        return Generated(
            text = text,
            output = ModelOutput(
                text = text,
                ttftMs = Ttft.resolveMs(info?.timeToFirstTokenInSecond, turn.firstTokenMs),
                totalMs = elapsedMs(started),
                promptTokens = info?.lastPrefillTokenCount ?: 0,
                outputTokens = info?.lastDecodeTokenCount ?: 0,
                prefillTokensPerSec = info?.lastPrefillTokensPerSecond ?: 0.0,
                decodeTokensPerSec = info?.lastDecodeTokensPerSecond ?: 0.0,
            ),
        )
    }

    private fun dropWarm() {
        runCatching { warm?.close() }
        warm = null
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
        dropWarm()
        runCatching { engine?.close() }
        engine = null
        openGpu = null
        constrainedOk = true
        cloneOk = true
    }

    private fun initialStatus(): ModelStatus {
        val model = ModelLocator.resolve(app)
        val phase = if (ModelLocator.usable(model)) ModelStatus.Phase.WARMING else ModelStatus.Phase.MISSING
        return ModelStatus(phase, label(prefs.useGpu), if (phase == ModelStatus.Phase.MISSING) "Model file not loaded" else "Starting", model.absolutePath)
    }

    private fun failed(started: Long, detail: String) = ModelOutput(
        text = "",
        ttftMs = 0,
        totalMs = elapsedMs(started),
        error = detail.take(300),
    )

    private fun label(gpu: Boolean) = if (gpu) "GPU" else "CPU"

    private fun elapsedMs(started: Long) = (System.nanoTime() - started) / 1_000_000L

    private class TurnAccumulator {
        private val text = StringBuilder()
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
            val hasContent = chunk.isNotBlank() ||
                message.channels.any { !it.key.equals("thought", ignoreCase = true) && it.value.isNotBlank() }
            if (hasContent && firstTokenMs == 0L) firstTokenMs = elapsedMs.coerceAtLeast(1L)
        }

        @Synchronized
        fun text(): String = buildString {
            append(text)
            channels.values.forEach { value ->
                if (value.isBlank()) return@forEach
                if (isNotEmpty()) append('\n')
                append(value)
            }
        }
    }

    private class Generated(val text: String, val output: ModelOutput)

    companion object {
        private const val TAG = "Skyfall"
        private const val TURN_TIMEOUT_SEC = 90L
    }
}
