package com.airpianox

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.concurrent.Executors
import kotlin.math.*

class MainActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: PianoOverlay
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var handLandmarker: HandLandmarker? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCamera() else overlay.setStatus("Camera permission is required")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 8, 18)
        window.navigationBarColor = Color.rgb(5, 8, 18)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(5, 8, 18)) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        overlay = PianoOverlay(this)
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 18, 22, 12)
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xD9050812.toInt(), 0x00050812))
        }
        top.addView(TextView(this).apply {
            text = "AIR PIANO  X"; textSize = 23f; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = 0.08f
        })
        top.addView(TextView(this).apply {
            text = "PINCH • PLUCK • PLAY"; textSize = 10f; letterSpacing = 0.22f
            setTextColor(Color.rgb(62, 226, 255))
        })
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val bottom = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(12, 8, 12, 18)
            setBackgroundColor(0xB8050812.toInt())
        }
        bottom.addView(TextView(this).apply {
            text = "PINCH THUMB + INDEX  •  MOVE ACROSS A STRING"
            textSize = 10f; letterSpacing = 0.06f; setTextColor(Color.WHITE)
        })
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                    .setRunningMode(RunningMode.VIDEO).setNumHands(2)
                    .setMinHandDetectionConfidence(0.58f)
                    .setMinHandPresenceConfidence(0.55f)
                    .setMinTrackingConfidence(0.55f).build()
                handLandmarker = HandLandmarker.createFromOptions(this, options)
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(cameraExecutor) { image ->
                    try {
                        val raw = image.toBitmap()
                        val matrix = Matrix().apply {
                            postRotate(image.imageInfo.rotationDegrees.toFloat())
                            postScale(-1f, 1f)
                        }
                        val bitmap = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                        val result = handLandmarker?.detectForVideo(
                            BitmapImageBuilder(bitmap).build(), SystemClock.uptimeMillis())
                        if (result != null) runOnUiThread { overlay.updateHands(result) }
                        if (bitmap !== raw) bitmap.recycle()
                        if (!raw.isRecycled) raw.recycle()
                    } catch (_: Exception) {
                        runOnUiThread { overlay.setStatus("Tracking paused — check lighting") }
                    } finally { image.close() }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                overlay.setStatus("Show your hands in front of the camera")
            } catch (e: Exception) {
                overlay.setStatus("Camera / tracker error: ${e.message ?: "unknown"}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        cameraExecutor.shutdown()
        handLandmarker?.close()
        super.onDestroy()
    }
}

private data class HandPoint(val x: Float, val y: Float, val pinched: Boolean)
private data class Pulse(val stringIndex: Int, val time: Long, val x: Float)

