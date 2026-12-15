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
    @Volatile var place = ""
    @Volatile var rec = false
    @Volatile var paused = false
    @Volatile var elapsed = 0L
    @Volatile var mph = false
    @Volatile var date = true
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
    private val df = SimpleDateFormat("EEEE, MMM d yyyy", Locale.getDefault())

    private fun t(c: Canvas, s: String, x: Float, y: Float, sz: Float, al: Paint.Align = Paint.Align.LEFT, col: Int = Color.WHITE) {
        p.style = Paint.Style.FILL; p.textSize = sz; p.textAlign = al; p.color = col; c.drawText(s, x, y, p)
    }

    fun draw(c: Canvas, w: Int, h: Int, s: HudState) {
        c.save(); c.scale(w / 1920f, h / 1080f)
        val acc = s.color
        val k = if (s.mph) 2.23694f else 3.6f
        val u = if (s.mph) "mph" else "km/h"
        val sp = s.speed * k

        // mini route map (top-left)
        box.set(40f, 40f, 270f, 270f)
        p.clearShadowLayer(); p.style = Paint.Style.FILL; p.color = 0x66000000; c.drawRoundRect(box, 24f, 24f, p)
        val pts = s.path.toList()
        if (pts.isNotEmpty()) {
            val cs = cos(Math.toRadians(pts[0][0])).toFloat()
            val a0 = pts.minOf { it[0] }; val a1 = pts.maxOf { it[0] }
            val o0 = pts.minOf { it[1] }; val o1 = pts.maxOf { it[1] }
            val sc = min(170f / max(((o1 - o0) * cs).toFloat(), 1e-5f), 170f / max((a1 - a0).toFloat(), 1e-5f))
            fun X(q: DoubleArray) = 155f + ((q[1] - (o0 + o1) / 2) * cs * sc).toFloat()
            fun Y(q: DoubleArray) = 155f - ((q[0] - (a0 + a1) / 2) * sc).toFloat()
            path.reset(); pts.forEachIndexed { i, q -> if (i == 0) path.moveTo(X(q), Y(q)) else path.lineTo(X(q), Y(q)) }
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = acc; p.strokeJoin = Paint.Join.ROUND; c.drawPath(path, p)
            val q = pts.last(); p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawCircle(X(q), Y(q), 9f, p)
        }
        p.setShadowLayer(8f, 0f, 2f, 0xCC000000.toInt())

        // heading + recording timer (top-center)
        val card = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((s.hdg + 22.5f) / 45f).toInt() % 8]
        t(c, "$card ${s.hdg.roundToInt()}°", 960f, 85f, 56f, Paint.Align.CENTER)
        if (s.rec) {
            val e = s.elapsed
            val txt = if (s.paused) "PAUSED" else String.format("%02d:%02d:%02d", e / 3600, e / 60 % 60, e % 60)
            if (s.paused || System.currentTimeMillis() / 600 % 2 == 0L) { p.style = Paint.Style.FILL; p.color = 0xFFFF2D2D.toInt(); c.drawCircle(860f, 128f, 12f, p) }
            t(c, txt, 960f, 142f, 40f, Paint.Align.CENTER)
        }

        // trip distance + max speed (top-right)
        val d = String.format("%.1f %s", s.dist / (if (s.mph) 1609.34f else 1000f), if (s.mph) "mi" else "km")
        t(c, d, 1880f, 85f, 56f, Paint.Align.RIGHT)
        p.style = Paint.Style.FILL; p.color = acc; c.drawCircle(1880f - p.measureText(d) - 36f, 66f, 20f, p)
        t(c, "MAX ${(s.max * k).roundToInt()} $u", 1880f, 135f, 36f, Paint.Align.RIGHT)

        // analog speedometer (bottom-left), red needle
        val cx = 200f; val cy = 880f; val r = 130f; val mx = if (s.mph) 100f else 160f
        p.style = Paint.Style.STROKE; p.color = Color.WHITE; p.strokeWidth = 5f
        for (i in 0..20) {
            val a = Math.toRadians(135.0 + 270.0 * i / 20); val r0 = if (i % 5 == 0) r - 24 else r - 12
            c.drawLine(cx + cos(a).toFloat() * r0, cy + sin(a).toFloat() * r0, cx + cos(a).toFloat() * r, cy + sin(a).toFloat() * r, p)
        }
        for (i in 0..4) {
            val a = Math.toRadians(135.0 + 270.0 * i / 4)
            t(c, "${(mx * i / 4).toInt()}", cx + cos(a).toFloat() * (r - 52), cy + sin(a).toFloat() * (r - 52) + 9f, 26f, Paint.Align.CENTER)
        }
        val na = Math.toRadians(135.0 + 270.0 * min(sp / mx, 1f))
        p.style = Paint.Style.STROKE; p.strokeWidth = 10f; p.strokeCap = Paint.Cap.ROUND; p.color = 0xFFFF2D2D.toInt()
        c.drawLine(cx, cy, cx + cos(na).toFloat() * (r - 18), cy + sin(na).toFloat() * (r - 18), p)
        p.strokeCap = Paint.Cap.BUTT
        t(c, u, cx, cy + 52f, 30f, Paint.Align.CENTER)
        t(c, "${sp.roundToInt()}", 40f, 1045f, 120f)

        // location, clock, date, coordinates (bottom-center)
        if (s.place.isNotEmpty()) t(c, s.place, 960f, 900f, 46f, Paint.Align.CENTER)
        val now = Date()
        t(c, tf.format(now), 990f, 972f, 60f, Paint.Align.CENTER)
        p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = acc
        c.drawCircle(790f, 952f, 24f, p); c.drawLine(790f, 952f, 790f, 937f, p); c.drawLine(790f, 952f, 800f, 957f, p)
        if (s.date) t(c, df.format(now), 960f, 1012f, 28f, Paint.Align.CENTER)
        t(c, if (s.lat.isNaN()) "Waiting for GPS…" else String.format("%.5f, %.5f", s.lat, s.lon), 960f, 1050f, 26f, Paint.Align.CENTER)

        // altitude profile (bottom-right)
        val pr = s.prof.toList()
        if (pr.size > 1) {
            val lo = pr.minOf { it[1] }; val hi = max(pr.maxOf { it[1] }, lo + 10f); val d0 = pr[0][0]; val d1 = pr.last()[0]
            fun X(q: FloatArray) = 1400f + (q[0] - d0) / (d1 - d0) * 450f
            fun Y(q: FloatArray) = 1030f - (q[1] - lo) / (hi - lo) * 90f
            path.reset(); path.moveTo(1400f, 1030f); pr.forEach { path.lineTo(X(it), Y(it)) }; path.lineTo(1850f, 1030f); path.close()
            p.style = Paint.Style.FILL; p.color = 0x33FFFFFF; p.clearShadowLayer(); c.drawPath(path, p)
            path.reset(); pr.forEachIndexed { i, q -> if (i == 0) path.moveTo(X(q), Y(q)) else path.lineTo(X(q), Y(q)) }
            p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = Color.WHITE; c.drawPath(path, p)
            p.setShadowLayer(8f, 0f, 2f, 0xCC000000.toInt())
            val q = pr.last(); p.style = Paint.Style.FILL; p.color = acc; c.drawCircle(X(q), Y(q), 11f, p)
            t(c, "${q[1].roundToInt()}", X(q), Y(q) - 22f, 40f, Paint.Align.CENTER)
            t(c, "${hi.roundToInt()} m", 1385f, 950f, 26f, Paint.Align.RIGHT)
            t(c, "${lo.roundToInt()} m", 1385f, 1030f, 26f, Paint.Align.RIGHT)
        } else if (!s.alt.isNaN()) t(c, "${s.alt.roundToInt()} m", 1625f, 990f, 50f, Paint.Align.CENTER)
        t(c, "Altitude", 1625f, 1065f, 28f, Paint.Align.CENTER)
        c.restore()
    }
}
