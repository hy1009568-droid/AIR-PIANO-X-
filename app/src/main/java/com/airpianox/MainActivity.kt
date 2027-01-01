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
            text = "DRAW • TOUCH • PLAY"; textSize = 10f; letterSpacing = 0.22f
            setTextColor(Color.rgb(62, 226, 255))
        })
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val bottom = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(12, 8, 12, 18)
            setBackgroundColor(0xB8050812.toInt())
        }
        bottom.addView(TextView(this).apply {
            text = "PINCH + DRAG TO DRAW  •  TOUCH A LINE TO PLAY"
            textSize = 10f; letterSpacing = 0.04f; setTextColor(Color.WHITE)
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
                overlay.setStatus("Show both hands and pinch thumb + index")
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

private data class Point2(val x: Float, val y: Float)
private data class HandState(
    var pinching: Boolean = false,
    var anchor: Point2? = null,
    var tip: Point2? = null,
    var lastTouch: Long = 0L
)
private data class AirString(
    val a: Point2, val b: Point2, val color: Int, val frequency: Double,
    val label: String, val owner: Int, var lastPlayed: Long = 0L
)
private data class Spark(val x: Float, val y: Float, val color: Int, val time: Long)

private class PianoOverlay(context: android.content.Context) : View(context) {
    private val audioExecutor = Executors.newSingleThreadExecutor()
    private val hands = mutableMapOf<Int, HandState>()
    private val strings = mutableListOf<AirString>()
    private val sparks = mutableListOf<Spark>()
    private var status = "INITIALIZING HAND TRACKING"
    private val palette = intArrayOf(
        Color.rgb(91, 235, 255), Color.rgb(116, 190, 255),
        Color.rgb(166, 151, 255), Color.rgb(218, 137, 255),
        Color.rgb(255, 132, 205), Color.rgb(255, 171, 125),
        Color.rgb(255, 220, 125), Color.rgb(145, 255, 207)
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setStatus(value: String) { status = value; postInvalidate() }

    private fun midpoint(a: Point2, b: Point2) = Point2((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    private fun distance(a: Point2, b: Point2) = hypot(a.x - b.x, a.y - b.y)

    fun updateHands(result: HandLandmarkerResult) {
        val now = SystemClock.elapsedRealtime()
        val seen = mutableSetOf<Int>()
        result.landmarks().forEachIndexed { hand, landmarks ->
            if (landmarks.size < 21) return@forEachIndexed
            seen.add(hand)
            val thumb = Point2(landmarks[4].x(), landmarks[4].y())
            val index = Point2(landmarks[8].x(), landmarks[8].y())
            val center = midpoint(thumb, index)
            val pinch = distance(thumb, index) < 0.065f
            val state = hands.getOrPut(hand) { HandState() }
            state.tip = index

            if (pinch && !state.pinching) {
                state.anchor = center
                state.pinching = true
            } else if (pinch && state.pinching) {
                // Keep the first point fixed while the pinched fingers draw through the air.
            } else if (!pinch && state.pinching) {
                val start = state.anchor
                if (start != null && distance(start, center) > 0.075f) {
                    val length = distance(start, center)
                    val midi = (48 + ((length.coerceIn(0.075f, 0.78f) - 0.075f) / 0.705f * 36f)).roundToInt()
                    val frequency = 440.0 * 2.0.pow((midi - 69) / 12.0)
                    val note = noteName(midi)
                    val color = palette[(strings.size + hand * 3) % palette.size]
                    strings.add(AirString(start, center, color, frequency, note, hand))
                    if (strings.size > 24) strings.removeAt(0)
                }
                state.pinching = false
                state.anchor = null
            }

            // A relaxed index fingertip touching a saved string plucks it.
            if (!pinch) {
                strings.forEach { line ->
                    val d = pointToSegmentDistance(index, line.a, line.b)
                    if (d < 0.028f && now - line.lastPlayed > 240L && now - state.lastTouch > 150L) {
                        line.lastPlayed = now
                        state.lastTouch = now
                        sparks.add(Spark(index.x, index.y, line.color, now))
                        audioExecutor.execute { PianoAudio.play(line.frequency) }
                    }
                }
            }
        }
        hands.keys.toList().filter { it !in seen }.forEach { hands.remove(it) }
        status = "LIVE TRACKING  •  ${seen.size}/2 HANDS  •  ${strings.size} STRINGS"
        postInvalidate()
    }

    private fun noteName(midi: Int): String {
        val names = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
        return names[Math.floorMod(midi, 12)] + (midi / 12 - 1)
    }

    private fun pointToSegmentDistance(p: Point2, a: Point2, b: Point2): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val denom = dx * dx + dy * dy
        if (denom < 0.000001f) return distance(p, a)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / denom).coerceIn(0f, 1f)
        return distance(p, Point2(a.x + t * dx, a.y + t * dy))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val now = SystemClock.elapsedRealtime()
        sparks.removeAll { now - it.time > 420L }

        // Saved strings are free-positioned and keep the length selected by the drawing gesture.
        strings.forEach { line ->
            val ax = line.a.x * w; val ay = line.a.y * h
            val bx = line.b.x * w; val by = line.b.y * h
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = line.color
            paint.alpha = 24; paint.strokeWidth = 20f
            canvas.drawLine(ax, ay, bx, by, paint)
            paint.alpha = 90; paint.strokeWidth = 7f
            canvas.drawLine(ax, ay, bx, by, paint)
            paint.alpha = 245; paint.strokeWidth = 2.2f
            canvas.drawLine(ax, ay, bx, by, paint)
            paint.style = Paint.Style.FILL
            paint.alpha = 255
            canvas.drawCircle(ax, ay, 3.5f, paint)
            canvas.drawCircle(bx, by, 3.5f, paint)
            paint.color = Color.WHITE; paint.textSize = 10f; paint.alpha = 235
            paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val mx = (ax + bx) / 2f; val my = (ay + by) / 2f
            canvas.drawText(line.label, mx + 5f, my - 7f, paint)
        }

        // Live drawing previews for either hand.
        hands.values.forEachIndexed { i, hand ->
            val start = hand.anchor
            val end = hand.tip
            if (hand.pinching && start != null && end != null) {
                val color = palette[i % palette.size]
                paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND
                paint.color = color; paint.alpha = 35; paint.strokeWidth = 20f
                canvas.drawLine(start.x * w, start.y * h, end.x * w, end.y * h, paint)
                paint.alpha = 245; paint.strokeWidth = 2.5f
                canvas.drawLine(start.x * w, start.y * h, end.x * w, end.y * h, paint)
            }
            val tip = hand.tip
            if (tip != null) {
                paint.style = Paint.Style.FILL
                paint.color = if (hand.pinching) Color.WHITE else Color.rgb(76, 229, 255)
                paint.alpha = 245
                canvas.drawCircle(tip.x * w, tip.y * h, if (hand.pinching) 7f else 5f, paint)
                if (hand.pinching) {
                    paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f
                    canvas.drawCircle(tip.x * w, tip.y * h, 14f, paint)
                }
            }
        }

        sparks.forEach { spark ->
            val age = (now - spark.time).toFloat() / 420f
            paint.style = Paint.Style.STROKE; paint.color = spark.color
            paint.alpha = (255 * (1f - age)).toInt()
            paint.strokeWidth = 2.5f * (1f - age)
            canvas.drawCircle(spark.x * w, spark.y * h, 8f + age * 38f, paint)
        }

        paint.style = Paint.Style.FILL; paint.color = Color.WHITE; paint.alpha = 235
        paint.textSize = 11f; paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        canvas.drawText(status, 18f, h - 65f, paint)
        paint.color = Color.rgb(76, 229, 255); paint.alpha = 210; paint.textSize = 9f
        canvas.drawText("PINCH + DRAG TO CREATE  /  TOUCH TO PLUCK", 18f, h - 48f, paint)
        postInvalidateDelayed(32L)
    }
}

private object PianoAudio {
    fun play(frequency: Double) {
        val rate = 44100
        val count = (rate * 0.55).toInt()
        val samples = ShortArray(count)
        for (i in samples.indices) {
            val t = i.toDouble() / rate
            val envelope = exp(-t * 5.0) * (1.0 - exp(-t * 75.0))
            val wave = sin(2.0 * Math.PI * frequency * t) +
                0.25 * sin(4.0 * Math.PI * frequency * t) +
                0.08 * sin(6.0 * Math.PI * frequency * t)
            samples[i] = (wave * envelope * 10000.0).toInt().coerceIn(-32768, 32767).toShort()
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
