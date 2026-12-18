package com.kbts.roadhud

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Rational
import android.util.Size
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlin.math.hypot
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val st = HudState()
    private lateinit var prefs: SharedPreferences
    private lateinit var pv: PreviewView
    private lateinit var recBtn: TextView
    private lateinit var pauseBtn: TextView
    private var cam: Camera? = null
    private var vc: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    @Volatile private var rel = 0
    private var inited = false
    private var wantRec = false
    private var rotating = false
    private var fallback = false
    private var errs = 0
    private var elapsedBase = 0L
    private var treeUri: Uri? = null
    private var curPfd: ParcelFileDescriptor? = null
    private var csv: OutputStream? = null
    private var lastLoc: Location? = null
    private var lastPath: Location? = null
    private var lastGps = 0L
    private var odo = 0f
    private var altBase = Double.NaN
    @Volatile private var dispRot = Surface.ROTATION_90
    private var chunkMin = 15
    private var autoDim = true
    private var dimmed = false
    private var swallow = false
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private class CamLife : LifecycleOwner {
        private val reg = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = reg
        fun set(s: Lifecycle.State) { reg.currentState = s }
    }
    private val camLife = CamLife()
    private var hyperMode = false
    private var hypSpeed = 16
    private var hChunkMin = 120
    private var micOn = true
    private var hyp: HyperRecorder? = null
    private var hypPrev = 0L
    private var hypLast = 0L
    private var hypSeg = 0L
    private var hypReal = 0L
    private var hypN = 0
    private val hyperEx = Executors.newSingleThreadExecutor()
    private val colors = listOf("Green" to 0xFF2EE66B.toInt(), "Yellow" to 0xFFFFD60A.toInt(), "Cyan" to 0xFF00E5FF.toInt(),
        "Orange" to 0xFFFF9500.toInt(), "White" to Color.WHITE, "Red" to 0xFFFF3B30.toInt())

    private val permReq = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { init() }
    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            treeUri = uri; prefs.edit().putString("tree", uri.toString()).apply(); toast("Recordings will save to the chosen folder")
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("hud", 0)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        loadCfg(); buildUi()
        val want = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        val need = want.filter { !granted(it) }
        if (need.isEmpty()) init() else permReq.launch(need.toTypedArray())
    }

    private fun loadCfg() {
        st.mph = prefs.getBoolean("mph", false); st.date = prefs.getBoolean("date", false)
        st.color = colors[prefs.getInt("color", 0).coerceIn(0, colors.lastIndex)].second
        chunkMin = prefs.getInt("chunk", 15); autoDim = prefs.getBoolean("dim", true)
        hyperMode = prefs.getBoolean("hyper", false); hypSpeed = prefs.getInt("hspeed", 16); hChunkMin = prefs.getInt("hchunk", 120)
        micOn = prefs.getBoolean("mic", true); st.mapM = prefs.getInt("mapm", 1000)
        treeUri = prefs.getString("tree", null)?.let { Uri.parse(it) }
    }

    private fun circle(txt: String, size: Int, sp: Float, bg: Int) = TextView(this).apply {
        text = txt; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = sp
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
    }

    private fun buildUi() {
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        pv = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        val box = Box(this)
        box.addView(pv, android.widget.FrameLayout.LayoutParams(-1, -1))
        box.addView(HudView(this, st), android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(box, android.widget.FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val gear = circle("⚙", 52, 26f, 0x66000000).apply { setOnClickListener { showSettings() } }
        root.addView(gear, android.widget.FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(10), dp(14), 0) })
        pauseBtn = circle("❚❚", 48, 16f, 0x99000000.toInt()).apply { visibility = View.GONE; setOnClickListener { togglePause() } }
        recBtn = circle("", 72, 26f, Color.WHITE).apply { setOnClickListener { if (wantRec) stopRec() else startRec() } }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(pauseBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(18) })
            addView(recBtn, LinearLayout.LayoutParams(dp(72), dp(72)))
        }
        root.addView(col, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(14) })
        setContentView(root)
    }

    private fun updateRecUi() {
        (recBtn.background as GradientDrawable).setColor(if (wantRec) 0xFFE53935.toInt() else Color.WHITE)
        recBtn.text = if (wantRec) "■" else ""
        pauseBtn.visibility = if (wantRec) View.VISIBLE else View.GONE
        pauseBtn.text = if (st.paused) "▶" else "❚❚"
    }

    private fun init() {
        if (inited) return
        if (!granted(Manifest.permission.CAMERA)) { toast("Camera permission is required"); return }
        inited = true; bindCamera(); startLoc(); startG(); ui.post(placeLoop)
    }

    @Suppress("DEPRECATION")
    private fun bindCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            val rot = windowManager.defaultDisplay.rotation
            val rs = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()
            val preview = Preview.Builder().setResolutionSelector(rs).setTargetRotation(rot).build().also { it.setSurfaceProvider(pv.surfaceProvider) }
            val g = UseCaseGroup.Builder().addUseCase(preview).setViewPort(ViewPort.Builder(Rational(16, 9), rot).build())
            if (hyperMode) {
                vc = null
                val ia = ImageAnalysis.Builder().setResolutionSelector(ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).setTargetRotation(rot).build()
                ia.setAnalyzer(hyperEx, analyzer)
                g.addUseCase(ia)
            } else {
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)))
                    .setTargetVideoEncodingBitRate(16_000_000).build()
                val v = VideoCapture.Builder(recorder).setTargetRotation(rot).build(); vc = v
                val ht = HandlerThread("hud").also { it.start() }
                val fx = OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, Handler(ht.looper)) { it.printStackTrace() }
                fx.setOnDrawListener { fr ->
                    val c = fr.overlayCanvas; val w = fr.size.width; val h = fr.size.height
                    c.drawColor(0, PorterDuff.Mode.CLEAR)
                    c.save(); if (rel == 180) c.rotate(180f, w / 2f, h / 2f)
                    Hud.draw(c, w, h, st); c.restore(); true
                }
                g.addUseCase(v).addEffect(fx)
            }
            camLife.set(Lifecycle.State.STARTED)
            val prov = f.get(); prov.unbindAll()
            cam = prov.bindToLifecycle(camLife, CameraSelector.DEFAULT_BACK_CAMERA, g.build())
            rel = cam!!.cameraInfo.getSensorRotationDegrees(rot); dispRot = rot
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------- recording ----------
    private fun startRec() {
        if (cam == null || (hyperMode && vc != null) || (!hyperMode && vc == null)) { toast("Camera not ready yet"); return }
        wantRec = true; fallback = false; errs = 0; elapsedBase = 0; rotating = false
        st.dist = 0f; st.max = 0f; st.gmax = 0f; st.gain = 0f; st.grade = 0f; altBase = Double.NaN; st.path.clear(); st.prof.clear(); lastLoc = null; lastPath = null
        st.hyper = if (hyperMode) hypSpeed else 0
        st.rec = true; st.paused = false; st.elapsed = 0; updateRecUi(); wake()
        try { ContextCompat.startForegroundService(this, Intent(this, RecService::class.java)) } catch (_: Exception) {}
        if (hyperMode) { hypPrev = 0; hypLast = 0; hypSeg = 0; hypReal = 0; hypN = 0; startHyperSeg() } else startSeg()
    }

    // ---------- hyperlapse ----------
    private fun csvHeader() { try { csv?.write("time,lat,lon,alt_m,speed,heading,trip_m\n".toByteArray()) } catch (_: Exception) { csv = null } }

    private fun openDest(name: String): ParcelFileDescriptor? {
        val t = treeUri
        if (t != null && !fallback) try {
            val dir = DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t))
            val pfd = contentResolver.openFileDescriptor(DocumentsContract.createDocument(contentResolver, dir, "video/mp4", "$name.mp4")!!, "rw")!!
            csv = contentResolver.openOutputStream(DocumentsContract.createDocument(contentResolver, dir, "text/csv", "$name.csv")!!)
            csvHeader(); return pfd
        } catch (e: Exception) { fallback = true; toast("SD card unavailable, saving to phone") }
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.mp4"); put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/MileMemories")
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        val pfd = contentResolver.openFileDescriptor(uri, "rw")
        try {
            val cc = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.csv"); put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/MileMemories")
            }
            contentResolver.insert(MediaStore.Files.getContentUri("external"), cc)?.let { csv = contentResolver.openOutputStream(it) }
        } catch (_: Exception) { csv = null }
        csvHeader(); return pfd
    }

    private fun startHyperSeg() {
        try {
            val name = "MH_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "_" + (++hypN)
            val pfd = openDest(name) ?: throw Exception("could not create file")
            hyp = HyperRecorder(pfd, st, 8_000_000); hypSeg = 0; hypLast = 0
        } catch (e: Exception) {
            if (++errs > 3) { stopRec(); toast("Hyperlapse stopped: $e") } else { fallback = true; startHyperSeg() }
        }
    }

    private val analyzer = ImageAnalysis.Analyzer { img ->
        try {
            val ts = img.imageInfo.timestamp
            val dt = ts - hypPrev; hypPrev = ts
            val on = wantRec && !st.paused
            if (on) { if (dt in 1..500_000_000L) { hypReal += dt; hypSeg += dt }; st.elapsed = hypReal / 1_000_000_000L }
            val h = hyp
            val iv = hypSpeed * 33_333_333L
            if (on && h != null && ts - hypLast >= iv) {
                hypLast = if (ts - hypLast > 2 * iv) ts else hypLast + iv
                val bmp = img.toBitmap()
                try { h.add(bmp, img.imageInfo.rotationDegrees) } finally { bmp.recycle() }
                if (hypSeg >= hChunkMin * 60_000_000_000L) {
                    hyp = null; h.finish()
                    ui.post { try { csv?.close() } catch (_: Exception) {}; csv = null; if (wantRec) startHyperSeg() }
                }
            }
        } catch (e: Exception) {
            val h = hyp; hyp = null
            try { h?.finish() } catch (_: Exception) {}
            ui.post {
                if (wantRec) {
                    fallback = true; try { csv?.close() } catch (_: Exception) {}; csv = null
                    if (++errs > 3) { stopRec(); toast("Hyperlapse stopped: $e") } else startHyperSeg()
                }
            }
        } finally { img.close() }
    }

    @SuppressLint("MissingPermission")
    private fun startSeg() {
        val v = vc ?: return
        val name = "MM_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        var pr: PendingRecording? = null
        val t = treeUri
        if (t != null && !fallback) try {
            val dir = DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t))
            val doc = DocumentsContract.createDocument(contentResolver, dir, "video/mp4", "$name.mp4")!!
            val pfd = contentResolver.openFileDescriptor(doc, "rw")!!
            curPfd = pfd
            pr = v.output.prepareRecording(this, FileDescriptorOutputOptions.Builder(pfd).build())
            csv = contentResolver.openOutputStream(DocumentsContract.createDocument(contentResolver, dir, "text/csv", "$name.csv")!!)
        } catch (e: Exception) { fallback = true; curPfd?.close(); curPfd = null; toast("SD card unavailable, saving to phone") }
        if (pr == null) {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.mp4"); put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/MileMemories")
            }
            pr = v.output.prepareRecording(this, MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build())
            try {
                val cc = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.csv"); put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/MileMemories")
                }
                contentResolver.insert(MediaStore.Files.getContentUri("external"), cc)?.let { csv = contentResolver.openOutputStream(it) }
            } catch (e: Exception) { csv = null }
        }
        try { csv?.write("time,lat,lon,alt_m,speed,heading,trip_m\n".toByteArray()) } catch (e: Exception) { csv = null }
        if (micOn && granted(Manifest.permission.RECORD_AUDIO)) pr = pr.withAudioEnabled()
        recording = pr.start(ContextCompat.getMainExecutor(this)) { e -> onEvent(e) }
    }

    private fun onEvent(e: VideoRecordEvent) {
        if (e is VideoRecordEvent.Status) {
            val s = e.recordingStats.recordedDurationNanos / 1_000_000_000
            st.elapsed = elapsedBase + s
            if (!rotating && wantRec && s >= chunkMin * 60L) { rotating = true; recording?.stop() }
        } else if (e is VideoRecordEvent.Finalize) {
            try { curPfd?.close() } catch (_: Exception) {}; curPfd = null
            try { csv?.close() } catch (_: Exception) {}; csv = null
            elapsedBase += e.recordingStats.recordedDurationNanos / 1_000_000_000
            rotating = false
            if (!wantRec) return
            if (e.hasError()) {
                if (++errs > 3) { stopRec(); toast("Recording stopped (error ${e.error})"); return }
                if (treeUri != null && !fallback) { fallback = true; toast("SD card unavailable, saving to phone") }
            } else errs = 0
            startSeg()
        }
    }

    private fun togglePause() {
        val r = recording
        if (r != null) { if (st.paused) r.resume() else r.pause() } else if (!hyperMode) return
        st.paused = !st.paused; updateRecUi()
    }

    private fun stopRec() {
        wantRec = false; st.rec = false; st.paused = false; st.hyper = 0; updateRecUi()
        recording?.stop(); recording = null; ui.removeCallbacks(dimR); setBright(-1f)
        val h = hyp; hyp = null
        if (h != null) { hyperEx.execute { try { h.finish() } catch (_: Exception) {} }; try { csv?.close() } catch (_: Exception) {}; csv = null }
        stopService(Intent(this, RecService::class.java))
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) camLife.set(Lifecycle.State.CREATED)
    }

    override fun onStart() { super.onStart(); if (inited) camLife.set(Lifecycle.State.STARTED) }
    override fun onStop() { if (!wantRec && inited) camLife.set(Lifecycle.State.CREATED); super.onStop() }

    // ---------- G-force (phone mounted in landscape, camera facing forward) ----------
    private val gl = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val gx = (if (dispRot == Surface.ROTATION_270) e.values[1] else -e.values[1]) / 9.81f
            val gy = e.values[2] / 9.81f
            st.gx += (gx - st.gx) * 0.2f; st.gy += (gy - st.gy) * 0.2f
            if (wantRec && !st.paused) { val gm = hypot(st.gx, st.gy); if (gm > st.gmax) st.gmax = gm }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    private fun startG() {
        val sm = getSystemService(SensorManager::class.java)
        sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let { sm.registerListener(gl, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    // ---------- GPS + place name ----------
    private val loc = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            if (l.provider == LocationManager.NETWORK_PROVIDER) {   // quick Wi-Fi/mobile position until GPS locks
                if (System.currentTimeMillis() - lastGps > 15000) { st.lat = l.latitude; st.lon = l.longitude }
                return
            }
            lastGps = System.currentTimeMillis()
            if (l.accuracy > 50f) return
            st.lat = l.latitude; st.lon = l.longitude
            if (l.hasSpeed()) st.speed = l.speed
            if (wantRec && !st.paused && st.speed > st.max) st.max = st.speed
            if (st.speed > 1f && l.hasBearing()) st.hdg = l.bearing
            if (l.hasAltitude()) st.alt = if (st.alt.isNaN()) l.altitude else st.alt * 0.8 + l.altitude * 0.2
            if (wantRec && !st.paused && !st.alt.isNaN()) {   // elevation gain, ignoring GPS jitter under 3 m
                if (altBase.isNaN()) altBase = st.alt
                val da = st.alt - altBase
                if (da >= 3.0) { st.gain += da.toFloat(); altBase = st.alt } else if (da <= -3.0) altBase = st.alt
            }
            val last = lastLoc; val d = if (last == null) 0f else last.distanceTo(l)
            if (last == null || d >= 3f) { odo += d; if (wantRec && !st.paused) st.dist += d; lastLoc = l }
            val lp = lastPath
            if (lp == null || lp.distanceTo(l) >= 10f) {
                lastPath = l; st.path.add(doubleArrayOf(l.latitude, l.longitude)); if (st.path.size > 800) st.path.removeAt(0)
                if (!st.alt.isNaN() && (st.prof.isEmpty() || odo - st.prof.last()[0] >= 20f)) {
                    st.prof.add(floatArrayOf(odo, st.alt.toFloat())); if (st.prof.size > 120) st.prof.removeAt(0)
                    val ref = st.prof.lastOrNull { odo - it[0] >= 60f }
                    if (ref != null) st.grade = st.grade * 0.7f + ((st.alt.toFloat() - ref[1]) / (odo - ref[0]) * 100f).coerceIn(-30f, 30f) * 0.3f
                }
            }
            if (wantRec && !st.paused) try {
                csv?.write("${System.currentTimeMillis()},${l.latitude},${l.longitude},${l.altitude},${st.speed * 3.6f},${st.hdg},${st.dist.toInt()}\n".toByteArray()); csv?.flush()
            } catch (_: Exception) {}
        }
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
        @Deprecated("Deprecated in Java") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
    }

    @SuppressLint("MissingPermission")
    private fun startLoc() {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) { toast("Location permission is needed for speed and altitude"); return }
        val lm = getSystemService(LocationManager::class.java)
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, loc, Looper.getMainLooper())
        try { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, loc, Looper.getMainLooper()) } catch (_: Exception) {}
    }

    private val placeLoop = object : Runnable {
        override fun run() {
            val la = st.lat; val lo = st.lon
            if (!la.isNaN()) io.execute {
                try {
                    val cn = URL("https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=16&lat=$la&lon=$lo").openConnection() as HttpURLConnection
                    cn.setRequestProperty("User-Agent", "RoadHUD/2.0"); cn.connectTimeout = 5000; cn.readTimeout = 5000
                    val a = JSONObject(cn.inputStream.bufferedReader().readText()).optJSONObject("address")
                    if (a != null) {
                        val town = listOf("town", "city", "village", "suburb", "county").map { a.optString(it) }.firstOrNull { it.isNotEmpty() } ?: ""
                        st.place = listOf(a.optString("road"), town).filter { it.isNotEmpty() }.joinToString(", ")
                    }
                } catch (_: Exception) { st.place = Towns.nearest(la, lo) }
            }
            ui.postDelayed(this, if (st.place.isEmpty()) 5000 else 25000)
        }
    }

    // ---------- auto-dim ----------
    private val dimR = Runnable { if (wantRec && autoDim) { setBright(0.01f); dimmed = true } }
    private fun setBright(b: Float) { window.attributes = window.attributes.apply { screenBrightness = b } }
    private fun wake() { setBright(-1f); dimmed = false; ui.removeCallbacks(dimR); if (wantRec && autoDim) ui.postDelayed(dimR, 30000) }
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) { swallow = dimmed; wake() }
        if (swallow) { if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) swallow = false; return true }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- settings ----------
    private fun showSettings() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        fun row(label: String, v: View) = col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4))
            addView(TextView(this@MainActivity).apply { text = label; textSize = 16f }, LinearLayout.LayoutParams(0, -2, 1f)); addView(v)
        })
        fun spin(items: List<String>, sel: Int, on: (Int) -> Unit) = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items); setSelection(sel)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = on(pos)
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        row("Speed unit", spin(listOf("km/h", "mph"), if (st.mph) 1 else 0) { st.mph = it == 1; prefs.edit().putBoolean("mph", st.mph).apply() })
        row("HUD color", spin(colors.map { it.first }, prefs.getInt("color", 0)) { st.color = colors[it].second; prefs.edit().putInt("color", it).apply() })
        row("New file every", spin(listOf("3 min", "5 min", "10 min", "15 min"), listOf(3, 5, 10, 15).indexOf(chunkMin).coerceAtLeast(3)) {
            chunkMin = listOf(3, 5, 10, 15)[it]; prefs.edit().putInt("chunk", chunkMin).apply() })
        row("Show date", CheckBox(this).apply { isChecked = st.date; setOnCheckedChangeListener { _, c -> st.date = c; prefs.edit().putBoolean("date", c).apply() } })
        row("Dim screen while recording", CheckBox(this).apply { isChecked = autoDim; setOnCheckedChangeListener { _, c -> autoDim = c; prefs.edit().putBoolean("dim", c).apply() } })
        row("Mode", spin(listOf("Normal video", "Hyperlapse"), if (hyperMode) 1 else 0) { v ->
            val hm = v == 1
            if (hm != hyperMode) { hyperMode = hm; prefs.edit().putBoolean("hyper", hm).apply(); if (!wantRec && inited) bindCamera() }
        }.apply { isEnabled = !wantRec })
        row("Hyperlapse speed", spin(listOf("4x", "8x", "16x", "32x", "64x"), listOf(4, 8, 16, 32, 64).indexOf(hypSpeed).coerceAtLeast(2)) {
            hypSpeed = listOf(4, 8, 16, 32, 64)[it]; prefs.edit().putInt("hspeed", hypSpeed).apply() })
        row("Hyperlapse file every", spin(listOf("1 hour", "2 hours", "4 hours", "8 hours"), listOf(60, 120, 240, 480).indexOf(hChunkMin).coerceAtLeast(1)) {
            hChunkMin = listOf(60, 120, 240, 480)[it]; prefs.edit().putInt("hchunk", hChunkMin).apply() })
        row("Record sound", CheckBox(this).apply { isChecked = micOn; setOnCheckedChangeListener { _, c -> micOn = c; prefs.edit().putBoolean("mic", c).apply() } })
        row("Map width", spin(listOf("500 m", "1 km", "2 km", "5 km"), listOf(500, 1000, 2000, 5000).indexOf(st.mapM).coerceAtLeast(1)) {
            st.mapM = listOf(500, 1000, 2000, 5000)[it]; prefs.edit().putInt("mapm", st.mapM).apply() })
        val where = TextView(this).apply { textSize = 14f; text = if (treeUri != null) "Saving to: chosen folder (SD card)" else "Saving to: phone (Movies/MileMemories)" }
        col.addView(where)
        col.addView(Button(this).apply { text = "Choose SD card folder"; setOnClickListener {
            toast("On the SD card, make a new folder (e.g. RoadHUD), open it, then tap Use this folder"); pick.launch(null) } })
        col.addView(Button(this).apply { text = "Use phone storage"; setOnClickListener {
            treeUri = null; prefs.edit().remove("tree").apply(); where.text = "Saving to: phone (Movies/MileMemories)" } })
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Settings").setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Done", null).show()
    }

    override fun onDestroy() {
        try { getSystemService(LocationManager::class.java).removeUpdates(loc) } catch (_: Exception) {}
        try { getSystemService(SensorManager::class.java).unregisterListener(gl) } catch (_: Exception) {}
        ui.removeCallbacksAndMessages(null); super.onDestroy()
    }
}

// Centered window that is always exactly 16:9, so the live HUD matches the recorded frame.
class Box(ctx: Context) : android.widget.FrameLayout(ctx) {
    override fun onMeasure(wm: Int, hm: Int) {
        val w = MeasureSpec.getSize(wm); val h = MeasureSpec.getSize(hm)
        val bw = if (w * 9 > h * 16) h * 16 / 9 else w
        super.onMeasure(MeasureSpec.makeMeasureSpec(bw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(bw * 9 / 16, MeasureSpec.EXACTLY))
    }
}

// Live HUD drawn on top of the camera preview.
class HudView(ctx: Context, private val st: HudState) : View(ctx) {
    override fun onDraw(c: Canvas) { Hud.draw(c, width, height, st); postInvalidateDelayed(50) }
}
