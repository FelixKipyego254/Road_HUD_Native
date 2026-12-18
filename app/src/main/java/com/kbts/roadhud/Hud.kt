package com.kbts.roadhud

import android.graphics.*
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.*

class HudState {
    @Volatile var speed = 0f
    @Volatile var hdg = 0f
    @Volatile var alt = Double.NaN
    @Volatile var lat = Double.NaN
    @Volatile var lon = Double.NaN
    @Volatile var dist = 0f
    @Volatile var max = 0f
    @Volatile var gain = 0f
    @Volatile var grade = 0f
    @Volatile var gx = 0f
    @Volatile var gy = 0f
    @Volatile var gmax = 0f
    @Volatile var hyper = 0
    @Volatile var mapM = 1000
    @Volatile var place = ""
    @Volatile var rec = false
    @Volatile var paused = false
    @Volatile var elapsed = 0L
    @Volatile var mph = false
    @Volatile var date = false
    @Volatile var color = 0xFF2EE66B.toInt()
    val path = CopyOnWriteArrayList<DoubleArray>()   // lat, lon
    val prof = CopyOnWriteArrayList<FloatArray>()    // distance, altitude
}

object Hud {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD; setShadowLayer(8f, 0f, 2f, 0xCC000000.toInt())
    }
    private val path = Path()
    private val box = RectF()
    private val tf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val df = SimpleDateFormat("EEE, MMM d yyyy", Locale.getDefault())
    private val dim = 0xFFCCDDEE.toInt()

    private fun t(c: Canvas, s: String, x: Float, y: Float, sz: Float, al: Paint.Align = Paint.Align.LEFT, col: Int = Color.WHITE) {
        p.style = Paint.Style.FILL; p.textSize = sz; p.textAlign = al; p.color = col; c.drawText(s, x, y, p)
    }

    // like t(), but shrinks the text to fit maxW
    private fun fit(c: Canvas, s: String, x: Float, y: Float, sz: Float, al: Paint.Align, maxW: Float, col: Int = Color.WHITE) {
        p.style = Paint.Style.FILL; p.textSize = sz
        val w = p.measureText(s)
        p.textSize = if (w > maxW) sz * maxW / w else sz
        p.textAlign = al; p.color = col; c.drawText(s, x, y, p)
    }

    @Synchronized fun draw(c: Canvas, w: Int, h: Int, s: HudState) {
        c.save(); c.scale(w / 1920f, h / 1080f)
        val acc = s.color; val mph = s.mph
        val k = if (mph) 2.23694f else 3.6f
        val u = if (mph) "mph" else "km/h"
        val sp = s.speed * k
        val B = 1048f   // shared baseline of the bottom row

        // ---- mini-map card (top-left): arrow at centre, trail behind, scale bar, town + coordinates underneath ----
        val mx0 = 40f; val my0 = 40f; val ms = 260f; val mcx = mx0 + ms / 2; val mcy = my0 + ms / 2
        p.clearShadowLayer()
        box.set(mx0, my0, mx0 + ms, my0 + ms)
        p.style = Paint.Style.FILL; p.color = 0x66000000; c.drawRoundRect(box, 24f, 24f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = 0x44FFFFFF; c.drawRoundRect(box, 24f, 24f, p)
        c.save(); c.clipRect(mx0 + 2f, my0 + 2f, mx0 + ms - 2f, my0 + ms - 2f)
        val pts = s.path.toList()
        if (pts.isNotEmpty() && !s.lat.isNaN()) {
            val pm = ms / s.mapM
            val kx = (111320.0 * cos(Math.toRadians(s.lat))).toFloat()
            path.reset()
            pts.forEachIndexed { i, q ->
                val x = mcx + ((q[1] - s.lon) * kx).toFloat() * pm; val y = mcy - ((q[0] - s.lat) * 110540.0).toFloat() * pm
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.lineTo(mcx, mcy)
            p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND
            p.strokeWidth = 9f; p.color = 0x99000000.toInt(); c.drawPath(path, p)
            p.strokeWidth = 5f; p.color = acc; c.drawPath(path, p)
        }
        c.save(); c.translate(mcx, mcy); c.rotate(s.hdg)
        path.reset(); path.moveTo(0f, -20f); path.lineTo(13f, 15f); path.lineTo(0f, 8f); path.lineTo(-13f, 15f); path.close()
        p.style = Paint.Style.FILL; p.color = acc; c.drawPath(path, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = Color.WHITE; c.drawPath(path, p)
        c.restore()
        val by = my0 + ms - 16f
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = Color.WHITE
        c.drawLine(mx0 + 14f, by, mx0 + ms - 14f, by, p); c.drawLine(mx0 + 14f, by - 7f, mx0 + 14f, by + 7f, p); c.drawLine(mx0 + ms - 14f, by - 7f, mx0 + ms - 14f, by + 7f, p)
        t(c, if (s.mapM >= 1000) "${s.mapM / 1000} km" else "${s.mapM} m", mcx, by - 10f, 22f, Paint.Align.CENTER)
        c.restore()
        p.setShadowLayer(8f, 0f, 2f, 0xCC000000.toInt())
        if (s.place.isNotEmpty()) fit(c, s.place, mx0, my0 + ms + 38f, 32f, Paint.Align.LEFT, 460f)
        fit(c, if (s.lat.isNaN()) "Waiting for GPS…" else String.format("%.5f, %.5f", s.lat, s.lon), mx0, my0 + ms + 72f, 24f, Paint.Align.LEFT, 460f)

        // ---- heading + REC indicator (top-center) ----
        val card = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((s.hdg + 22.5f) / 45f).toInt() % 8]
        t(c, "$card ${s.hdg.roundToInt()}°", 960f, 85f, 56f, Paint.Align.CENTER)
        if (s.rec) {
            val txt = if (s.paused) "PAUSED" else if (s.hyper > 0) "REC ${s.hyper}x" else "REC"
            t(c, txt, 960f, 140f, 40f, Paint.Align.CENTER)
            if (s.paused || System.currentTimeMillis() / 600 % 2 == 0L) {
                p.style = Paint.Style.FILL; p.color = 0xFFFF2D2D.toInt(); c.drawCircle(960f - p.measureText(txt) / 2 - 22f, 126f, 12f, p)
            }
        }

        // ---- trip stats (top-right): distance, time, average, max ----
        val el = s.elapsed
        val d = String.format("%.1f %s", s.dist / (if (mph) 1609.34f else 1000f), if (mph) "mi" else "km")
        t(c, d, 1880f, 85f, 56f, Paint.Align.RIGHT)
        p.style = Paint.Style.FILL; p.color = acc; c.drawCircle(1880f - p.measureText(d) - 36f, 66f, 20f, p)
        val avg = if (el > 0) s.dist / el * k else 0f
        t(c, String.format("TIME %02d:%02d:%02d", el / 3600, el / 60 % 60, el % 60), 1880f, 132f, 34f, Paint.Align.RIGHT)
        t(c, "AVG ${avg.roundToInt()} $u", 1880f, 172f, 34f, Paint.Align.RIGHT)
        t(c, "MAX ${(s.max * k).roundToInt()} $u", 1880f, 212f, 34f, Paint.Align.RIGHT)

        // ---- speedometer (bottom-left, no box): grey arc, white ticks, red needle ----
        val cx = 230f; val cy = 855f; val r = 140f; val mx = if (mph) 120f else 200f; val gs = 0.65f
        c.save(); c.translate(136f - cx * gs, (B - 89f) - cy * gs); c.scale(gs, gs)
        p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = 0xAAFFFFFF.toInt(); p.strokeCap = Paint.Cap.BUTT
        box.set(cx - r, cy - r, cx + r, cy + r); c.drawArc(box, 135f, 270f, false, p)
        for (i in 0..10) {
            val a = Math.toRadians(135.0 + 27.0 * i); val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = Color.WHITE
            c.drawLine(cx + ca * 122f, cy + sa * 122f, cx + ca * 140f, cy + sa * 140f, p)
            if (i % 2 == 0) t(c, "${(mx * i / 10).toInt()}", cx + ca * 98f, cy + sa * 98f + 8f, 24f, Paint.Align.CENTER, 0xFFE6EEF7.toInt())
        }
        val na = Math.toRadians(135.0 + 270.0 * min(sp / mx, 1f))
        p.style = Paint.Style.STROKE; p.strokeWidth = 9f; p.strokeCap = Paint.Cap.ROUND; p.color = 0xFFFF5A4A.toInt()
        c.drawLine(cx, cy, cx + cos(na).toFloat() * 115f, cy + sin(na).toFloat() * 115f, p)
        p.strokeCap = Paint.Cap.BUTT
        t(c, "${sp.roundToInt()}", cx, 950f, 84f, Paint.Align.CENTER)
        t(c, u, cx, 992f, 34f, Paint.Align.CENTER, 0xFF99CCFF.toInt())
        c.restore()

        // ---- compact G-force dot (beside the speedometer), highest g underneath ----
        val gcx = 300f; val gcy = 950f; val gr = 42f
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = 0xCCFFFFFF.toInt(); c.drawCircle(gcx, gcy, gr, p)
        p.strokeWidth = 2f; p.color = 0x88FFFFFF.toInt(); c.drawCircle(gcx, gcy, gr / 2, p)
        c.drawLine(gcx - gr, gcy, gcx + gr, gcy, p); c.drawLine(gcx, gcy - gr, gcx, gcy + gr, p)
        val gm = hypot(s.gx, s.gy); val gk = min(1f, gm / 0.8f); val ga = atan2(s.gy, s.gx)
        p.style = Paint.Style.FILL; p.color = acc
        c.drawCircle(gcx + cos(ga) * gk * (gr - 8f), gcy + sin(ga) * gk * (gr - 8f), 8f, p)
        t(c, String.format("%.2f g", gm), gcx, 1020f, 24f, Paint.Align.CENTER)
        t(c, String.format("MAX %.2f g", s.gmax), gcx, B, 22f, Paint.Align.CENTER, dim)

        // ---- clock (date optional) ----
        val now = Date()
        t(c, tf.format(now), 960f, B, 60f, Paint.Align.CENTER)
        p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = acc
        c.drawCircle(810f, B - 20f, 24f, p); c.drawLine(810f, B - 20f, 810f, B - 35f, p); c.drawLine(810f, B - 20f, 820f, B - 15f, p)
        if (s.date) t(c, df.format(now), 960f, B - 52f, 26f, Paint.Align.CENTER)

        // ---- Elevation cluster (bottom-right): profile, altitude, gain, grade ----
        val pr = s.prof.toList()
        if (pr.size > 1) {
            val lo = pr.minOf { it[1] }; val hi = max(pr.maxOf { it[1] }, lo + 10f); val d0 = pr[0][0]; val d1 = pr.last()[0]
            fun X(q: FloatArray) = 1400f + (q[0] - d0) / (d1 - d0) * 450f
            fun Y(q: FloatArray) = 985f - (q[1] - lo) / (hi - lo) * 80f
            path.reset(); path.moveTo(1400f, 985f); pr.forEach { path.lineTo(X(it), Y(it)) }; path.lineTo(1850f, 985f); path.close()
            p.style = Paint.Style.FILL; p.color = 0x33FFFFFF; p.clearShadowLayer(); c.drawPath(path, p)
            path.reset(); pr.forEachIndexed { i, q -> if (i == 0) path.moveTo(X(q), Y(q)) else path.lineTo(X(q), Y(q)) }
            p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = Color.WHITE; c.drawPath(path, p)
            p.setShadowLayer(8f, 0f, 2f, 0xCC000000.toInt())
            val q = pr.last(); p.style = Paint.Style.FILL; p.color = acc; c.drawCircle(X(q), Y(q), 10f, p)
            t(c, "${hi.roundToInt()} m", 1408f, 925f, 22f, Paint.Align.LEFT, dim)
            t(c, "${lo.roundToInt()} m", 1408f, 980f, 22f, Paint.Align.LEFT, dim)
        }
        fit(c, "ALT ${if (s.alt.isNaN()) "--" else s.alt.roundToInt().toString()} m", 1475f, 1018f, 24f, Paint.Align.CENTER, 148f)
        fit(c, "GAIN +${s.gain.roundToInt()} m", 1625f, 1018f, 24f, Paint.Align.CENTER, 148f)
        fit(c, String.format("GRADE %+.1f%%", s.grade), 1775f, 1018f, 24f, Paint.Align.CENTER, 148f)
        t(c, "Elevation", 1625f, B, 22f, Paint.Align.CENTER, dim)
        c.restore()
    }
}
