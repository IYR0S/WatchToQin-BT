package com.w2q.watch

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Concise haptic cues for the Galaxy Watch 7 so the user knows transfer state without staring
 * at the screen:
 * - [onConnected]: short confirmation tap
 * - [onTransferDone]: crisp double tap
 * - [onError]: triple warning buzz
 */
object WatchHaptics {
    private fun vibrator(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    fun onConnected(ctx: Context) {
        vibrate(ctx, VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    fun onTransferDone(ctx: Context) {
        vibrate(ctx, VibrationEffect.createWaveform(longArrayOf(0, 40, 65, 55), -1))
    }

    fun onError(ctx: Context) {
        vibrate(ctx, VibrationEffect.createWaveform(longArrayOf(0, 70, 50, 70, 50, 110), -1))
    }

    private fun vibrate(ctx: Context, effect: VibrationEffect) {
        try {
            vibrator(ctx)?.vibrate(effect)
        } catch (_: SecurityException) {
            // ignore if vibrate permission restricted
        } catch (_: RuntimeException) {
            // ignore on devices without vibrator
        }
    }
}
