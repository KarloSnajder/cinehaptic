package hr.snajder.cinehaptic

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * Izvršava fizičke efekte na uređaju: vibraciju i bljeskalicu (svjetiljku).
 *
 * - Vibracija: VibrationEffect.createOneShot(trajanje, jačina). Dozvola VIBRATE je
 *   "normalna" dozvola – dodjeljuje se pri instalaciji, bez dijaloga za korisnika.
 * - Svjetiljka: CameraManager.setTorchMode() uključuje bljeskalicu bez otvaranja kamere,
 *   pa nije potrebna dozvola CAMERA. Ne radi ako neka druga aplikacija koristi kameru.
 */
class EffectPlayer(context: Context) : EffectSink {

    private val vibrator: Vibrator =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    private val cameraManager = context.getSystemService(CameraManager::class.java)

    /** ID kamere koja ima bljeskalicu (obično stražnja), ili null ako je nema. */
    private val torchCameraId: String? = try {
        cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    } catch (e: CameraAccessException) {
        null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val torchOff = Runnable { setTorch(false) }

    val hasVibrator: Boolean get() = vibrator.hasVibrator()
    val hasTorch: Boolean get() = torchCameraId != null

    override fun play(event: EffectEvent) {
        when (event.effect) {
            EffectType.VIBRATE -> vibrate(event.durationMs, event.intensity)
            EffectType.FLASH -> flash(event.durationMs)
        }
    }

    fun vibrate(durationMs: Long, intensity: Int) {
        if (!vibrator.hasVibrator()) return
        // Ako uređaj ne podržava regulaciju jačine, koristi se zadana jačina
        val amplitude = if (vibrator.hasAmplitudeControl()) intensity.coerceIn(1, 255)
                        else VibrationEffect.DEFAULT_AMPLITUDE
        vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
    }

    fun flash(durationMs: Long) {
        // Svjetiljka se pali odmah, a gasi nakon zadanog trajanja na glavnoj niti
        mainHandler.post {
            setTorch(true)
            mainHandler.removeCallbacks(torchOff)
            mainHandler.postDelayed(torchOff, durationMs)
        }
    }

    /** Trenutno prekida vibraciju i gasi svjetiljku. */
    fun stopAll() {
        vibrator.cancel()
        mainHandler.post {
            mainHandler.removeCallbacks(torchOff)
            setTorch(false)
        }
    }

    private fun setTorch(on: Boolean) {
        val id = torchCameraId ?: return
        try {
            cameraManager.setTorchMode(id, on)
        } catch (e: CameraAccessException) {
            Log.w(TAG, "Svjetiljka nije dostupna (kamera je možda zauzeta)", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Neispravan ID kamere", e)
        }
    }

    companion object { private const val TAG = "EffectPlayer" }
}
