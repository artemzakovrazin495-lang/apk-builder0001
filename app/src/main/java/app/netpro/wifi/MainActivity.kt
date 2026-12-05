package app.netpro.wifi

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.net.Inet4Address
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : AppCompatActivity() {
    private lateinit var wm: WifiManager
    private lateinit var cm: ConnectivityManager
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())

    private fun <T : View> v(id: Int) = lazy { findViewById<T>(id) }
    private val gauge: GaugeView by v(R.id.gauge)
    private val tvStatus: TextView by v(R.id.tvStatus)
    private val tvDetails: TextView by v(R.id.tvDetails)
    private val tvSpeed: TextView by v(R.id.tvSpeed)
    private val tvPhase: TextView by v(R.id.tvPhase)
    private val tvPing: TextView by v(R.id.tvPing)
    private val tvDown: TextView by v(R.id.tvDown)
    private val tvUp: TextView by v(R.id.tvUp)
    private val etPlan: EditText by v(R.id.etPlan)
    private val btnTest: Button by v(R.id.btnTest)
    private val btnDiag: Button by v(R.id.btnDiag)
    private val tvRecs: TextView by v(R.id.tvRecs)
    private val tvLive: TextView by v(R.id.tvLive)
    private val pbLive: ProgressBar by v(R.id.pbLive)
    private val btnLive: Button by v(R.id.btnLive)
    private val tvNets: TextView by v(R.id.tvNets)
    private val btnScan: Button by v(R.id.btnScan)
    private val btnPanel: Button by v(R.id.btnPanel)
    private val btnSettings: Button by v(R.id.btnSettings)
    private val btnDns: Button by v(R.id.btnDns)
    private val btnShare: Button by v(R.id.btnShare)
    private val tvHist: TextView by v(R.id.tvHist)

    private var onWifi = false
    private var hasVpn = false
    private var wifiNet: Network? = null
    private var rssi = -127
    private var link = 0
    private var txLink = -1
    private var rxLink = -1
    private var freq = 0
    private var std = 0
    private var ssid = ""
    private var bssid = ""
    private var scan: List<ScanResult> = emptyList()
    private var lastDown = 0.0
    private var lastUp = 0.0
    private var lastPing = -1.0
    private var lastJitter = 0.0
    private var lastLoss = 0
    private var lastDns = -1.0
    private var testing = false
    private var live = false
    private var best = -200
    private var worst = 0

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    private val liveTick = object : Runnable {
        override fun run() {
            if (!live) return
            updateLive()
            main.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.root)) { view, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        prefs = getSharedPreferences("p", MODE_PRIVATE)
        etPlan.setText(prefs.getString("plan", ""))

        btnTest.setOnClickListener { startTest() }
        btnDiag.setOnClickListener { startDiag() }
        btnLive.setOnClickListener { toggleLive() }
        btnScan.setOnClickListener {
            tvNets.text = "Сканирую..."
            thread {
                doScanBlocking()
                ui { tvNets.text = networksText() }
            }
        }
        btnPanel.setOnClickListener {
            try {
                if (Build.VERSION.SDK_INT >= 29) startActivity(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
                else startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            }
        }
        btnSettings.setOnClickListener { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        btnDns.setOnClickListener {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("dns", "dns.google"))
            Toast.makeText(this, "Скопировано: dns.google. Вставь в Настройки → Сеть → Частный DNS", Toast.LENGTH_LONG).show()
            try { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) } catch (e: Exception) {}
        }
        btnShare.setOnClickListener {
            val text = "Wi-Fi Pro\n${tvStatus.text}\n↓ ${f0(lastDown)} Мбит/с  ↑ ${f0(lastUp)} Мбит/с  пинг ${f0(lastPing)} мс\n\n${tvRecs.text}"
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(Intent.createChooser(i, "Поделиться"))
        }
        if (!hasLoc()) permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    override fun onResume() {
        super.onResume()
        refresh()
        showHist()
    }

    override fun onPause() {
        super.onPause()
        if (live) toggleLive()
    }

    private fun ui(block: () -> Unit) {
        runOnUiThread { block() }
    }

    private fun hasLoc() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun f0(x: Double) = if (x < 0) "—" else "%.0f".format(x)

    private fun bandName(f: Int) = when {
        f < 3000 -> "2.4 ГГц"
        f < 5900 -> "5 ГГц"
        else -> "6 ГГц"
    }

    private fun channelOf(f: Int): Int = when {
        f == 2484 -> 14
        f < 3000 -> (f - 2407) / 5
        f >= 5955 -> (f - 5950) / 5
        else -> (f - 5000) / 5
    }

    private fun stdName(): String = when (std) {
        1 -> "Wi-Fi legacy (a/b/g)"
        4 -> "Wi-Fi 4 (n)"
        5 -> "Wi-Fi 5 (ac)"
        6 -> "Wi-Fi 6 (ax)"
        8 -> "Wi-Fi 7 (be)"
        else -> "неизвестно"
    }

    @Suppress("DEPRECATION")
    private fun readWifi() {
        val nets = cm.allNetworks
        wifiNet = nets.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        hasVpn = nets.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        val i = if (wifiNet != null) wm.connectionInfo else null
        if (i == null) {
            onWifi = false
            return
        }
        onWifi = true
        rssi = i.rssi
        link = i.linkSpeed
        freq = i.frequency
        ssid = (i.ssid ?: "").trim('"')
        bssid = i.bssid ?: ""
        txLink = if (Build.VERSION.SDK_INT >= 29) i.txLinkSpeedMbps else -1
        rxLink = if (Build.VERSION.SDK_INT >= 29) i.rxLinkSpeedMbps else -1
        std = if (Build.VERSION.SDK_INT >= 30) i.wifiStandard else 0
    }

    private fun refresh() {
        readWifi()
        if (!onWifi) {
            tvStatus.text = "Wi-Fi не подключён"
            tvDetails.text = "Подключись к сети Wi-Fi и вернись сюда."
            return
        }
        val q = when {
            rssi >= -55 -> "отличный сигнал"
            rssi >= -67 -> "хороший сигнал"
            rssi >= -75 -> "средний сигнал"
            else -> "слабый сигнал"
        }
        val name = if (ssid.isEmpty() || ssid.startsWith("<unknown")) "Wi-Fi" else ssid
        tvStatus.text = "$name · $q"
        val lp = wifiNet?.let { cm.getLinkProperties(it) }
        val ip = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress ?: "—"
        val gw = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress ?: "—"
        val dns = lp?.dnsServers?.joinToString { it.hostAddress ?: "" } ?: "—"
        val lines = ArrayList<String>()
        lines += "Сигнал: $rssi dBm"
        lines += "Стандарт: ${stdName()}"
        lines += "Диапазон: ${bandName(freq)}, канал ${channelOf(freq)}"
        lines += "Скорость линка: $link Мбит/с" + if (txLink > 0) " (↑$txLink ↓$rxLink)" else ""
        lines += "IP: $ip   Роутер: $gw"
        lines += "DNS: $dns"
        if (!hasLoc()) lines += "Имя сети скрыто: дай разрешение на геолокацию."
        tvDetails.text = lines.joinToString("\n")
    }

    // ---------- speed test ----------
    private fun startTest() {
        if (testing) return
        testing = true
        btnTest.isEnabled = false
        btnDiag.isEnabled = false
        prefs.edit().putString("plan", etPlan.text.toString()).apply()
        thread {
            try {
                readWifi()
                ui { tvPhase.text = "Пинг"; tvSpeed.text = "0"; gauge.value = 0f }
                val p = SpeedTest.ping()
                lastPing = p?.avg ?: -1.0
                lastJitter = p?.jitter ?: 0.0
                lastLoss = p?.lossPct ?: 100
                lastDns = SpeedTest.dns()
                ui { tvPing.text = "Пинг\n${f0(lastPing)} мс"; tvPhase.text = "Скачивание" }
                lastDown = SpeedTest.download(10) { s -> ui { gauge.value = s.toFloat(); tvSpeed.text = f0(s) } }
                ui { tvDown.text = "Загрузка\n${f0(lastDown)}"; tvPhase.text = "Отдача"; gauge.value = 0f }
                lastUp = SpeedTest.upload(8) { s -> ui { gauge.value = s.toFloat(); tvSpeed.text = f0(s) } }
                doScanBlocking()
                saveHistory()
                ui {
                    tvUp.text = "Отдача\n${f0(lastUp)}"
                    tvPhase.text = "Готово"
                    tvSpeed.text = f0(lastDown)
                    gauge.value = lastDown.toFloat()
                    tvRecs.text = buildRecs()
                    tvNets.text = networksText()
                    showHist()
                    refresh()
                }
            } finally {
                testing = false
                ui { btnTest.isEnabled = true; btnDiag.isEnabled = true }
            }
        }
    }

    private fun startDiag() {
        if (testing) return
        testing = true
        btnTest.isEnabled = false
        btnDiag.isEnabled = false
        tvRecs.text = "Диагностика..."
        thread {
            try {
                readWifi()
                val p = SpeedTest.ping()
                lastPing = p?.avg ?: -1.0
                lastJitter = p?.jitter ?: 0.0
                lastLoss = p?.lossPct ?: 100
                lastDns = SpeedTest.dns()
                doScanBlocking()
                ui {
                    tvPing.text = "Пинг\n${f0(lastPing)} мс"
                    tvRecs.text = buildRecs()
                    tvNets.text = networksText()
                    refresh()
                }
            } finally {
                testing = false
                ui { btnTest.isEnabled = true; btnDiag.isEnabled = true }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun doScanBlocking() {
        scan = try {
            if (hasLoc()) {
                wm.startScan()
                Thread.sleep(2500)
                wm.scanResults ?: emptyList()
            } else emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    // ---------- analysis ----------
    @Suppress("DEPRECATION")
    private fun networksText(): String {
        if (!hasLoc()) return "Без разрешения на геолокацию Android не показывает список сетей."
        if (scan.isEmpty()) return "Сети не найдены. Включи геолокацию в шторке и нажми «Сканировать»."
        return scan.sortedByDescending { it.level }.take(12).joinToString("\n") { r ->
            val n = if (r.SSID.isNullOrEmpty()) "(скрытая)" else r.SSID
            val me = if (r.BSSID == bssid) "●" else " "
            "$me $n  ${bandName(r.frequency)} ch${channelOf(r.frequency)}  ${r.level}dBm"
        }
    }

    @Suppress("DEPRECATION")
    private fun channelAdvice(): List<String> {
        val out = ArrayList<String>()
        val g24 = scan.filter { it.frequency in 2400..2500 }
        if (g24.size >= 2) {
            val best24 = listOf(1, 6, 11).minByOrNull { ch ->
                g24.map { r -> if (abs(channelOf(r.frequency) - ch) < 4) (r.level + 100).coerceAtLeast(0) else 0 }.sum()
            }
            out += "📡 На 2.4 ГГц меньше всего помех на канале $best24. Поставь его в настройках роутера (вручную, не «Авто»)."
        }
        val g5 = scan.filter { it.frequency in 5000..5900 }
        if (g5.isNotEmpty()) {
            val best5 = listOf(36, 40, 44, 48, 149, 153, 157, 161).minByOrNull { c -> g5.count { channelOf(it.frequency) == c } }
            out += "📡 На 5 ГГц свободнее всего канал $best5, ширина канала 80 МГц."
        }
        if (onWifi && scan.isNotEmpty()) {
            val same = scan.count {
                it.BSSID != bssid && abs(it.frequency - freq) < (if (freq < 3000) 20 else 5)
            }
            if (same >= 4) out += "⚠️ На твоём канале сидят ещё $same сетей — он перегружен, смени канал на роутере."
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun buildRecs(): String {
        if (!onWifi) return "Подключись к Wi-Fi, чтобы получить рекомендации."
        val r = ArrayList<String>()
        r += when {
            rssi >= -55 -> "✅ Сигнал отличный ($rssi dBm)."
            rssi >= -67 -> "✅ Сигнал хороший ($rssi dBm)."
            rssi >= -75 -> "⚠️ Сигнал средний ($rssi dBm). Подойди ближе к роутеру или убери преграды: стены, зеркала, аквариумы."
            else -> "❌ Сигнал слабый ($rssi dBm) — это главная причина медленного интернета. Перенеси роутер ближе и повыше или поставь mesh/повторитель."
        }
        if (freq in 2400..2500) {
            r += "⚠️ Ты на 2.4 ГГц: реальный потолок обычно 40-100 Мбит/с. Если роутер двухдиапазонный, подключись к сети 5 ГГц."
            if (scan.any { it.SSID == ssid && it.frequency > 4900 }) r += "💡 Твоя сеть доступна и на 5 ГГц — переключись на неё."
        }
        if (std in 1..4) r += "⚠️ Телефон/роутер работают по ${stdName()}. Для 100-200 Мбит/с нужен Wi-Fi 5 или 6 на 5 ГГц."
        if (link > 0) {
            r += "ℹ️ Линк $link Мбит/с. Реальная скорость обычно ~55% от него: около ${f0(link * 0.55)} Мбит/с."
            if (link < 400) r += "💡 Для стабильных 100-200 Мбит/с нужен линк от 400 Мбит/с: 5 ГГц, ширина канала 80 МГц, сигнал не хуже −60 dBm."
        }
        if (lastPing >= 0) {
            if (lastPing > 60) r += "⚠️ Пинг ${f0(lastPing)} мс — высокий. Бывает при слабом сигнале, загруженном канале или медленном провайдере."
            if (lastJitter > 15) r += "⚠️ Джиттер ${f0(lastJitter)} мс: соединение «скачет» (лаги в играх и звонках)."
            if (lastLoss > 0) r += "❌ Потеряно $lastLoss% пакетов — нестабильное соединение, перезагрузи роутер."
        }
        if (lastDns > 150) r += "⚠️ DNS отвечает медленно (${f0(lastDns)} мс). Включи Частный DNS: dns.google или one.one.one.one (кнопка ниже)."
        if (hasVpn) r += "⚠️ Включён VPN — он режет скорость и влияет на тест. Для честного замера выключи его."
        val plan = etPlan.text.toString().toDoubleOrNull()
        if (lastDown > 0 && plan != null && plan > 0) {
            val ceiling = link * 0.55
            if (lastDown >= plan * 0.8) {
                r += "✅ Ты получаешь ${f0(lastDown)} из ${f0(plan)} Мбит/с по тарифу — всё в норме."
            } else if (link > 0 && ceiling < plan * 0.9) {
                r += "🔎 Узкое место — Wi-Fi: линк даёт потолок ~${f0(ceiling)} Мбит/с при тарифе ${f0(plan)}."
            } else {
                r += "🔎 Wi-Fi способен на ~${f0(ceiling)} Мбит/с, а ты получаешь ${f0(lastDown)}. Скорее всего дело в провайдере или роутере: перезагрузи роутер, проверь кабель, замерь повторно в другое время."
            }
        }
        r += channelAdvice()
        return r.joinToString("\n\n")
    }

    // ---------- live signal ----------
    private fun toggleLive() {
        live = !live
        btnLive.text = if (live) "Остановить" else "Запустить измерение"
        if (live) {
            best = -200
            worst = 0
            main.post(liveTick)
        }
    }

    @Suppress("DEPRECATION")
    private fun updateLive() {
        val r = wm.connectionInfo?.rssi ?: return
        if (r <= -127) return
        best = maxOf(best, r)
        worst = minOf(worst, r)
        tvLive.text = "$r dBm\nЛучшее: $best · худшее: $worst"
        pbLive.progress = (r + 100).coerceIn(0, 70)
    }

    // ---------- history ----------
    private fun saveHistory() {
        val d = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date())
        val line = "$d   ↓${f0(lastDown)}  ↑${f0(lastUp)}  ${f0(lastPing)} мс"
        val old = prefs.getString("hist", "") ?: ""
        val lines = (listOf(line) + old.split("\n").filter { it.isNotBlank() }).take(10)
        prefs.edit().putString("hist", lines.joinToString("\n")).apply()
    }

    private fun showHist() {
        val h = prefs.getString("hist", "") ?: ""
        tvHist.text = if (h.isBlank()) "Пока нет замеров." else h
    }
}
