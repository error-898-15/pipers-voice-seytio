package com.pipers.seytio.data

import android.content.Context
import com.pipers.seytio.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

@Serializable
data class SeytioVoiceProfile(
    @SerialName("speaker_id") val speakerId: Int = 0,
    val id: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("original_file") val originalFile: String = "",
    @SerialName("packed_wav") val packedWav: String,
    val role: String, // "female", "male", or "multi"
    val language: String = "hi-IN",
    @SerialName("sample_rate") val sampleRate: Int = 22050,
    @SerialName("duration_sec") val durationSec: Float = 2.0f,
    @SerialName("pitch_hz") val pitchHz: Float = 160f,
    @SerialName("spectral_centroid_hz") val spectralCentroidHz: Float = 1500f,
    @SerialName("low_band_gain") val lowBandGain: Float = 1.0f,
    @SerialName("mid_band_gain") val midBandGain: Float = 1.0f,
    @SerialName("high_band_gain") val highBandGain: Float = 1.0f
)

@Serializable
data class SeytioManifest(
    val engine: String = "Pipers Voice Seytio",
    val version: String = "1.2.0",
    val language: String = "hi-IN",
    @SerialName("third_party_models") val thirdPartyModels: Boolean = false,
    @SerialName("onnx_model") val onnxModel: String = "pipers_seytio_hi.onnx",
    @SerialName("sample_rate") val sampleRate: Int = 22050,
    @SerialName("voice_count") val voiceCount: Int = 0,
    val voices: List<SeytioVoiceProfile> = emptyList()
)

@Serializable
private data class GitHubContentEntry(
    val name: String,
    val type: String = "file",
    @SerialName("download_url") val downloadUrl: String? = null
)