private class PianoOverlay(context: android.content.Context) : View(context) {
    private val audioExecutor = Executors.newSingleThreadExecutor()
    private val previous = mutableMapOf<Int, HandPoint>()
    private val lastPlayed = LongArray(8)
    private val pulses = mutableListOf<Pulse>()
    private var status = "INITIALIZING HAND TRACKING"
    private val notes = arrayOf("C4", "D4", "E4", "F4", "G4", "A4", "B4", "C5")
    private val frequencies = doubleArrayOf(261.63, 293.66, 329.63, 349.23, 392.00, 440.00, 493.88, 523.25)
    private val colors = intArrayOf(
        Color.rgb(50, 220, 255), Color.rgb(87, 174, 255),
        Color.rgb(135, 132, 255), Color.rgb(190, 116, 255),
        Color.rgb(239, 105, 220), Color.rgb(255, 125, 174),
        Color.rgb(255, 169, 112), Color.rgb(255, 220, 115)
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setStatus(value: String) { status = value; postInvalidate() }

    fun updateHands(result: HandLandmarkerResult) {
        val now = SystemClock.elapsedRealtime()
        val seen = mutableSetOf<Int>()
        result.landmarks().forEachIndexed { hand, points ->
            if (points.size < 21) return@forEachIndexed
            seen.add(hand)
            val thumb = points[4]
            val tip = points[8]
            val x = tip.x().coerceIn(0f, 1f)
            val y = tip.y().coerceIn(0f, 1f)
            val pinch = hypot(thumb.x() - tip.x(), thumb.y() - tip.y()) < 0.075f
            val current = HandPoint(x, y, pinch)
            val old = previous[hand]
            if (old != null && pinch && old.pinched && x in 0.08f..0.92f) {
                for (i in 0 until 8) {
                    val lineY = lineY(i)
                    val crossed = (old.y < lineY && y >= lineY) || (old.y > lineY && y <= lineY)
                    if (crossed && now - lastPlayed[i] > 170L) {
                        lastPlayed[i] = now
                        pulses.add(Pulse(i, now, x))
                        val speed = abs(y - old.y).coerceIn(0.025f, 0.20f)
                        val pitch = frequencies[i] * (1.0 + speed.toDouble() * 0.08)
                        audioExecutor.execute { PianoAudio.play(pitch) }
                    }
                }
            }
            previous[hand] = current
        }
        previous.keys.toList().filter { it !in seen }.forEach { previous.remove(it) }
        status = "LIVE TRACKING  •  ${seen.size}/2 HANDS"
        postInvalidate()
    }

    private fun lineY(index: Int): Float = 0.31f + index * 0.052f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val now = SystemClock.elapsedRealtime()
        pulses.removeAll { now - it.time > 480L }

        // Fixed eight-string playing field, matching the reference layout.
        for (i in 0 until 8) {
            val y = lineY(i) * h
            val c = colors[i]
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = c
            paint.alpha = 22
            paint.strokeWidth = 22f
            canvas.drawLine(w * 0.13f, y, w * 0.91f, y, paint)
            paint.alpha = 70
            paint.strokeWidth = 8f
            canvas.drawLine(w * 0.13f, y, w * 0.91f, y, paint)
            paint.alpha = 235
            paint.strokeWidth = 2.2f
            canvas.drawLine(w * 0.13f, y, w * 0.91f, y, paint)
            paint.style = Paint.Style.FILL
            paint.alpha = 255
            canvas.drawCircle(w * 0.13f, y, 3.5f, paint)
            canvas.drawCircle(w * 0.91f, y, 3.5f, paint)
            paint.color = Color.WHITE
            paint.alpha = 225
            paint.textSize = 12f
            paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            canvas.drawText(notes[i], w * 0.035f, y + 4f, paint)
        }

        // Pluck ripples.
        pulses.forEach { pulse ->
            val age = (now - pulse.time).toFloat() / 480f
            val radius = 8f + age * 48f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f * (1f - age)
            paint.color = colors[pulse.stringIndex]
            paint.alpha = (255 * (1f - age)).toInt()
            canvas.drawCircle(pulse.x * w, lineY(pulse.stringIndex) * h, radius, paint)
        }

        // Hand fingertip markers.
        previous.values.forEachIndexed { index, p ->
            paint.style = Paint.Style.FILL
            paint.color = if (p.pinched) Color.WHITE else Color.rgb(65, 225, 255)
            paint.alpha = 235
            canvas.drawCircle(p.x * w, p.y * h, if (p.pinched) 8f else 5f, paint)
            if (p.pinched) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2f
                paint.color = Color.WHITE
                canvas.drawCircle(p.x * w, p.y * h, 16f, paint)
            }
        }

        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.alpha = 235
        paint.textSize = 11f
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        canvas.drawText(status, 22f, h - 66f, paint)
        paint.color = Color.rgb(65, 225, 255)
        paint.alpha = 200
        paint.textSize = 9f
        canvas.drawText("8 AIR STRINGS  /  PINCH AND STRUM", 22f, h - 49f, paint)
        postInvalidateDelayed(32L)
    }
}

private object PianoAudio {
    fun play(frequency: Double) {
        val rate = 44100
        val count = (rate * 0.42).toInt()
        val samples = ShortArray(count)
        for (i in samples.indices) {
            val t = i.toDouble() / rate
            val envelope = exp(-t * 6.5) * (1.0 - exp(-t * 85.0))
            val wave = sin(2.0 * Math.PI * frequency * t) +
                0.28 * sin(4.0 * Math.PI * frequency * t) +
                0.10 * sin(6.0 * Math.PI * frequency * t)
            samples[i] = (wave * envelope * 10500.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC).build()
            track.write(samples, 0, samples.size)
            track.setNotificationMarkerPosition(samples.size)
            track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack) { t.release() }
                override fun onPeriodicNotification(t: AudioTrack) {}
            })
            track.play()
        } catch (_: Exception) { }
    }
}
