package com.airpianox

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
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
import androidx.camera.core.CameraSelector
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
    private lateinit var overlay: StringOverlay
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var handLandmarker: HandLandmarker? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCamera() else overlay.setMessage("Camera permission is required for air gestures")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 9, 20)
        window.navigationBarColor = Color.rgb(5, 9, 20)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(5, 9, 20)) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        overlay = StringOverlay(this)
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 22, 22, 12)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xDD050914.toInt(), 0x00050914)
            )
        }
        top.addView(TextView(this).apply {
            text = "AIR PIANO  X"
            textSize = 24f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        })
        top.addView(TextView(this).apply {
            text = "FREEFORM AIR-STRING INSTRUMENT"
            textSize = 10f; letterSpacing = 0.18f; setTextColor(Color.rgb(50, 223, 255))
        })
        root.addView(top, FrameLayout.LayoutParams(-1, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(14, 10, 14, 26)
            setBackgroundColor(0xCC050914.toInt())
        }
        controls.addView(control("CLEAR STRINGS") { overlay.clearStrings() })
        controls.addView(control("HIDE CAMERA") {
            previewView.visibility = if (previewView.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
        })
        root.addView(controls, FrameLayout.LayoutParams(-1, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun control(label: String, action: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 10f; setTextColor(Color.rgb(50, 223, 255))
        setPadding(18, 14, 18, 14); setOnClickListener { action() }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            try {
                val base = BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build()
                val options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(2)
                    .setMinHandDetectionConfidence(0.55f)
                    .setMinHandPresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .build()
                handLandmarker = HandLandmarker.createFromOptions(this, options)
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { image ->
                    try {
                        val raw = image.toBitmap()
                        val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()); postScale(-1f, 1f) }
                        val bmp = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                        val mpImage = BitmapImageBuilder(bmp).build()
                        val result = handLandmarker?.detectForVideo(mpImage, SystemClock.uptimeMillis())
                        if (result != null) runOnUiThread { overlay.updateHands(result, bmp.width, bmp.height) }
                        bmp.recycle()
                        if (raw !== bmp && !raw.isRecycled) raw.recycle()
                    } catch (_: Exception) {
                    } finally { image.close() }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                overlay.setMessage("Show both hands • pinch + move to draw")
            } catch (e: Exception) {
                overlay.setMessage("Camera / hand tracker error: ${e.message ?: "unknown"}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        handLandmarker?.close()
    }
}

private data class AirString(val points: MutableList<PointF>, val color: Int, var lastPluck: Long = 0L) {
    fun length(): Float {
        var total = 0f
        for (i in 1 until points.size) total += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        return total
    }
}

private class StringOverlay(context: android.content.Context) : View(context) {
    private val strings = mutableListOf<AirString>()
    private var drawing: AirString? = null
    private var previousTips = mutableMapOf<Int, PointF>()
    private var message = "Starting hand tracking…"
    private val palette = intArrayOf(Color.rgb(50, 223, 255), Color.rgb(164, 120, 255), Color.rgb(255, 105, 190), Color.rgb(105, 255, 190))
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var sourceW = 1
    private var sourceH = 1

    fun setMessage(value: String) { message = value; postInvalidate() }
    fun clearStrings() { strings.clear(); drawing = null; invalidate() }

    fun updateHands(result: HandLandmarkerResult, width: Int, height: Int) {
        sourceW = width; sourceH = height
        val now = SystemClock.elapsedRealtime()
        val tips = mutableListOf<Pair<Int, PointF>>()
        result.landmarks().forEachIndexed { handIndex, landmarks ->
            if (landmarks.size < 21) return@forEachIndexed
            val thumb = landmarks[4]
            val index = landmarks[8]
            val thumbPoint = PointF(thumb.x(), thumb.y())
            val indexPoint = PointF(index.x(), index.y())
            val pinch = hypot(thumbPoint.x - indexPoint.x, thumbPoint.y - indexPoint.y) < 0.065f
            if (pinch) {
                val p = PointF(indexPoint.x, indexPoint.y)
                if (drawing == null || (drawing!!.points.isNotEmpty() && distance(drawing!!.points.last(), p) > 0.22f)) {
                    drawing = AirString(mutableListOf(p), palette[strings.size % palette.size])
                    strings.add(drawing!!)
                } else if (drawing!!.points.isNotEmpty()) {
                    val last = drawing!!.points.last()
                    if (distance(last, p) > 0.0025f) drawing!!.points.add(p)
                }
            } else if (drawing != null) {
                drawing = null
            }
            tips.add(handIndex to indexPoint)
        }
        tips.forEach { (hand, tip) ->
            val old = previousTips[hand]
            if (old != null) {
                strings.forEach { line ->
                    if (now - line.lastPluck > 180 && crossesPolyline(old, tip, line.points)) {
                        line.lastPluck = now
                        playPitch(line.length())
                    }
                }
            }
            previousTips[hand] = tip
        }
        if (result.landmarks().isEmpty()) previousTips.clear()
        message = "TRACKING ${result.landmarks().size}/2 HANDS  •  ${strings.size} STRINGS"
        postInvalidate()
    }

    private fun distance(a: PointF, b: PointF) = hypot(a.x - b.x, a.y - b.y)
    private fun crossesPolyline(a: PointF, b: PointF, points: List<PointF>): Boolean {
        for (i in 1 until points.size) {
            val p = points[i - 1]; val q = points[i]
            if (segmentsIntersect(a, b, p, q)) return true
            if (pointSegmentDistance(b, p, q) < 0.012f) return true
        }
        return false
    }
    private fun orient(a: PointF, b: PointF, c: PointF) = (b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x)
    private fun segmentsIntersect(a: PointF, b: PointF, c: PointF, d: PointF): Boolean {
        val o1=orient(a,b,c); val o2=orient(a,b,d); val o3=orient(c,d,a); val o4=orient(c,d,b)
        return o1*o2 <= 0f && o3*o4 <= 0f
    }
    private fun pointSegmentDistance(p: PointF, a: PointF, b: PointF): Float {
        val dx=b.x-a.x; val dy=b.y-a.y
        val den=dx*dx+dy*dy
        if (den < 1e-8f) return distance(p,a)
        val t=(((p.x-a.x)*dx+(p.y-a.y)*dy)/den).coerceIn(0f,1f)
        return distance(p,PointF(a.x+t*dx,a.y+t*dy))
    }
    private fun playPitch(length: Float) {
        val normalized = (length * 1.8f).coerceIn(0.08f, 1f)
        val frequency = 880.0 * 2.0.pow(-normalized.toDouble() * 2.0)
        Thread { PianoAudio.play(frequency) }.start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sx = width.toFloat(); val sy = height.toFloat()
        strings.forEach { line ->
            if (line.points.size < 2) return@forEach
            val path = Path()
            line.points.forEachIndexed { i, p ->
                val x = p.x * sx; val y = p.y * sy
                if (i == 0) path.moveTo(x,y) else path.lineTo(x,y)
            }
            paint.color = line.color; paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 16f; paint.alpha = 28
            canvas.drawPath(path, paint)
            paint.strokeWidth = 6f; paint.alpha = 90; canvas.drawPath(path, paint)
            paint.strokeWidth = 2.5f; paint.alpha = 255; canvas.drawPath(path, paint)
            paint.style = Paint.Style.FILL
            val first=line.points.first(); val last=line.points.last()
            canvas.drawCircle(first.x*sx,first.y*sy,4f,paint); canvas.drawCircle(last.x*sx,last.y*sy,4f,paint)
        }
        paint.style=Paint.Style.FILL; paint.color=Color.WHITE; paint.textSize=28f; paint.typeface=Typeface.DEFAULT_BOLD
        canvas.drawText("AIR PIANO X", 22f, 42f, paint)
        paint.textSize=13f; paint.typeface=Typeface.DEFAULT
        paint.color=Color.rgb(50,223,255); canvas.drawText(message,22f,66f,paint)
        paint.color=Color.WHITE; paint.alpha=180
        canvas.drawText("PINCH + MOVE TO DRAW  •  SWIPE ACROSS A STRING TO PLAY",22f,height-92f,paint)
    }
}

private object PianoAudio {
    fun play(frequency: Double) {
        val sampleRate = 44100
        val count = (sampleRate * 0.32).toInt()
        val samples = ShortArray(count)
        for (i in samples.indices) {
            val t = i.toDouble() / sampleRate
            val envelope = exp(-t * 8.0) * (1.0 - exp(-t * 90.0))
            val fundamental = sin(2.0 * Math.PI * frequency * t)
            val harmonic = 0.22 * sin(4.0 * Math.PI * frequency * t)
            samples[i] = ((fundamental + harmonic) * envelope * 10000.0).toInt().coerceIn(-32768,32767).toShort()
        }
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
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
