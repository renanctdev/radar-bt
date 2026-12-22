package dev.renanct.btradar

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.pow
import kotlin.math.roundToInt

@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : Activity() {

    private lateinit var tracker: BtTracker
    private lateinit var siren: Siren
    private lateinit var geiger: Geiger

    private lateinit var radar: RadarView
    private lateinit var statusTv: TextView
    private lateinit var eventTv: TextView
    private lateinit var targetTv: TextView
    private lateinit var sirenBtn: Button
    private lateinit var sideBtn: Button
    private lateinit var patternBtn: Button
    private lateinit var vibBtn: Button
    private lateinit var beepBtn: Button
    private lateinit var classicBtn: Button
    private lateinit var filterBtn: Button
    private lateinit var listView: ListView

    private val listAdapter = DevAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var filterMode = 1 // 0 todos, 1 com nome, 2 fones/Xiaomi
    private var peak: Int? = null
    private var peakTarget: String? = null
    private var lastListRefresh = 0L
    private var locationWarned = false

    private val dp by lazy { resources.displayMetrics.density }
    private fun Int.dpx() = (this * dp).roundToInt()

    // ------------------------------------------------------------------ setup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        tracker = BtTracker(applicationContext)
        siren = Siren(applicationContext)
        geiger = Geiger(applicationContext)
        buildUi()
        ensurePermissionsAndStart()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        siren.stop()
        geiger.stop()
        tracker.stop()
        super.onDestroy()
    }

    private fun requiredPerms(): List<String> {
        val l = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            l += Manifest.permission.BLUETOOTH_SCAN
            l += Manifest.permission.BLUETOOTH_CONNECT
        }
        return l
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun canRun(): Boolean = if (Build.VERSION.SDK_INT >= 31) {
        granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        granted(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun ensurePermissionsAndStart() {
        val missing = requiredPerms().filter { !granted(it) }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
        } else {
            startAll()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (canRun()) {
            startAll()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Permissões necessárias")
                .setMessage("Sem a permissão de Dispositivos próximos / Bluetooth (e Localização) o app não consegue medir o sinal. Libere nas configurações do app.")
                .setPositiveButton("Abrir configurações") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(android.net.Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Tentar de novo") { _, _ -> ensurePermissionsAndStart() }
                .show()
        }
    }

    private fun startAll() {
        if (started) return
        val a = tracker.adapter
        if (a == null) {
            Toast.makeText(this, "Este aparelho não tem Bluetooth", Toast.LENGTH_LONG).show()
            return
        }
        if (!a.isEnabled) {
            try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (_: Throwable) {}
        }
        started = true
        tracker.start()
        geiger.start()
        handler.post(uiLoop)
        checkLocation()
    }

    override fun onResume() {
        super.onResume()
        if (!started && canRun()) startAll()
    }

    private fun checkLocation() {
        val lm = getSystemService(LocationManager::class.java)
        val on = if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else true
        if (!on && !locationWarned) {
            locationWarned = true
            AlertDialog.Builder(this)
                .setTitle("Ligue a Localização")
                .setMessage("Em muitos celulares (Xiaomi principalmente) o Android esconde os resultados da busca Bluetooth se a Localização estiver desligada.")
                .setPositiveButton("Ligar") { _, _ -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                .setNegativeButton("Agora não", null)
                .show()
        }
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(10.dpx(), 10.dpx(), 10.dpx(), 6.dpx())
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "RADAR BT"
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.1f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(smallButton("LOG") { showLog() })
        header.addView(smallButton("AJUDA") { showHelp() })
        root.addView(header)

        statusTv = TextView(this).apply { setTextColor(0xFF7F93A3.toInt()); textSize = 11f }
        root.addView(statusTv)
        eventTv = TextView(this).apply { setTextColor(0xFFFFB74D.toInt()); textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        root.addView(eventTv)

        targetTv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 4.dpx(), 0, 0)
            maxLines = 2
        }
        root.addView(targetTv)

        radar = RadarView(this)
        val screenH = resources.displayMetrics.heightPixels
        root.addView(radar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (screenH * 0.40f).toInt()))

        val row1 = row()
        sirenBtn = bigButton("▶ SIRENE NO FONE", 0xFFD32F2F.toInt()) { toggleSiren() }
        row1.addView(sirenBtn, LinearLayout.LayoutParams(0, 52.dpx(), 2f).apply { marginEnd = 4.dpx() })
        sideBtn = bigButton("Lado: Ambos", 0xFF37474F.toInt()) {
            siren.side = Siren.Side.values()[(siren.side.ordinal + 1) % 3]
            sideBtn.text = "Lado: ${siren.side.label}"
        }
        row1.addView(sideBtn, LinearLayout.LayoutParams(0, 52.dpx(), 1.2f).apply { marginEnd = 4.dpx() })
        patternBtn = bigButton("Som: Sirene", 0xFF37474F.toInt()) {
            siren.pattern = (siren.pattern + 1) % 2
            patternBtn.text = "Som: ${siren.patternName}"
        }
        row1.addView(patternBtn, LinearLayout.LayoutParams(0, 52.dpx(), 1.2f))
        root.addView(row1)

        val row2 = row()
        vibBtn = bigButton("Vibrar: SIM", 0xFF263238.toInt()) {
            geiger.vibrate = !geiger.vibrate
            vibBtn.text = "Vibrar: ${if (geiger.vibrate) "SIM" else "NÃO"}"
        }
        beepBtn = bigButton("Bip: NÃO", 0xFF263238.toInt()) {
            geiger.beep = !geiger.beep
            beepBtn.text = "Bip: ${if (geiger.beep) "SIM" else "NÃO"}"
        }
        classicBtn = bigButton("Clássico: NÃO", 0xFF263238.toInt()) {
            val on = tracker.toggleClassic()
            classicBtn.text = "Clássico: ${if (on) "SIM" else "NÃO"}"
        }
        filterBtn = bigButton(filterLabel(), 0xFF263238.toInt()) {
            filterMode = (filterMode + 1) % 3
            filterBtn.text = filterLabel()
            refreshList(true)
        }
        for ((i, b) in listOf(vibBtn, beepBtn, classicBtn, filterBtn).withIndex()) {
            row2.addView(b, LinearLayout.LayoutParams(0, 44.dpx(), 1f).apply { if (i < 3) marginEnd = 4.dpx() })
        }
        root.addView(row2)

        root.addView(TextView(this).apply {
            text = "Dispositivos — toque para rastrear"
            setTextColor(0xFF7F93A3.toInt())
            textSize = 12f
            setPadding(0, 6.dpx(), 0, 2.dpx())
        })

        listView = ListView(this).apply {
            adapter = listAdapter
            divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            dividerHeight = 4.dpx()
            setOnItemClickListener { _, _, pos, _ ->
                val d = listAdapter.items.getOrNull(pos) ?: return@setOnItemClickListener
                tracker.setTarget(d.address)
                peak = null
                Toast.makeText(this@MainActivity, "Rastreando: ${d.label()}", Toast.LENGTH_SHORT).show()
                refreshList(true)
            }
        }
        root.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    private fun filterLabel() = when (filterMode) {
        0 -> "Filtro: Todos"
        1 -> "Filtro: c/ nome"
        else -> "Filtro: Fones"
    }

    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 6.dpx(), 0, 0)
    }

    private fun bigButton(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.WHITE)
        textSize = 12f
        setPadding(4.dpx(), 0, 4.dpx(), 0)
        background = GradientDrawable().apply { setColor(color); cornerRadius = 10 * dp }
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun smallButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setTextColor(0xFF90CAF9.toInt())
        textSize = 12f
        background = null
        minWidth = 0
        minimumWidth = 0
        setPadding(10.dpx(), 0, 10.dpx(), 0)
        setOnClickListener { onClick() }
    }

    private fun toggleSiren() {
        if (siren.isRunning) {
            siren.stop()
            sirenBtn.text = "▶ SIRENE NO FONE"
        } else {
            val t = tracker.targetAddress?.let { tracker.devices[it] }
            if (t != null && t.bonded && !t.connected) {
                Toast.makeText(this, "Atenção: o alvo não aparece conectado — o som pode sair no celular", Toast.LENGTH_LONG).show()
            }
            siren.start()
            sirenBtn.text = "■ PARAR SIRENE"
        }
    }

    // ------------------------------------------------------------------ loop

    private val uiLoop = object : Runnable {
        override fun run() {
            updateRadar()
            val n = SystemClock.elapsedRealtime()
            if (n - lastListRefresh > 800) refreshList(false)
            handler.postDelayed(this, 200)
        }
    }

    private fun updateRadar() {
        val n = SystemClock.elapsedRealtime()
        val addr = tracker.targetAddress
        val d = addr?.let { tracker.devices[it] }
        if (addr != peakTarget) { peak = null; peakTarget = addr }

        statusTv.text = "BLE: ${tracker.scanStatus}  •  GATT: ${tracker.gattStatus}  •  Clássico: ${if (tracker.classicEnabled) "on" else "off"}"
        eventTv.text = tracker.events.firstOrNull() ?: "Dica: toque em AJUDA para o passo a passo"

        if (d == null) {
            targetTv.text = "ALVO: nenhum — toque no seu fone na lista"
            radar.rssi = null; radar.history = emptyList(); radar.trendText = ""; radar.hint = ""
            radar.now = n
            geiger.strength = null
            radar.invalidate()
            return
        }

        val conn = when {
            d.bonded && d.connected -> "  •  CONECTADO"
            d.bonded -> "  •  desconectado"
            else -> ""
        }
        targetTv.text = "ALVO: ${d.label()}$conn"
        targetTv.setTextColor(if (d.bonded && !d.connected) 0xFFFF8A80.toInt() else Color.WHITE)

        val h = d.history
        val recent = h.filter { n - it.t <= 2000 }
        val smooth: Float? = when {
            recent.isNotEmpty() -> recent.map { it.rssi }.average().toFloat()
            h.isNotEmpty() && n - h.last().t <= 6000 -> h.last().rssi.toFloat()
            else -> null
        }
        radar.rssi = smooth
        radar.history = h.toList()
        radar.now = n

        if (smooth != null) {
            val sv = smooth.roundToInt()
            if (peak == null || sv > peak!!) peak = sv
            radar.peak = peak
            val ref = d.txPower?.let { it - 41 } ?: -60
            val dist = 10.0.pow((ref - smooth) / (10 * 2.7))
            radar.distText = if (dist < 10) "≈ %.1f m".format(dist) else "≈ %d m".format(dist.roundToInt())
            radar.hint = "fonte: " + d.sources.joinToString("+") + if (peak != null) "  •  pico $peak" else ""

            val a = h.filter { n - it.t <= 2500 }.map { it.rssi }
            val b = h.filter { n - it.t in 2501..6000 }.map { it.rssi }
            if (a.size >= 2 && b.size >= 2) {
                val diff = a.average() - b.average()
                when {
                    diff > 2.5 -> { radar.trendText = "▲ ESQUENTANDO"; radar.trendColor = 0xFFFF7043.toInt() }
                    diff < -2.5 -> { radar.trendText = "▼ ESFRIANDO"; radar.trendColor = 0xFF4FC3F7.toInt() }
                    else -> { radar.trendText = "= estável"; radar.trendColor = 0xFF90A4AE.toInt() }
                }
            } else {
                radar.trendText = ""
            }
            geiger.strength = RadarView.strength(smooth)
        } else {
            radar.peak = peak
            radar.trendText = if (d.bonded && d.connected) "conectado, mas sem leitura de sinal" else ""
            radar.trendColor = 0xFFFFB74D.toInt()
            radar.hint = if (d.bonded) "veja AJUDA, item 6" else ""
            geiger.strength = null
        }
        radar.invalidate()
    }

    private fun refreshList(force: Boolean) {
        lastListRefresh = SystemClock.elapsedRealtime()
        if (!force && listView.isPressed) return
        val n = lastListRefresh
        val target = tracker.targetAddress
        val targetName = target?.let { tracker.devices[it]?.name }
        val all = tracker.devices.values.filter { d ->
            d.address == target || when (filterMode) {
                0 -> true
                1 -> d.name != null || d.bonded || d.xiaomi || d.fastPair
                else -> d.looksLikeHeadphone()
            }
        }
        // so lista pareados que estao conectados ou tem sinal (o resto polui)
        val shown = all.filter { d ->
            d.address == target || !d.bonded || d.connected || (d.lastSeen > 0 && n - d.lastSeen < 60_000)
        }
        listAdapter.targetName = targetName
        listAdapter.items = shown.sortedWith(
            compareByDescending<DevInfo> { it.address == target }
                .thenByDescending { it.bonded && it.connected }
                .thenByDescending { targetName != null && it.name == targetName }
                .thenByDescending { if (n - it.lastSeen < 10_000) (it.rssi ?: -200) else -200 }
        )
        listAdapter.now = n
        listAdapter.target = target
        listAdapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------------ dialogs

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle("Como achar o fone")
            .setMessage(
                """
1) Na lista, toque no seu fone (aparece como PAREADO • CONECTADO). O app tenta ler o sinal dele direto (GATT) e também pelos anúncios BLE.

2) Se aparecer número em dBm, ande DEVAGAR (o número leva 1–2 s para reagir):
   • -40 a -55 = muito perto (0–2 m)
   • -60 a -70 = mesmo ambiente
   • -80 a -95 = longe / atrás de parede

3) Gire o corpo devagar 360°: seu corpo bloqueia o sinal. Onde o sinal fica MAIS FRACO, o fone está ATRÁS de você. Vá na direção oposta.

4) Siga o "ESQUENTANDO". O celular vibra mais rápido quanto mais perto. O traço branco no medidor é o pico já visto.

5) Perto do pico, aperte SIRENE NO FONE (volume vai ao máximo). Perdeu só um lado? Use Lado: Esquerdo/Direito. "Bipes" é mais fácil de localizar de ouvido que "Sirene".

6) O fone aparece CONECTADO mas sem sinal (GATT falhando)? O Android não dá o sinal de fone clássico conectado em todo aparelho. Então:
   a) Use Filtro: Fones e procure itens XIAOMI / FASTPAIR / "Buds" na lista; toque neles. Cada fone (esq/dir) pode aparecer separado.
   b) Se nada aparecer: no Bluetooth do celular, DESCONECTE o fone (não esqueça o pareamento). Desconectado, muitos fones começam a anunciar BLE e aparecem aqui.
   c) Ligue "Clássico: SIM" (busca clássica; pausa um pouco o áudio).

7) "ALVO DESCONECTOU" no aviso laranja = você saiu do alcance (~10–20 m). Volte até reconectar: o fone está dentro desse raio.

8) Deixe a Localização LIGADA e a tela acesa (o app já mantém acesa).
                """.trimIndent()
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showLog() {
        val txt = tracker.events.joinToString("\n").ifEmpty { "(vazio)" }
        AlertDialog.Builder(this).setTitle("Eventos").setMessage(txt).setPositiveButton("OK", null).show()
    }

    // ------------------------------------------------------------------ list adapter

    inner class DevAdapter : BaseAdapter() {
        var items: List<DevInfo> = emptyList()
        var now = 0L
        var target: String? = null
        var targetName: String? = null

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].address.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val holder: LinearLayout = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(10.dpx(), 7.dpx(), 10.dpx(), 7.dpx())
                addView(TextView(context).apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                addView(TextView(context).apply { textSize = 11f; setTextColor(0xFF8FA3B3.toInt()); maxLines = 2 })
            }
            val d = items[position]
            val l1 = holder.getChildAt(0) as TextView
            val l2 = holder.getChildAt(1) as TextView
            val age = if (d.lastSeen > 0) (now - d.lastSeen) / 1000 else -1
            val fresh = age in 0..9
            val rs = if (d.rssi != null && age >= 0) "${d.rssi} dBm" else "—"
            val star = if (d.address == target) "◉ " else ""
            l1.text = "$star${d.label()}    $rs"
            l1.setTextColor(
                when {
                    d.rssi != null && fresh -> RadarView.colorFor(RadarView.strength(d.rssi!!.toFloat()))
                    else -> 0xFF6B7B88.toInt()
                }
            )
            val tags = mutableListOf<String>()
            tags += d.address
            if (d.sources.isNotEmpty()) tags += d.sources.joinToString("+")
            if (d.bonded) tags += "PAREADO"
            if (d.connected) tags += "CONECTADO"
            if (d.xiaomi) tags += "XIAOMI"
            if (d.fastPair) tags += "FASTPAIR"
            if (d.audio) tags += "áudio"
            if (targetName != null && d.address != target && d.name == targetName) tags += "MESMO NOME DO ALVO"
            if (age >= 0) tags += if (fresh) "agora" else "há ${age}s"
            l2.text = tags.joinToString("  •  ")
            holder.background = GradientDrawable().apply {
                setColor(if (d.address == target) 0xFF16324A.toInt() else 0xFF111820.toInt())
                cornerRadius = 8 * dp
            }
            (holder.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = 0
            return holder
        }
    }

    companion object {
        const val BG = 0xFF0B0F14.toInt()
    }
}
