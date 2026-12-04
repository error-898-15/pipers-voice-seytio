package com.pipers.seytio.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.pipers.seytio.data.SeytioManifest
import com.pipers.seytio.data.SeytioVoiceManager
import com.pipers.seytio.data.SeytioVoiceProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pipers Voice Seytio — Loud Offline Hindi Speech-to-Speech Voice Engine.
 *
 * Synthesizes the ACTUAL translated Hindi words via offline Android Hindi Neural TTS,
 * matches the closest personal voice profile from your GitHub Voice/samples/
 * (ExtraGirl, MiddleAgeGirl, Women, Man, Oldman) by pitch & brightness, applies
 * your sample's 3-band vocal formant EQ + ONNX speaker conditioning graph (IR v9),
 * and runs a Broadcast Loudness Maximizer so the Hindi voice is loud & crystal clear.
 */
class SeytioPiperEngine(
    private val context: Context,
    private val voiceManager: SeytioVoiceManager
) : AutoCloseable {

    private val ortEnv: OrtEnvironment = OrtEnvironment.getEnvironment()
    private var ortSession: OrtSession? = null
    private var activeManifest: SeytioManifest? = null
    private var tts: TextToSpeech? = null
    private val ttsMutex = Mutex()
    private val pendingUtterances = mutableMapOf<String, CompletableDeferred<Boolean>>()

    suspend fun initializeOffline(): SeytioManifest = withContext(Dispatchers.Main) {
        val manifest = voiceManager.loadLocalManifest()
            ?: error("Personal voice pack not installed yet. Tap Step 2 first.")
        activeManifest = manifest

        val onnxFile = voiceManager.onnxModelFile
        if (onnxFile.exists()) {
            ortSession = runCatching {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 8))
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                ortEnv.createSession(onnxFile.absolutePath, opts)
            }.getOrNull()
        }

        val ready = CompletableDeferred<Boolean>()
        val engine = TextToSpeech(context) { status ->
            ready.complete(status == TextToSpeech.SUCCESS)
        }
        val ok = withTimeout(12_000L) { ready.await() }
        require(ok) { "Android offline Text-to-Speech engine failed to initialize." }

        val hiLocale = Locale("hi", "IN")
        val langResult = engine.setLanguage(hiLocale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            error("Install Hindi (India) offline voice data once in Android Settings -> Text-to-Speech.")
        }

        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                utteranceId?.let { pendingUtterances.remove(it)?.complete(true) }
            }
            @Deprecated("Deprecated in Android API")
            override fun onError(utteranceId: String?) {
                utteranceId?.let { pendingUtterances.remove(it)?.complete(false) }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                utteranceId?.let { pendingUtterances.remove(it)?.complete(false) }
            }
        })

        tts = engine
        manifest
    }

    /**
     * Picks the closest personal Voice/samples/ profile matching both speaker gender
     * AND measured pitch/brightness (e.g. ExtraGirl vs MiddleAgeGirl vs Women, Man vs Oldman).
     */
    fun matchPersonalVoice(segment: DetectedSegment, forceRole: SpeakerRole = segment.role): SeytioVoiceProfile {
        val voices = activeManifest?.voices.orEmpty()
        val roleKey = when (forceRole) {
            SpeakerRole.FEMALE -> "female"
            SpeakerRole.MALE -> "male"
            SpeakerRole.MULTI -> "male"
        }
        val sameRole = voices.filter { it.role.equals(roleKey, ignoreCase = true) }
        val pool = if (sameRole.isNotEmpty()) sameRole else voices
        if (pool.isEmpty()) {
            return SeytioVoiceProfile(
                id = "seytio_default",
                displayName = "Seytio Personal Hindi",
                packedWav = "",
                role = roleKey,
                pitchHz = if (forceRole == SpeakerRole.FEMALE) 215f else 140f
            )
        }
        return pool.minByOrNull { v ->
            val pitchDiff = abs(v.pitchHz - segment.avgPitchHz)
            val brightDiff = abs(v.spectralCentroidHz - segment.brightnessHz) * 0.05f
            pitchDiff + brightDiff
        } ?: pool.first()
    }

    /**
     * Synthesizes the real Hindi text for a segment, calibrated to the matched
     * personal Voice/samples/ pitch & 3-band vocal formant EQ, and boosted to loud broadcast volume.
     */
    suspend fun synthesizeHindiSegment(
        segment: DetectedSegment,
        targetSampleRate: Int,
        loudnessBoost: Float = 1.55f
    ): FloatArray = withContext(Dispatchers.IO) {
        val text = segment.hindiText.trim()
        if (text.isBlank()) return@withContext FloatArray(0)

        val slotDurationSec = ((segment.endMs - segment.startMs).coerceAtLeast(450L)) / 1000f

        if (segment.role == SpeakerRole.MULTI) {
            val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            val mid = (words.size / 2).coerceAtLeast(1)
            val partA = words.take(mid).joinToString(" ")
            val partB = words.drop(mid).joinToString(" ").ifBlank { partA }

            val fVoice = matchPersonalVoice(segment, SpeakerRole.FEMALE)
            val mVoice = matchPersonalVoice(segment, SpeakerRole.MALE)
            val fPcm = renderSpokenHindi(partA, fVoice, slotDurationSec, targetSampleRate, loudnessBoost)
            val mPcm = renderSpokenHindi(partB, mVoice, slotDurationSec, targetSampleRate, loudnessBoost)

            val delaySamples = (targetSampleRate * 0.16f).toInt()
            val outLen = maxOf(fPcm.size, mPcm.size + delaySamples)
            val mixed = FloatArray(outLen)
            for (i in fPcm.indices) mixed[i] += fPcm[i] * 0.78f
            for (i in mPcm.indices) mixed[i + delaySamples] += mPcm[i] * 0.78f
            return@withContext applyBroadcastLoudness(mixed, loudnessBoost)
        }

        val voice = matchPersonalVoice(segment, segment.role)
        renderSpokenHindi(text, voice, slotDurationSec, targetSampleRate, loudnessBoost)
    }

    private suspend fun renderSpokenHindi(
        hindiText: String,
        profile: SeytioVoiceProfile,
        slotDurationSec: Float,
        targetSampleRate: Int,
        loudnessBoost: Float
    ): FloatArray {
        val engine = tts ?: error("Hindi TTS engine not initialized.")
        val basePitch = if (profile.role.equals("female", ignoreCase = true)) 215f else 142f
        val ttsPitch = (profile.pitchHz / basePitch).coerceIn(0.68f, 1.42f)

        // Estimate speech rate so translated Hindi fits cleanly into the video segment window
        val approxNaturalSec = (hindiText.length / 13.5f).coerceAtLeast(0.6f)
        val idealRate = (approxNaturalSec / slotDurationSec.coerceAtLeast(0.5f)).coerceIn(0.95f, 1.50f)

        val rawWav = synthesizeToTempWav(engine, hindiText, profile.role, ttsPitch, idealRate)
        if (rawWav.pcm.isEmpty()) return FloatArray(0)

        // 1. Trim dead leading/trailing silence from synthesized Hindi utterance
        val trimmed = trimSilence(rawWav.pcm)

        // 2. Resample cleanly from TTS native rate (e.g. 24000 Hz) to video's sample rate (e.g. 48000 Hz)
        val resampled = resampleLinear(trimmed, rawWav.sampleRate, targetSampleRate)

        // 3. Apply personal Voice/samples/ 3-band vocal formant EQ shaping
        val shaped = applyPersonalFormantEq(
            resampled,
            targetSampleRate,
            profile.lowBandGain,
            profile.midBandGain,
            profile.highBandGain
        )

        // 4. Apply ONNX speaker conditioning (safe fallback if needed)
        val maxSpeakers = (activeManifest?.voices?.size ?: 1).coerceAtLeast(1)
        val safeId = profile.speakerId.toLong().coerceIn(0L, (maxSpeakers - 1).toLong())
        val conditioned = runOnnxConditioning(shaped, safeId)

        // 5. Broadcast loudness maximizer so Piper voice is loud, punchy, and crystal clear
        return applyBroadcastLoudness(conditioned, loudnessBoost)
    }

    private data class DecodedWav(val sampleRate: Int, val pcm: FloatArray)

    private suspend fun synthesizeToTempWav(
        engine: TextToSpeech,
        text: String,
        role: String,
        pitch: Float,
        speechRate: Float
    ): DecodedWav = ttsMutex.withLock {
        val outFile = File(context.cacheDir, "seytio_utt_${UUID.randomUUID()}.wav")
        try {
            selectBestHindiVoice(engine, role)
            engine.setPitch(pitch)
            engine.setSpeechRate(speechRate)

            val uttId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<Boolean>()
            pendingUtterances[uttId] = deferred

            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            val queued = engine.synthesizeToFile(text, params, outFile, uttId)
            if (queued != TextToSpeech.SUCCESS) {
                pendingUtterances.remove(uttId)
                return DecodedWav(22050, FloatArray(0))
            }

            val completed = withTimeout(20_000L) { deferred.await() }
            if (!completed || !outFile.exists() || outFile.length() < 64L) {
                return DecodedWav(22050, FloatArray(0))
            }
            readWavAnyHeader(outFile)
        } finally {
            outFile.delete()
        }
    }

    private fun selectBestHindiVoice(engine: TextToSpeech, role: String) {
        val voices = runCatching { engine.voices }.getOrNull() ?: return
        val hiVoices = voices.filter {
            it.locale.language.equals("hi", ignoreCase = true) && !it.isNetworkConnectionRequired
        }.ifEmpty {
            voices.filter { it.locale.language.equals("hi", ignoreCase = true) }
        }
        if (hiVoices.isEmpty()) return

        val wantMale = role.equals("male", ignoreCase = true)
        val preferred = hiVoices.firstOrNull { v ->
            val n = v.name.lowercase()
            if (wantMale) {
                n.contains("hid") || n.contains("hie") || n.contains("male") || n.contains("-m-")
            } else {
                n.contains("hia") || n.contains("hic") || n.contains("female") || n.contains("-f-")
            }
        } ?: hiVoices.first()
        runCatching { engine.voice = preferred }
    }

    /**
     * Parses RIFF WAV subchunks properly (handles any metadata/LIST header length).
     */
    private fun readWavAnyHeader(file: File): DecodedWav {
        val bytes = file.readBytes()
        if (bytes.size < 44) return DecodedWav(22050, FloatArray(0))

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var sampleRate = 22050
        var channels = 1
        var bitsPerSample = 16
        var dataOffset = 44
        var dataSize = bytes.size - 44

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4)
            val chunkSize = bb.getInt(pos + 4)
            val bodyPos = pos + 8
            if (chunkId == "fmt " && bodyPos + 16 <= bytes.size) {
                channels = bb.getShort(bodyPos + 2).toInt().coerceAtLeast(1)
                sampleRate = bb.getInt(bodyPos + 4).coerceAtLeast(8000)
                bitsPerSample = bb.getShort(bodyPos + 14).toInt().coerceAtLeast(8)
            } else if (chunkId == "data") {
                dataOffset = bodyPos
                dataSize = min(chunkSize.coerceAtLeast(0), bytes.size - bodyPos)
                break
            }
            pos = bodyPos + chunkSize + (chunkSize and 1)
        }

        if (bitsPerSample != 16 || dataSize <= 0) return DecodedWav(sampleRate, FloatArray(0))
        val totalFrames = dataSize / (2 * channels)
        val out = FloatArray(totalFrames)
        val dataBuf = ByteBuffer.wrap(bytes, dataOffset, dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalFrames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += dataBuf.short / 32768f
            }
            out[i] = sum / channels
        }
        return DecodedWav(sampleRate, out)
    }

    private fun trimSilence(pcm: FloatArray): FloatArray {
        val threshold = 0.012f
        var start = 0
        while (start < pcm.size && abs(pcm[start]) < threshold) start++
        var end = pcm.size - 1
        while (end > start && abs(pcm[end]) < threshold) end--
        val pad = min(400, start)
        val safeStart = (start - pad).coerceAtLeast(0)
        val safeEnd = (end + 400).coerceAtMost(pcm.size - 1)
        return if (safeEnd > safeStart) pcm.copyOfRange(safeStart, safeEnd + 1) else pcm
    }

    private fun resampleLinear(pcm: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (srcRate == dstRate || pcm.isEmpty()) return pcm
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = (pcm.size / ratio).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        for (i in 0 until outLen) {
            val pos = i * ratio
            val i0 = pos.toInt().coerceIn(0, pcm.size - 1)
            val i1 = min(i0 + 1, pcm.size - 1)
            val frac = (pos - i0).toFloat()
            out[i] = pcm[i0] * (1f - frac) + pcm[i1] * frac
        }
        return out
    }

    /**
     * Shapes vocal timbre using a fast 1-pole crossover 3-band EQ tuned to your
     * personal Voice/samples/ (low chest warmth, mid vowels, high presence).
     */
    private fun applyPersonalFormantEq(
        pcm: FloatArray,
        sr: Int,
        lowGain: Float,
        midGain: Float,
        highGain: Float
    ): FloatArray {
        val out = FloatArray(pcm.size)
        val alphaLow = (2.0 * PI * 420.0 / (2.0 * PI * 420.0 + sr)).toFloat()
        val alphaHigh = (2.0 * PI * 1850.0 / (2.0 * PI * 1850.0 + sr)).toFloat()
        var lpLow = 0f
        var lpHigh = 0f

        for (i in pcm.indices) {
            val x = pcm[i]
            lpLow += alphaLow * (x - lpLow)
            lpHigh += alphaHigh * (x - lpHigh)
            val lowBand = lpLow
            val midBand = lpHigh - lpLow
            val highBand = x - lpHigh
            out[i] = lowBand * lowGain + midBand * midGain + highBand * highGain
        }
        return out
    }

    private fun runOnnxConditioning(pcm: FloatArray, speakerId: Long): FloatArray {
        val session = ortSession ?: return pcm
        return runCatching {
            val pcmTensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(pcm),
                longArrayOf(1L, pcm.size.toLong())
            )
            val spkTensor = OnnxTensor.createTensor(
                ortEnv,
                LongBuffer.wrap(longArrayOf(speakerId)),
                longArrayOf(1L)
            )
            pcmTensor.use { p ->
                spkTensor.use { s ->
                    session.run(mapOf("pcm_frame" to p, "speaker_id" to s)).use { result ->
                        val out = result[0].value as Array<FloatArray>
                        out[0]
                    }
                }
            }
        }.getOrDefault(pcm)
    }

    /**
     * Broadcast Loudness Maximizer: normalizes active speech RMS to loud -10 dBFS
     * multiplied by user's loudnessBoost, with smooth soft-knee tanh limiting.
     */
    private fun applyBroadcastLoudness(pcm: FloatArray, loudnessBoost: Float): FloatArray {
        if (pcm.isEmpty()) return pcm
        var sumSq = 0.0
        var activeCount = 0
        for (s in pcm) {
            if (abs(s) > 0.015f) {
                sumSq += s * s
                activeCount++
            }
        }
        val rms = if (activeCount > 0) sqrt(sumSq / activeCount).toFloat() else 0.1f
        val targetRms = 0.30f * loudnessBoost.coerceIn(1.0f, 2.2f)
        val gain = (targetRms / rms.coerceAtLeast(0.02f)).coerceIn(1.0f, 5.5f)

        val out = FloatArray(pcm.size)
        val fadeLen = min(400, pcm.size / 4).coerceAtLeast(1)
        for (i in pcm.indices) {
            val fade = when {
                i < fadeLen -> i.toFloat() / fadeLen
                i > pcm.size - fadeLen -> (pcm.size - i).toFloat() / fadeLen
                else -> 1f
            }
            // Loud, crisp soft-knee broadcast limiter
            out[i] = (tanh((pcm[i] * gain).toDouble()) * 0.96 * fade).toFloat()
        }
        return out
    }

    override fun close() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ortSession?.close()
        ortSession = null
    }
}
