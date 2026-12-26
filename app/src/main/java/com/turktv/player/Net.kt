package com.turktv.player

import android.content.Context
import android.os.Build
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

object Net {

    fun get(url: String, timeoutMs: Int = 10000): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("Cache-Control", "no-cache")
        conn.setRequestProperty("User-Agent", "TurkTV")
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP " + conn.responseCode)
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun download(url: String, dest: File, onProgress: (Int) -> Unit) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent", "TurkTV")
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP " + conn.responseCode)
            val total = conn.contentLength
            var done = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPercent) {
                                lastPercent = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Gist dosyasını günceller (GitHub, "gist" izinli klasik anahtar ister). */
    fun patchGist(gistId: String, token: String, fileName: String, content: String) {
        val files = JSONObject().put(fileName, JSONObject().put("content", content))
        val body = JSONObject().put("files", files).toString()
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url("https://api.github.com/gists/$gistId")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "TurkTV")
            .patch(body.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val code = resp.code
                throw IOException(
                    when (code) {
                        401 -> "Anahtar geçersiz (401) · Token ungültig"
                        403 -> "İzin yok (403) · Keine Berechtigung"
                        404 -> "Gist bulunamadı (404) · Gist nicht gefunden"
                        else -> "HTTP $code"
                    }
                )
            }
        }
    }
}

/** Android 5-7 cihazlarda eksik olan yeni kök sertifikaları ekler (ör. Let's Encrypt). */
object TrustFix {
    fun install(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) return
        try {
            val ks = KeyStore.getInstance(KeyStore.getDefaultType())
            ks.load(null, null)

            val sys = KeyStore.getInstance("AndroidCAStore")
            sys.load(null, null)
            val aliases = sys.aliases()
            while (aliases.hasMoreElements()) {
                val a = aliases.nextElement()
                val c = sys.getCertificate(a)
                if (c != null) ks.setCertificateEntry("sys_$a", c)
            }

            val cf = CertificateFactory.getInstance("X.509")
            val files = ctx.assets.list("certs") ?: emptyArray()
            for (f in files) {
                ctx.assets.open("certs/$f").use { input ->
                    val cert = cf.generateCertificate(input)
                    ks.setCertificateEntry("app_$f", cert)
                }
            }

            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(ks)
            val sc = SSLContext.getInstance("TLS")
            sc.init(null, tmf.trustManagers, null)
            HttpsURLConnection.setDefaultSSLSocketFactory(sc.socketFactory)
        } catch (e: Exception) {
            // sertifika eklenemezse sistemin kendi ayarı kullanılır
        }
    }
}

object Updater {
    class Info(val code: Int, val url: String)

    /** GitHub'daki son sürümü okur. Etiket "v15" ise sürüm numarası 15'tir. */
    fun check(repo: String): Info? {
        val text = Net.get("https://api.github.com/repos/$repo/releases/latest")
        val o = JSONObject(text)
        val tag = o.optString("tag_name")
        val code = tag.filter { it.isDigit() }.toIntOrNull() ?: return null
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name")
            val url = a.optString("browser_download_url")
            if (name.endsWith(".apk") && url.isNotEmpty()) return Info(code, url)
        }
        return null
    }
}
