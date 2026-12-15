package ai.wasti.nexus

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.googlecode.tesseract.android.TessBaseAPI
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class NexusOcrModelDescriptor(val languageCode: String, val expectedBytes: Long, val gitBlobSha: String, val downloadUrl: String)
internal data class NexusArabicUrduOcrResult(val text: String, val status: String)

/** Verified optional offline Arabic/Urdu OCR using official Tesseract fast models. */
internal object NexusArabicUrduOcr {
    internal val modelDescriptors = listOf(
        NexusOcrModelDescriptor("ara", 1_432_056L, "c8d129c67821c1592cac46836686b057ecc203dc", "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/ara.traineddata"),
        NexusOcrModelDescriptor("urd", 1_398_718L, "715a159d4abea25294c82971be28be215b3d1c4a", "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/urd.traineddata")
    )
    private const val MAX_MODEL_BYTES = 2_000_000L
    private val lock = Any()
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).followRedirects(true).build()

    fun recognize(context: Context, bitmap: Bitmap): NexusArabicUrduOcrResult = synchronized(lock) {
        val root = File(context.filesDir, "nexus-tesseract")
        val tessdata = File(root, "tessdata")
        val missing = modelDescriptors.filterNot { isVerified(File(tessdata, "${it.languageCode}.traineddata"), it) }
        if (missing.isNotEmpty()) return NexusArabicUrduOcrResult(
            "",
            "Arabic/Urdu OCR models are not installed. Open NEXUS Settings and choose Download Arabic/Urdu OCR models once while online; OCR then works offline."
        )
        val api = runCatching { TessBaseAPI() }.getOrElse {
            return NexusArabicUrduOcrResult("", "Arabic/Urdu OCR engine could not initialize: ${it.message.orEmpty().take(180)}")
        }
        try {
            if (!api.init(root.absolutePath + File.separator, "ara+urd", TessBaseAPI.OEM_LSTM_ONLY))
                return NexusArabicUrduOcrResult("", "Arabic/Urdu models were verified but Tesseract initialization failed.")
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            api.setImage(bitmap)
            val text = api.getUTF8Text().orEmpty().trim().take(100_000)
            NexusArabicUrduOcrResult(text, if (text.isBlank()) "Arabic/Urdu offline models are installed; no text was recognized in this image."
                else "Arabic and Urdu offline OCR completed using verified local models.")
        } catch (error: Exception) {
            NexusArabicUrduOcrResult("", "Arabic/Urdu OCR failed safely: ${error.message.orEmpty().take(180)}")
        } finally { api.recycle() }
    }

    suspend fun downloadModels(context: Context): String = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val capabilities = manager?.getNetworkCapabilities(manager.activeNetwork)
            if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) {
                return@synchronized "Connect to a validated internet connection to download the 2.8 MB OCR models. Your files are not uploaded."
            }
            val root = File(context.filesDir, "nexus-tesseract")
            val failure = ensureModels(File(root, "tessdata"))
            if (failure == null) "Arabic and Urdu OCR models downloaded and verified. They are now available offline."
            else "Arabic/Urdu OCR model download failed: $failure"
        }
    }

    private fun ensureModels(tessdata: File): String? {
        return try {
            require(tessdata.exists() || tessdata.mkdirs()) { "Private OCR model storage could not be created." }
            modelDescriptors.forEach { model ->
                val target = File(tessdata, "${model.languageCode}.traineddata")
                if (!isVerified(target, model)) {
                    target.delete()
                    downloadAndVerify(target, model)
                }
            }
            null
        } catch (error: Exception) {
            error.message.orEmpty().ifBlank { "The model download or integrity check failed." }.take(220)
        }
    }

    private fun isVerified(file: File, model: NexusOcrModelDescriptor): Boolean =
        file.isFile && file.length() == model.expectedBytes && gitBlobSha(file) == model.gitBlobSha

    private fun downloadAndVerify(target: File, model: NexusOcrModelDescriptor) {
        require(model.expectedBytes in 1L..MAX_MODEL_BYTES) { "The OCR model manifest exceeds the allowed download size." }
        val request = Request.Builder().url(model.downloadUrl).header("Accept", "application/octet-stream")
            .header("User-Agent", "WASTI-NEXUS-Offline-OCR").build()
        val temporary = File(target.parentFile, "${target.name}.download")
        try {
            http.newCall(request).execute().use { response ->
                require(response.isSuccessful) { "Could not download the ${model.languageCode} OCR model (HTTP ${response.code})." }
                val body = response.body ?: throw IllegalStateException("The OCR model server returned an empty response.")
                val declared = body.contentLength()
                require(declared == -1L || declared == model.expectedBytes) { "The OCR model size did not match the trusted manifest." }
                body.byteStream().use { input ->
                    FileOutputStream(temporary).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= model.expectedBytes) { "The OCR model download exceeded its size limit." }
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                        require(total == model.expectedBytes) { "The OCR model download was incomplete." }
                    }
                }
            }
            require(gitBlobSha(temporary) == model.gitBlobSha) { "The downloaded ${model.languageCode} OCR model failed its integrity check." }
            if (target.exists()) target.delete()
            check(temporary.renameTo(target)) { "The verified OCR model could not be installed atomically." }
        } finally { temporary.delete() }
    }

    /** GitHub immutable blob identity over the exact downloaded bytes. */
    private fun gitBlobSha(file: File): String {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update("blob ${file.length()}\u0000".toByteArray(Charsets.US_ASCII))
        FileInputStream(file).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
