package app.netpro.wifi

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.abs

data class PingResult(val avg: Double, val jitter: Double, val lossPct: Int)

object SpeedTest {
    private const val DOWN = "https://speed.cloudflare.com/__down?bytes=50000000"
    private const val UP = "https://speed.cloudflare.com/__up"

    fun ping(count: Int = 10): PingResult? {
        val t = ArrayList<Double>()
        var lost = 0
        repeat(count) {
            val s = Socket()
            try {
                val a = System.nanoTime()
                s.connect(InetSocketAddress("1.1.1.1", 443), 1500)
                t.add((System.nanoTime() - a) / 1e6)
            } catch (e: Exception) {
                lost++
            } finally {
                try { s.close() } catch (e: Exception) {}
            }
            Thread.sleep(120)
        }
        if (t.isEmpty()) return null
        var j = 0.0
        for (i in 1 until t.size) j += abs(t[i] - t[i - 1])
        j = if (t.size > 1) j / (t.size - 1) else 0.0
        return PingResult(t.average(), j, lost * 100 / count)
    }

    fun dns(): Double {
        val hosts = listOf("www.google.com", "www.cloudflare.com", "www.wikipedia.org")
        val times = ArrayList<Double>()
        for (h in hosts) {
            val a = System.nanoTime()
            try {
                InetAddress.getByName(h)
                times.add((System.nanoTime() - a) / 1e6)
            } catch (e: Exception) {}
        }
        return if (times.isEmpty()) -1.0 else times.average()
    }

    fun download(seconds: Int, threads: Int = 4, onSpeed: (Double) -> Unit): Double =
        transfer(seconds, threads, onSpeed) { stop, count ->
            val c = URL(DOWN).openConnection() as HttpURLConnection
            c.connectTimeout = 5000
            c.readTimeout = 5000
            val buf = ByteArray(131072)
            try {
                c.inputStream.use { s ->
                    while (!stop.get()) {
                        val n = s.read(buf)
                        if (n < 0) break
                        count.addAndGet(n.toLong())
                    }
                }
            } finally {
                c.disconnect()
            }
        }

    fun upload(seconds: Int, threads: Int = 3, onSpeed: (Double) -> Unit): Double =
        transfer(seconds, threads, onSpeed) { stop, count ->
            val size = 8_000_000
            val c = URL(UP).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 5000
            c.readTimeout = 8000
            c.setFixedLengthStreamingMode(size)
            val buf = ByteArray(65536)
            try {
                c.outputStream.use { os ->
                    var sent = 0
                    while (sent < size && !stop.get()) {
                        val n = minOf(buf.size, size - sent)
                        os.write(buf, 0, n)
                        sent += n
                        count.addAndGet(n.toLong())
                    }
                }
                if (!stop.get()) c.responseCode
            } finally {
                c.disconnect()
            }
        }

    private fun transfer(
        seconds: Int,
        threads: Int,
        onSpeed: (Double) -> Unit,
        work: (AtomicBoolean, AtomicLong) -> Unit
    ): Double {
        val stop = AtomicBoolean(false)
        val bytes = AtomicLong(0)
        val workers = List(threads) {
            thread(isDaemon = true) {
                while (!stop.get()) {
                    try {
                        work(stop, bytes)
                    } catch (e: Exception) {
                        if (!stop.get()) Thread.sleep(200)
                    }
                }
            }
        }
        val start = System.nanoTime()
        val total = seconds * 1_000_000_000L
        var warmT = 0L
        var warmB = 0L
        var lastT = start
        var lastB = 0L
        var result = 0.0
        while (System.nanoTime() - start < total) {
            Thread.sleep(200)
            val now = System.nanoTime()
            val b = bytes.get()
            if (warmT == 0L && now - start > 1_500_000_000L) {
                warmT = now
                warmB = b
            }
            result = if (warmT == 0L) {
                (b - lastB) * 8.0 / 1e6 / ((now - lastT) / 1e9)
            } else {
                (b - warmB) * 8.0 / 1e6 / ((now - warmT) / 1e9)
            }
            lastT = now
            lastB = b
            onSpeed(result)
        }
        stop.set(true)
        for (w in workers) {
            try { w.join(1500) } catch (e: Exception) {}
        }
        return result
    }
}
