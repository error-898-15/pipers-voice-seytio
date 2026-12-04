package com.pipers.seytio.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.pipers.seytio.data.SeytioVoiceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class SpeakerRole { FEMALE, MALE, MULTI }

data class DetectedSegment(
    val id: Int,
    val startMs: Long,
    val endMs: Long,
    val role: SpeakerRole,
    val avgPitchHz: Int,
    val brightnessHz: Int,
    val speakerLabel: String,
    val sourceText: String,
    val hindiText: String
)

data class AudioAnalysisResult(
    val sampleRate: Int,
    val channelCount: Int,
    val durationMs: Long,
    val detectedSourceLang: String,
    val femaleSegments: Int,
    val maleSegments: Int,
    val multiSpeakerSegments: Int,
    val segments: List<DetectedSegment>,
    val monoPcm: ShortArray
)

class AudioAnalyzer(
    private val context: Context,
    private val voiceManager: SeytioVoiceManager
) {

    suspend fun detectAudioAndDiarize(
        videoUri: Uri,
        onProgress: (Int, String) -> Unit
    ): AudioAnalysisResult = withContext(Dispatchers.Default) {
        onProgress(5, "Demuxing video audio track...")
        val decoded = decodeAudioToMonoPcm(videoUri)
        val sr = decoded.sampleRate
        val pcm = decoded.pcm
        val durationMs = ((pcm.size.toLong() * 1000L) / sr.coerceAtLeast(1))

        // 1. Ensure offline speech recognition engine is present
        val asrDir = voiceManager.ensureOfflineAsrModel { p, msg ->
            onProgress(8 + ((p * 20) / 100), msg)
        }

        // 2. Transcribe real spoken dialogue offline with timestamps
        val recognizer = OfflineSpeechRecognizer()
        val utterances = recognizer.transcribeOffline(asrDir, pcm, sr) { p, msg ->
            onProgress(28 + ((p * 34) / 100), msg)
        }

        if (utterances.isEmpty()) {
            error("No clear spoken dialogue detected in this video.")
        }

        // 3. Translate real transcribed sentences into natural Hindi offline
        val translator = OfflineHindiTranslator()
        val (sourceLang, hindiLines) = translator.translateAllToHindi(utterances.map { it.text }) { p, msg ->
            onProgress(62 + ((p * 24) / 100), msg)
        }

        // 4. Accurately classify Female / Male / Multi-Speaker using YIN pitch estimator
        onProgress(88, "Measuring speaker pitch & gender with YIN harmonic filter...")
        val segments = mutableListOf<DetectedSegment>()
        utterances.forEachIndexed { idx, utt ->
            val startSample = ((utt.startMs * sr) / 1000L).toInt().coerceIn(0, pcm.size)
            val endSample = ((utt.endMs * sr) / 1000L).toInt().coerceIn(startSample, pcm.size)
            val (pitchHz, brightnessHz, isMulti) = measureUtteranceVoice(pcm, startSample, endSample, sr)

            val role = when {
                isMulti -> SpeakerRole.MULTI
                pitchHz >= 176 -> SpeakerRole.FEMALE
                else -> SpeakerRole.MALE
            }
            val label = when (role) {
                SpeakerRole.FEMALE -> if (pitchHz >= 245) "Young Female" else "Female Speaker"
                SpeakerRole.MALE -> if (pitchHz < 136) "Deep Male" else "Male Speaker"
                SpeakerRole.MULTI -> "Multi-Speaker Overlap"
            }

            segments.add(
                DetectedSegment(
                    id = idx + 1,
                    startMs = utt.startMs,
                    endMs = utt.endMs,
                    role = role,
                    avgPitchHz = pitchHz,
                    brightnessHz = brightnessHz,
                    speakerLabel = label,
                    sourceText = utt.text,
                    hindiText = hindiLines.getOrElse(idx) { utt.text }
                )
            )
        }

        onProgress(100, "Transcribed & translated ${segments.size} real sentences to Hindi.")
        AudioAnalysisResult(
            sampleRate = sr,
            channelCount = 1,
            durationMs = durationMs,
            detectedSourceLang = sourceLang,
            femaleSegments = segments.count { it.role == SpeakerRole.FEMALE },
            maleSegments = segments.count { it.role == SpeakerRole.MALE },
            multiSpeakerSegments = segments.count { it.role == SpeakerRole.MULTI },
            segments = segments,
            monoPcm = pcm
        )
    }

    /**
     * Measures speaker pitch across voiced frames inside an utterance using
     * YIN CMNDF (eliminates harmonic octave-doubling false Female errors on male voices).
     */
    private fun measureUtteranceVoice(
        pcm: ShortArray,
        startIdx: Int,
        endIdx: Int,
        sr: Int
    ): Triple<Int, Int, Boolean> {
        val frameLen = (sr * 0.04f).toInt().coerceIn(512, 2048)
        val hop = frameLen
        val pitches = mutableListOf<Int>()
        val brightnesses = mutableListOf<Int>()

        var pos = startIdx
        while (pos + frameLen <= endIdx) {
            val rms = computeRms(pcm, pos, frameLen)
            if (rms >= 0.024f) {
                val f0 = estimateYinPitchHz(pcm, pos, frameLen, sr)
                if (f0 in 75..320) {
                    pitches.add(f0)
                    brightnesses.add(estimateZeroCrossingHz(pcm, pos, frameLen, sr))
                }
            }
            pos += hop
        }

        if (pitches.isEmpty()) return Triple(142, 1800, false)
        val sorted = pitches.sorted()
        val medianPitch = sorted[sorted.size / 2]
        val p20 = sorted[(sorted.size * 2) / 10]
        val p80 = sorted[(sorted.size * 8) / 10]
        val hasDualSpeakerRange = sorted.size >= 8 && p20 < 148 && p80 > 205
        val medianBright = if (brightnesses.isNotEmpty()) brightnesses.sorted()[brightnesses.size / 2] else 1800

        return Triple(medianPitch, medianBright, hasDualSpeakerRange)
    }

    /**
     * YIN pitch detection (Cumulative Mean Normalized Difference Function).
     * Picks the FIRST lag dip below threshold so a 130 Hz male voice is NOT
     * misclassified as its 260 Hz second harmonic.
     */
    private fun estimateYinPitchHz(pcm: ShortArray, offset: Int, length: Int, sr: Int): Int {
        val minLag = max(2, sr / 320)
        val maxLag = min(length / 2, sr / 75)
        if (maxLag <= minLag) return 0

        val diff = FloatArray(maxLag + 1)
        val cmndf = FloatArray(maxLag + 1)
        cmndf[0] = 1f

        var runningSum = 0f
        for (tau in 1..maxLag) {
            var sum = 0f
            val limit = min(pcm.size - tau, offset + length - tau)
            var i = offset
            while (i < limit) {
                val delta = (pcm[i] - pcm[i + tau]) / 32768f
                sum += delta * delta
                i += 2
            }
            diff[tau] = sum
            runningSum += sum
            cmndf[tau] = if (runningSum > 1e-6f) (diff[tau] * tau) / runningSum else 1f
        }

        val threshold = 0.18f
        var bestTau = -1
        for (tau in minLag until maxLag) {
            if (cmndf[tau] < threshold) {
                var t = tau
                while (t + 1 < maxLag && cmndf[t + 1] < cmndf[t]) {
                    t++
                }
                bestTau = t
                break
            }
        }

        if (bestTau <= 0) {
            var minVal = Float.MAX_VALUE
            for (tau in minLag until maxLag) {
                if (cmndf[tau] < minVal) {
                    minVal = cmndf[tau]
                    bestTau = tau
                }
            }
            if (minVal > 0.35f) return 0
        }

        return if (bestTau > 0) sr / bestTau else 0
    }

    private fun estimateZeroCrossingHz(pcm: ShortArray, offset: Int, length: Int, sr: Int): Int {
        var crossings = 0
        val end = min(pcm.size, offset + length)
        for (i in offset + 1 until end) {
            if ((pcm[i - 1] >= 0 && pcm[i] < 0) || (pcm[i - 1] < 0 && pcm[i] >= 0)) {
                crossings++
            }
        }
        return ((crossings.toLong() * sr) / (2L * length.coerceAtLeast(1))).toInt()
    }

    private data class DecodedPcm(val sampleRate: Int, val pcm: ShortArray)

    private fun decodeAudioToMonoPcm(uri: Uri): DecodedPcm {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var audioTrack = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                audioTrack = i
                format = f
                break
            }
        }
        require(audioTrack >= 0 && format != null) { "No audio track found in selected video." }

        extractor.selectTrack(audioTrack)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val outChunks = mutableListOf<ShortArray>()
        var totalSamples = 0
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)!!
                    outBuf.position(info.offset)
                    outBuf.limit(info.offset + info.size)
                    val shortBuf = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val frameCount = shortBuf.remaining() / channels
                    if (frameCount > 0) {
                        val mono = ShortArray(frameCount)
                        for (i in 0 until frameCount) {
                            var sum = 0
                            for (c in 0 until channels) sum += shortBuf.get().toInt()
                            mono[i] = (sum / channels).toShort()
                        }
                        outChunks.add(mono)
                        totalSamples += frameCount
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }

        val merged = ShortArray(totalSamples)
        var pos = 0
        for (chunk in outChunks) {
            chunk.copyInto(merged, pos)
            pos += chunk.size
        }
        return DecodedPcm(sampleRate, merged)
    }

    private fun computeRms(pcm: ShortArray, offset: Int, length: Int): Float {
        var sumSq = 0.0
        val end = min(pcm.size, offset + length)
        var count = 0
        var i = offset
        while (i < end) {
            val s = pcm[i] / 32768.0
            sumSq += s * s
            count++
            i += 2
        }
        return if (count > 0) sqrt(sumSq / count).toFloat() else 0f
    }
}
