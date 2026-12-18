package com.tripmic.app

/**
 * AI noise suppressor (RNNoise). Works on 48 kHz mono, 10 ms frames, so it adds 10 ms of delay.
 * If the native library is missing, [available] is false and the app falls back to the spectral noise remover.
 */
class RnNoise {
    companion object {
        val available: Boolean = try { System.loadLibrary("rnnoise_jni"); true } catch (e: Throwable) { false }
        const val FRAME = 480
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(h: Long)
    private external fun nativeProcess(h: Long, input: FloatArray, output: FloatArray): Float

    private var h = 0L
    private val inF = FloatArray(FRAME)
    private val outF = FloatArray(FRAME)
    private val ready = FloatArray(FRAME)
    private var count = 0

    /** Speech probability of the latest frame (0..1). */
    @Volatile var vad = 0f

    init { if (available) h = nativeCreate() }

    /** x and the result are in -1..1. */
    fun process(x: Float): Float {
        if (h == 0L) return x
        val y = ready[count]
        inF[count] = x * 32768f
        if (++count == FRAME) {
            vad = nativeProcess(h, inF, outF)
            for (i in 0 until FRAME) ready[i] = outF[i] / 32768f
            count = 0
        }
        return y
    }

    fun release() { if (h != 0L) { nativeDestroy(h); h = 0L } }
}
