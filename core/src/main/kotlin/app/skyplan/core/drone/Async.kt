package app.skyplan.core.drone

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * Lanzador mínimo basado solo en el stdlib (sin kotlinx-coroutines). Arranca en el hilo que llama; tras una
 * suspensión continúa en el hilo del callback del SDK, así que la UI debe publicar siempre al hilo principal.
 */
object Async {
    fun launch(onError: (Throwable) -> Unit = {}, block: suspend () -> Unit) {
        block.startCoroutine(Continuation(EmptyCoroutineContext) { r -> r.exceptionOrNull()?.let(onError) })
    }
}