class SeytioVoiceManager(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    val voicesDir: File
        get() = File(context.filesDir, "seytio_voices").apply { mkdirs() }

    val asrRootDir: File
        get() = File(context.filesDir, "seytio_asr").apply { mkdirs() }

    val asrModelDir: File
        get() = File(asrRootDir, "vosk-model-small-en-us-0.15")

    val manifestFile: File
        get() = File(voicesDir, "seytio_manifest.json")

    val onnxModelFile: File
        get() = File(voicesDir, "pipers_seytio_hi.onnx")

    fun isInstalledOffline(): Boolean {
        return manifestFile.exists() && loadLocalManifest()?.voices?.isNotEmpty() == true
    }

    fun isAsrModelInstalled(): Boolean {
        return asrModelDir.exists() && File(asrModelDir, "am/final.mdl").exists()
    }

    fun loadLocalManifest(): SeytioManifest? {
        if (!manifestFile.exists()) return null
        return runCatching {
            json.decodeFromString<SeytioManifest>(manifestFile.readText())
        }.getOrNull()
    }

    fun resolveSampleFile(profile: SeytioVoiceProfile): File {
        return File(voicesDir, profile.packedWav)
    }

    /**
     * Downloads the compact 41 MB offline speech recognition model once so
     * English/foreign videos transcribe completely offline on-device.
     */
    suspend fun ensureOfflineAsrModel(
        onProgress: (percent: Int, status: String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        if (isAsrModelInstalled()) return@withContext asrModelDir

        val asrUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        onProgress(10, "Downloading offline speech recognition engine (41 MB, one-time)...")

        val request = Request.Builder()
            .url(asrUrl)
            .header("User-Agent", "PipersVoiceSeytio-Android")
            .build()

        val tempZip = File(context.cacheDir, "seytio_asr_en.zip")
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful || response.body == null) {
                error("Could not download offline speech engine (HTTP ${response.code}). Check internet for one-time setup.")
            }
            val body = response.body!!
            val totalBytes = body.contentLength().coerceAtLeast(1L)
            body.byteStream().use { input ->
                FileOutputStream(tempZip).use { output ->
                    val buf = ByteArray(32768)
                    var copied = 0L
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                        copied += read
                        val pct = 12 + ((copied * 72) / totalBytes).toInt().coerceIn(0, 72)
                        onProgress(pct, "Downloading offline speech recognizer (${copied / (1024 * 1024)} MB)...")
                    }
                }
            }
        }

        onProgress(88, "Extracting offline speech recognition engine...")
        unzipSafe(tempZip, asrRootDir)
        tempZip.delete()
        require(isAsrModelInstalled()) { "Offline speech model extraction incomplete." }
        onProgress(100, "Offline speech engine ready.")
        asrModelDir
    }

    /**
     * Downloads the user's personal compiled voice pack directly from their own
     * GitHub repository Release (seytio-voices-latest) or raw Voice/samples/,
     * and also ensures the offline speech recognition engine is ready.
     * Zero external third-party voice URLs are ever used.
     */
    suspend fun downloadAndSetupPersonalVoices(
        owner: String = BuildConfig.GITHUB_OWNER,
        repo: String = BuildConfig.GITHUB_REPO,
        onProgress: (percent: Int, status: String) -> Unit
    ): Result<SeytioManifest> = withContext(Dispatchers.IO) {
        runCatching {
            val zipUrl = "https://github.com/$owner/$repo/releases/download/seytio-voices-latest/seytio_voices_hi_pack.zip"
            onProgress(8, "Connecting to github.com/$owner/$repo...")

            var loadedManifest: SeytioManifest? = null
            val request = Request.Builder()
                .url(zipUrl)
                .header("User-Agent", "PipersVoiceSeytio-Android")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful && response.body != null) {
                    val body = response.body!!
                    val totalBytes = body.contentLength().coerceAtLeast(1L)
                    val tempZip = File(context.cacheDir, "seytio_voices_hi_pack.zip")

                    body.byteStream().use { input ->
                        FileOutputStream(tempZip).use { output ->
                            val buf = ByteArray(16384)
                            var copied = 0L
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                copied += read
                                val pct = 10 + ((copied * 35) / totalBytes).toInt().coerceIn(0, 35)
                                onProgress(pct, "Downloading personal Hindi voice pack...")
                            }
                        }
                    }

                    onProgress(48, "Extracting personal Voice/samples profiles...")
                    unzipSafe(tempZip, voicesDir)
                    tempZip.delete()
                    loadedManifest = loadLocalManifest()
                }
            }

            val manifest = loadedManifest ?: run {
                onProgress(25, "Checking raw Voice/samples/ in $owner/$repo...")
                syncRawSamplesFolder(owner, repo) { p, msg ->
                    onProgress(25 + (p / 4), msg)
                }
            }

            if (!isAsrModelInstalled()) {
                ensureOfflineAsrModel { p, msg ->
                    onProgress(52 + ((p * 46) / 100), msg)
                }
            }

            onProgress(100, "Ready offline: ${manifest.voices.size} personal voices + Speech-to-Hindi engine installed.")
            manifest
        }
    }

    private fun syncRawSamplesFolder(
        owner: String,
        repo: String,
        onProgress: (Int, String) -> Unit
    ): SeytioManifest {
        val apiUrl = "https://api.github.com/repos/$owner/$repo/contents/${BuildConfig.SAMPLES_PATH}"
        val req = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "PipersVoiceSeytio-Android")
            .build()

        val profiles = mutableListOf<SeytioVoiceProfile>()
        val samplesOut = File(voicesDir, "samples").apply { mkdirs() }
        val allowedExts = setOf("wav", "mp3", "ogg", "m4a", "flac")

        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                error("Upload your audio samples to github.com/$owner/$repo/Voice/samples/ and run the Voice Pack GitHub Action first.")
            }
            val bodyText = res.body?.string().orEmpty()
            val entries = json.decodeFromString<List<GitHubContentEntry>>(bodyText)
                .filter { entry ->
                    entry.type == "file" &&
                        entry.downloadUrl != null &&
                        entry.name.substringAfterLast('.', "").lowercase() in allowedExts
                }

            if (entries.isEmpty()) {
                error("No audio files found in Voice/samples/ yet.")
            }

            entries.forEachIndexed { idx, entry ->
                val fileName = entry.name
                val downloadUrl = entry.downloadUrl!!
                val pct = 40 + (((idx + 1) * 50) / entries.size)
                onProgress(pct, "Downloading $fileName...")

                val dlReq = Request.Builder().url(downloadUrl).build()
                httpClient.newCall(dlReq).execute().use { fileRes ->
                    if (fileRes.isSuccessful && fileRes.body != null) {
                        val dest = File(samplesOut, fileName)
                        fileRes.body!!.byteStream().use { input ->
                            FileOutputStream(dest).use { out -> input.copyTo(out) }
                        }
                        val lower = fileName.lowercase()
                        val role = when {
                            lower.contains("group") || lower.contains("multi") -> "multi"
                            lower.contains("girl") || lower.contains("female") || lower.contains("woman") || lower.contains("women") -> "female"
                            lower.contains("male") || lower.contains("boy") || lower.contains("man") -> "male"
                            else -> "female"
                        }
                        profiles.add(
                            SeytioVoiceProfile(
                                speakerId = idx,
                                id = "seytio_${idx}_$role",
                                displayName = fileName.substringBeforeLast('.').replace('_', ' '),
                                originalFile = fileName,
                                packedWav = "samples/$fileName",
                                role = role,
                                pitchHz = if (role == "female") 220f else if (role == "male") 138f else 170f
                            )
                        )
                    }
                }
            }
        }

        val manifest = SeytioManifest(
            voiceCount = profiles.size,
            voices = profiles
        )
        manifestFile.writeText(json.encodeToString(SeytioManifest.serializer(), manifest))
        onProgress(100, "Personal voice samples ready offline (${profiles.size} voices).")
        return manifest
    }

    private fun unzipSafe(zipFile: File, targetDir: File) {
        val canonicalRoot = targetDir.canonicalPath
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                    throw SecurityException("Blocked zip path traversal: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }
}
