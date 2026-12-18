package dev.skyfall

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.skyfall.core.AndySelect
import dev.skyfall.core.RoutingConfig
import dev.skyfall.model.ModelLocator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real CPU inference. Install the published GGUF as described in README first. */
@RunWith(AndroidJUnit4::class)
class AndyInferenceTest {
    @Test
    fun sharedScoringMatchesIndependentDecodesAfterStop() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val file = ModelLocator.resolve(app)
        assumeTrue("Install Andy-Select v2 to run inference", file.isFile)
        assertEquals(RoutingConfig.MODEL_BYTES, file.length())
        val backend = SkyfallApp.from(app).runtime.backend
        backend.warm()
        assertTrue(backend.status.value.detail, backend.ready)

        val candidates = listOf(
            AndySelect.Candidate("tap", id = 1),
            AndySelect.Candidate("tap", id = 2),
            AndySelect.Candidate("handoff"),
        )
        val prompt = AndySelect.render(
            goal = "Tap the Timer button",
            app = "com.google.android.deskclock",
            history = emptyList(),
            elements = listOf(
                AndySelect.Element(1, "Button", text = "Alarm", flags = listOf("click")),
                AndySelect.Element(2, "Button", text = "Timer", flags = listOf("click")),
            ),
            candidates = candidates,
            first = true,
        )
        val actions = candidates.map { it.json() }

        val overflow = runCatching { backend.score(prompt, actions + " abc".repeat(5000)) }
        assertTrue("One bad continuation must invalidate the whole score", overflow.isFailure)
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { backend.score(prompt + " abc".repeat(1500), actions) }
        }
        delay(100)
        val stopTime = SystemClock.elapsedRealtime()
        backend.cancel()
        assertEquals("stopped", pending.await().exceptionOrNull()?.message)
        val stopMs = SystemClock.elapsedRealtime() - stopTime
        assertTrue("Stop took ${stopMs}ms", stopMs < 3000)

        // Reverse the branch order while keeping each token batch's shape.
        // This switches which path uses the live prefix and which restores it.
        val start = SystemClock.elapsedRealtime()
        val shared = backend.score(prompt, actions)
        val sharedMs = SystemClock.elapsedRealtime() - start
        val reversed = backend.score(prompt, actions.reversed()).reversedArray()
        for (i in shared.indices) {
            assertEquals("restored candidate $i", reversed[i], shared[i], 1e-4)
        }

        // Single-row requests score the entire JSON in one CPU batch. Quantized
        // kernels vary with batch width. Compare the calibrated decision, and
        // record the raw log-likelihood differences for this synthetic screen.
        val independent = actions.map { backend.score(prompt, listOf(it)).single() }.toDoubleArray()
        assertEquals(independent.size, shared.size)
        val pick = AndySelect.decide(shared, candidates)
        val reference = AndySelect.decide(independent, candidates)
        Log.i("AndyInferenceTest", "sharedMs=$sharedMs stopMs=$stopMs pick=$pick reference=$reference")
        Log.i("AndyInferenceTest", "logprob deltas=" + shared.indices.map { shared[it] - independent[it] })
        assertEquals(reference.candidate, pick.candidate)
        assertEquals(reference.acted, pick.acted)
        assertEquals(reference.confidence, pick.confidence, 0.01)
        assertTrue("Expected a confident Timer selection", pick.acted)
        assertEquals(2, pick.candidate?.id)
    }
}
