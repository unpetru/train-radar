package ro.trainradar.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

object Http {
    private val USER_AGENT = "TrainRadar/${ro.trainradar.BuildConfig.VERSION_NAME} (Android)"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request()
            if (req.header("User-Agent") != null) chain.proceed(req)
            else chain.proceed(req.newBuilder().header("User-Agent", USER_AGENT).build())
        }
        .build()

    suspend fun getString(url: String): String = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} (${r.request.url.host})")
            r.body!!.string()
        }
    }

    /** Downloads to a temp file and renames, so a broken download never replaces a good file. */
    suspend fun download(url: String, target: File, onProgress: (Long, Long) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code} (${r.request.url.host})")
                val body = r.body!!
                val total = body.contentLength()
                val tmp = File(target.parentFile, target.name + ".part")
                // A failed or cancelled download leaves no half file behind.
                try { tmp.outputStream().use { out ->
                    body.byteStream().use { inp ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                } } catch (e: Throwable) {
                    tmp.delete()
                    throw e
                }
                if (!tmp.renameTo(target)) {
                    target.delete()
                    if (!tmp.renameTo(target)) throw IOException("Cannot save ${target.name}")
                }
            }
        }
}
