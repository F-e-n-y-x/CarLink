package com.shilapi.xcertplay.network

import android.content.Context
import android.os.ResultReceiver
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * CarLink: starts the car's saved hotspot on Android 11 and newer, where tethering left IConnectivityManager
 * ([PlatformTetheringStart]) for TetheringManager. Up to Android 15 its service accepts an app that has
 * "Modify system settings"; an Android 13 AI box (Carlinkit Tbox Ambient) starts it this way. Android 16 refuses
 * that access alone, so there the ADB start is still needed.
 */
internal object TetheringManagerStart {
    fun start(context: Context, receiver: ResultReceiver, log: (String) -> Unit) {
        val api = Api.find() ?: throw NoSuchMethodException("TetheringManager.startTethering is not reachable")
        val manager = context.applicationContext.getSystemService(TETHERING_SERVICE)
            ?: throw NoSuchMethodException("no tethering service")
        start({ answer -> refusalsOf { api.call(manager, answer) } }, ANSWER_MILLIS, { receiver.send(it, null) }, log)
    }

    /** Android gives no answer to a stop; the caller watches the hotspot's own state. */
    fun stop(context: Context, log: (String) -> Unit) {
        val manager = context.applicationContext.getSystemService(TETHERING_SERVICE)
            ?: throw NoSuchMethodException("no tethering service")
        refusalsOf {
            Class.forName("android.net.TetheringManager").getMethod("stopTethering", Int::class.javaPrimitiveType)
                .invoke(manager, TETHERING_WIFI)
        }
        log("car hotspot stop: asked Android")
    }

    /**
     * An error out of Android's own code arrives as [InvocationTargetException], after which [CarHotspotTethering] tries
     * the shell's start only for a [SecurityException]; any other one must leave that way open too.
     */
    internal fun refusalsOf(call: () -> Unit) = try {
        call()
    } catch (error: InvocationTargetException) {
        val cause = error.targetException
        throw if (cause is SecurityException) cause else ReflectiveOperationException("tethering refused: $cause", cause)
    }

    /**
     * Waits for Android's answer. A refusal is thrown as one of the errors after which [CarHotspotTethering] still tries
     * the shell's start, as it always did on Android 11 and newer. No answer within [waitMillis] is no failure: the
     * caller watches the hotspot's own state.
     */
    internal fun start(call: ((Int) -> Unit) -> Unit, waitMillis: Long, report: (Int) -> Unit, log: (String) -> Unit) {
        val answer = CompletableFuture<Int>()
        call { answer.complete(it) }
        val code = try {
            answer.get(waitMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            log("car hotspot start: Android has not answered yet")
            return
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt() // The caller sees it and ends the start as cancelled.
            return
        }
        log("car hotspot start: Android answered $code")
        when (code) {
            STARTED -> report(code)
            NO_ACCESS -> throw SecurityException("tethering refused: no access to change it")
            else -> throw ReflectiveOperationException("tethering refused: error $code")
        }
    }

    /** The calls it needs. They are system APIs, so they are looked up by name; null where Android hides them. */
    internal class Api private constructor(
        private val newBuilder: Constructor<*>,
        private val build: Method,
        private val callback: Class<*>,
        private val startTethering: Method,
    ) {
        fun call(manager: Any, answer: (Int) -> Unit) {
            val listener = Proxy.newProxyInstance(callback.classLoader, arrayOf(callback)) { proxy, method, arguments ->
                when (method.name) {
                    "onTetheringStarted" -> answer(STARTED)
                    "onTetheringFailed" -> answer(arguments?.firstOrNull() as? Int ?: UNKNOWN_FAILURE)
                    "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                    "equals" -> return@newProxyInstance proxy === arguments?.firstOrNull()
                    "toString" -> return@newProxyInstance "CarLinkTetheringCallback"
                }
                null
            }
            startTethering.invoke(manager, build.invoke(newBuilder.newInstance(TETHERING_WIFI)), Executor { it.run() }, listener)
        }

        companion object {
            fun find(): Api? = runCatching {
                val manager = Class.forName("android.net.TetheringManager")
                val request = Class.forName("android.net.TetheringManager\$TetheringRequest")
                val builder = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
                val callback = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
                Api(builder.getConstructor(Int::class.javaPrimitiveType), builder.getMethod("build"), callback,
                    manager.getMethod("startTethering", request, Executor::class.java, callback))
            }.getOrNull()
        }
    }

    private const val TETHERING_SERVICE = "tethering"
    private const val TETHERING_WIFI = 0
    private const val STARTED = 0
    private const val UNKNOWN_FAILURE = 5 // TETHER_ERROR_INTERNAL_ERROR
    private const val NO_ACCESS = 14 // TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION
    private const val ANSWER_MILLIS = 5_000L
}
