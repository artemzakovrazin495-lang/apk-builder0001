package app.netpro.clean

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.concurrent.thread

data class AppRow(
    val pkg: String,
    val label: String,
    val size: Long,
    val cache: Long,
    val lastUsed: Long,
    val system: Boolean
)

class MainActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())

    private fun <T : View> v(id: Int) = lazy { findViewById<T>(id) }
    private val gauge: GaugeView by v(R.id.gauge)
    private val tvScore: TextView by v(R.id.tvScore)
    private val tvVerdict: TextView by v(R.id.tvVerdict)
    private val tvRam: TextView by v(R.id.tvRam)
    private val pbRam: ProgressBar by v(R.id.pbRam)
    private val btnRam: Button by v(R.id.btnRam)
    private val tvRamResult: TextView by v(R.id.tvRamResult)
    private val tvStorage: TextView by v(R.id.tvStorage)
    private val pbStorage: ProgressBar by v(R.id.pbStorage)
    private val btnCache: Button by v(R.id.btnCache)
    private val tvApps: TextView by v(R.id.tvApps)
    private val btnGrant: Button by v(R.id.btnGrant)
    private val btnBig: Button by v(R.id.btnBig)
    private val btnUnused: Button by v(R.id.btnUnused)
    private val tvBattery: TextView by v(R.id.tvBattery)
    private val tvRecs: TextView by v(R.id.tvRecs)

    private var apps: List<AppRow> = emptyList()
    private var ramPct = 0
    private var storagePct = 0
    private var freeBytes = 0L
    private var battTemp = 0.0
    private var battLevel = 0
    private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.root)) { view, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        gauge.fixedMax = 100f
        btnRam.setOnClickListener { freeRam() }
        btnCache.setOnClickListener { cacheAction() }
        btnGrant.setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (e: Exception) {}
        }
        btnBig.setOnClickListener {
            if (apps.isEmpty()) toastWait()
            else showApps("Самые тяжёлые приложения", apps.sortedByDescending { it.size }.take(25), false)
        }
        btnUnused.setOnClickListener {
            if (apps.isEmpty()) toastWait()
            else {
                val u = unused()
                if (u.isEmpty()) Toast.makeText(this, "Таких приложений нет", Toast.LENGTH_SHORT).show()
                else showApps("Не запускались 30+ дней — нажми, чтобы удалить", u.take(30), true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun toastWait() {
        Toast.makeText(this, "Нужен доступ к статистике или подожди, идёт анализ", Toast.LENGTH_SHORT).show()
    }

    private fun memInfo(): ActivityManager.MemoryInfo {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    }

    private fun gb(b: Long) = "%.1f".format(b / 1073741824.0)
    private fun mbs(b: Long) = if (b >= 1073741824L) gb(b) + " ГБ" else (b / 1048576).toString() + " МБ"

    @Suppress("DEPRECATION")
    private fun hasUsage(): Boolean {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (android.os.Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        else
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun refresh() {
        val m = memInfo()
        ramPct = ((m.totalMem - m.availMem) * 100 / m.totalMem).toInt()
        tvRam.text = "Занято ${gb(m.totalMem - m.availMem)} из ${gb(m.totalMem)} ГБ ($ramPct%)"
        pbRam.progress = ramPct

        val st = StatFs(Environment.getDataDirectory().path)
        val total = st.totalBytes
        freeBytes = st.availableBytes
        storagePct = ((total - freeBytes) * 100 / total).toInt()
        tvStorage.text = "Занято ${gb(total - freeBytes)} из ${gb(total)} ГБ · свободно ${gb(freeBytes)} ГБ"
        pbStorage.progress = storagePct

        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        battLevel = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        battTemp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val health = when (b?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "хорошее"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "перегрев"
            BatteryManager.BATTERY_HEALTH_DEAD -> "изношена"
            else -> "неизвестно"
        }
        val charging = b?.getIntExtra(BatteryManager.EXTRA_STATUS, 0) == BatteryManager.BATTERY_STATUS_CHARGING
        tvBattery.text = "Заряд $battLevel%${if (charging) " (заряжается)" else ""}\nТемпература ${"%.1f".format(battTemp)} °C\nСостояние: $health"

        val usage = hasUsage()
        btnGrant.visibility = if (usage) View.GONE else View.VISIBLE
        btnBig.isEnabled = usage
        btnUnused.isEnabled = usage
        if (usage) {
            tvApps.text = if (apps.isEmpty()) "Анализирую приложения..." else appsSummary()
            scanApps()
        } else {
            tvApps.text = "Чтобы увидеть размеры приложений и то, чем ты давно не пользуешься, выдай доступ к статистике использования. Данные не покидают телефон."
        }
        updateRecs()
    }

    private fun unused(): List<AppRow> {
        val limit = System.currentTimeMillis() - 30L * 86400000L
        return apps.filter { !it.system && it.lastUsed < limit }.sortedByDescending { it.size }
    }

    private fun appsSummary(): String {
        val cache = apps.sumOf { it.cache }
        val un = unused()
        return "Приложений: ${apps.size}\nКэш всех приложений: ${mbs(cache)}\nДавно не используются: ${un.size} (${mbs(un.sumOf { it.size })})"
    }

    private fun scanApps() {
        if (scanning) return
        scanning = true
        thread {
            try {
                val pm = packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val launch = pm.queryIntentActivities(intent, 0).distinctBy { it.activityInfo.packageName }
                val ssm = getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager
                val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                val now = System.currentTimeMillis()
                val usage = usm.queryAndAggregateUsageStats(now - 90L * 86400000L, now)
                val rows = ArrayList<AppRow>()
                for (ri in launch) {
                    val pkg = ri.activityInfo.packageName
                    if (pkg == packageName) continue
                    val sys = (ri.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    try {
                        val s = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, Process.myUserHandle())
                        rows.add(
                            AppRow(
                                pkg, ri.loadLabel(pm).toString(),
                                s.appBytes + s.dataBytes, s.cacheBytes,
                                usage[pkg]?.lastTimeUsed ?: 0L, sys
                            )
                        )
                    } catch (e: Exception) {
                    }
                }
                apps = rows
                runOnUiThread {
                    tvApps.text = appsSummary()
                    updateRecs()
                }
            } catch (e: Exception) {
            } finally {
                scanning = false
            }
        }
    }

    private fun showApps(title: String, list: List<AppRow>, uninstall: Boolean) {
        val now = System.currentTimeMillis()
        val items = list.map {
            val last = if (it.lastUsed == 0L) "нет данных" else "${(now - it.lastUsed) / 86400000L} дн. назад"
            "${it.label}\n${mbs(it.size)} · кэш ${mbs(it.cache)} · $last"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(items) { _, i ->
                val p = Uri.parse("package:" + list[i].pkg)
                try {
                    if (uninstall) startActivity(Intent(Intent.ACTION_DELETE, p))
                    else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, p))
                } catch (e: Exception) {
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun cacheAction() {
        cacheDir.deleteRecursively()
        externalCacheDir?.deleteRecursively()
        if (hasUsage() && apps.isNotEmpty()) {
            showApps("Самый большой кэш: открой приложение → Хранилище → Очистить кэш", apps.sortedByDescending { it.cache }.take(25), false)
        } else {
            try {
                startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    private fun freeRam() {
        btnRam.isEnabled = false
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val before = memInfo().availMem
        val home = packageManager
            .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            ?.activityInfo?.packageName
        val launch = packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != packageName && it != home }
        launch.forEach { am.killBackgroundProcesses(it) }
        cacheDir.deleteRecursively()
        main.postDelayed({
            val freed = ((memInfo().availMem - before) / 1048576).coerceAtLeast(0)
            tvRamResult.text = "Освобождено: $freed МБ. Android сам перезапустит нужные приложения, поэтому эффект временный — это нормальная работа системы."
            btnRam.isEnabled = true
            refresh()
        }, 1500)
    }

    private fun updateRecs() {
        var score = 100
        score -= (ramPct - 60).coerceAtLeast(0) / 2
        score -= (storagePct - 70).coerceAtLeast(0)
        val cacheMb = apps.sumOf { it.cache } / 1048576
        score -= (cacheMb / 500).toInt().coerceAtMost(10)
        score -= unused().size.coerceAtMost(10)
        if (battTemp > 40) score -= 5
        score = score.coerceIn(0, 100)
        gauge.value = score.toFloat()
        gauge.arcColor = when {
            score >= 80 -> 0xFF27AE60.toInt()
            score >= 60 -> 0xFFF2994A.toInt()
            else -> 0xFFEB5757.toInt()
        }
        tvScore.text = score.toString()
        tvVerdict.text = when {
            score >= 80 -> "Телефон в хорошей форме"
            score >= 60 -> "Есть что улучшить"
            else -> "Нужна уборка"
        }

        val r = ArrayList<String>()
        if (ramPct >= 85) r += "⚠️ ОЗУ занята на $ramPct%. Закрой тяжёлые приложения или перезагрузи телефон: это лечит лаги лучше любых «ускорителей»."
        else r += "✅ ОЗУ в порядке ($ramPct%). Пустая память не нужна: Android специально держит приложения в ней, чтобы они открывались быстрее."
        if (freeBytes < 5L * 1073741824L || storagePct >= 90) r += "❌ Мало места: свободно ${gb(freeBytes)} ГБ. Когда остаётся меньше 10%, телефон заметно тормозит. Удали ненужные приложения и перенеси фото/видео в облако."
        else if (storagePct >= 80) r += "⚠️ Хранилище заполнено на $storagePct%. Скоро понадобится чистка."
        else r += "✅ Места достаточно ($storagePct% занято)."
        if (apps.isNotEmpty()) {
            if (cacheMb > 1024) r += "🧹 Кэш приложений занимает ${mbs(cacheMb * 1048576)}. Его можно безопасно очистить кнопкой «Очистить кэш»."
            val un = unused()
            if (un.isNotEmpty()) r += "🗑 ${un.size} приложений не запускались 30+ дней и занимают ${mbs(un.sumOf { it.size })}. Нажми «Давно не используются»."
        } else if (!hasUsage()) {
            r += "ℹ️ Выдай доступ к статистике использования, чтобы увидеть, какие приложения занимают больше всего места."
        }
        if (battTemp > 40) r += "🔥 Батарея горячая (${"%.1f".format(battTemp)} °C): сними чехол, не пользуйся при зарядке, закрой игры."
        if (battLevel in 0..15) r += "🔋 Заряд низкий — включи режим экономии."
        r += "💡 Раз в 1-2 недели перезагружай телефон и держи обновления системы и приложений включёнными."
        tvRecs.text = r.joinToString("\n\n")
    }
}
