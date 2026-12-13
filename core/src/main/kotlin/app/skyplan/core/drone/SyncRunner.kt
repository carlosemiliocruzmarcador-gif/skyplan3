package app.skyplan.core.drone

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * Ejecuta un bloque `suspend` que NO llega a suspenderse (simulador, tests, exportación a archivo).
 * Sirve para correr la lógica de sesión sin kotlinx-coroutines; con drivers reales usa un CoroutineScope.
 */
object SyncRunner {
    fun <T> run(block: suspend () -> T): T {
        var out: Result<T>? = null
        block.startCoroutine(Continuation(EmptyCoroutineContext) { out = it })
        return (out ?: error("El bloque se suspendió: SyncRunner solo admite código síncrono")).getOrThrow()
    }
}
