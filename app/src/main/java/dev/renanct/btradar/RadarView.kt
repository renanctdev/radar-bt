package dev.renanct.btradar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class RadarView(ctx: Context) : View(ctx) {
    var rssi: Float? = null
    var peak: Int? = null
    var history: List<Sample> = emptyList()
    var now: Long = 0
    var distText = ""
    var trendText = ""
    var trendColor = Color.GRAY
    var hint = ""

    private val dp = resources.displayMetrics.density

    private val pArcBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFF1C2631.toInt()
    }
    private val pArc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val pBig = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val pSmall = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFB0BEC5.toInt(); textAlign = Paint.Align.CENTER
    }
    private val pTrend = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val pPeak = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val pGrid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF22303C.toInt(); strokeWidth = 1f }
    private val pGridTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5F7383.toInt() }
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val pDot = Paint(Paint.ANTI_ALIAS_FLAG)

    companion object {
        fun strength(r: Float) = ((r + 100f) / 60f).coerceIn(0f, 1f)
        fun colorFor(s: Float): Int = Color.HSVToColor(floatArrayOf(220f * (1f - s), 0.85f, 1f))
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gaugeH = h * 0.64f
        val stroke = 20 * dp
        val radius = min(w * 0.40f, gaugeH * 0.46f)
        val cx = w / 2f
        val cy = gaugeH * 0.52f
        val rect = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        pArcBg.strokeWidth = stroke
        pArc.strokeWidth = stroke
        c.drawArc(rect, 150f, 240f, false, pArcBg)

        val r = rssi
        if (r != null) {
            val s = strength(r)
            pArc.color = colorFor(s)
            c.drawArc(rect, 150f, max(240f * s, 0.5f), false, pArc)
        }
        peak?.let {
            val s = strength(it.toFloat())
            val ang = Math.toRadians((150.0 + 240.0 * s))
            pPeak.strokeWidth = 3 * dp
            val r1 = radius - stroke * 0.8f
            val r2 = radius + stroke * 0.8f
            c.drawLine(
                cx + (r1 * cos(ang)).toFloat(), cy + (r1 * sin(ang)).toFloat(),
                cx + (r2 * cos(ang)).toFloat(), cy + (r2 * sin(ang)).toFloat(), pPeak
            )
        }

        pBig.textSize = radius * 0.62f
        pBig.color = if (r != null) Color.WHITE else 0xFF5F7383.toInt()
        val baseY = cy + pBig.textSize * 0.30f
        c.drawText(r?.roundToInt()?.toString() ?: "--", cx, baseY, pBig)
        pSmall.textSize = 14 * dp
        c.drawText(if (r != null) "dBm  •  $distText" else "SEM SINAL DO ALVO", cx, baseY + 22 * dp, pSmall)
        if (hint.isNotEmpty()) {
            pSmall.textSize = 12 * dp
            c.drawText(hint, cx, cy - radius * 0.55f, pSmall)
        }
        pTrend.textSize = 19 * dp
        pTrend.color = trendColor
        c.drawText(trendText, cx, cy + radius * 0.80f, pTrend)

        // ---- grafico dos ultimos 60s
        val gTop = gaugeH + 4 * dp
        val gBot = h - 6 * dp
        val gl = 34 * dp
        val gr = w - 8 * dp
        pGridTxt.textSize = 10 * dp
        fun yOf(v: Float) = gBot - ((v + 100f) / 70f).coerceIn(0f, 1f) * (gBot - gTop)
        for (lv in intArrayOf(-40, -55, -70, -85, -100)) {
            val y = yOf(lv.toFloat())
            c.drawLine(gl, y, gr, y, pGrid)
            c.drawText("$lv", 2 * dp, y + 4 * dp, pGridTxt)
        }
        c.drawText("últimos 60 s", gr - 64 * dp, gTop + 10 * dp, pGridTxt)
        val pts = history.filter { now - it.t <= 60_000 }
        if (pts.isNotEmpty()) {
            val path = Path()
            var first = true
            var prevT = 0L
            for (p in pts) {
                val x = gr - (now - p.t) / 60_000f * (gr - gl)
                val y = yOf(p.rssi.toFloat())
                if (first || p.t - prevT > 4000) path.moveTo(x, y) else path.lineTo(x, y)
                first = false
                prevT = p.t
            }
            pLine.strokeWidth = 2 * dp
            pLine.color = 0xFF4FC3F7.toInt()
            c.drawPath(path, pLine)
            val last = pts.last()
            pDot.color = colorFor(strength(last.rssi.toFloat()))
            c.drawCircle(gr - (now - last.t) / 60_000f * (gr - gl), yOf(last.rssi.toFloat()), 4 * dp, pDot)
        }
    }
}
