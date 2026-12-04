package com.pipers.seytio.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.math.abs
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
    val speakerLabel: String,
    val hindiText: String
)

data class AudioAnalysisResult(
    val sampleRate: Int,
    val channelCount: Int,
    val durationMs: Long,
    val femaleSegments: Int,
    val maleSegments: Int,
    val multiSpeakerSegments: Int,
    val segments: List<DetectedSegment>,
    val monoPcm: ShortArray
)

class AudioAnalyzer(private val context: Context) {

    suspend fun detectAudioAndDiarize(
        videoUri: Uri,
        onProgress: (Int, String) -> Unit
    ): AudioAnalysisResult = withContext(Dispatchers.Default) {
        onProgress(10, "Demuxing video audio track...")
        val decoded = decodeAudioToMonoPcm(videoUri)
        val sr = decoded.sampleRate
        val pcm = decoded.pcm
        val durationMs = ((pcm.size.toLong() * 1000L) / sr.coerceAtLeast(1))

        onProgress(55, "Running VAD & Male/Female/Multi-Speaker pitch detection...")
        val windowSamples = (sr * 0.45f).toInt().coerceAtLeast(1024)
        val totalWindows = pcm.size / windowSamples
        val segments = mutableListOf<DetectedSegment>()

        var activeRole: SpeakerRole? = null
        var segStartMs = 0L
        val pitchHistory = mutableListOf<Int>()

        fun flushSegment(endMs: Long) {
            val role = activeRole ?: return
            if (endMs - segStartMs < 420L) return
            val avgPitch = if (pitchHistory.isNotEmpty()) pitchHistory.average().toInt() else 150
            val label = when (role) {
                SpeakerRole.FEMALE -> "Female Speaker"
                SpeakerRole.MALE -> "Male Speaker"
                SpeakerRole.MULTI -> "Multi-Speaker Overlap"
            }
            val idx = segments.size + 1
            segments.add(
                DetectedSegment(
                    id = idx,
                    startMs = segStartMs,
                    endMs = endMs,
                    role = role,
                    avgPitchHz = avgPitch,
                    speakerLabel = label,
                    hindiText = buildDefaultHindiCue(role, idx)
                )
            )
        }

        for (w in 0 until totalWindows) {
            val offset = w * windowSamples
            val rms = computeRms(pcm, offset, windowSamples)
            val currentMs = (offset.toLong() * 1000L) / sr

            if (rms < 0.016f) {
                flushSegment(currentMs)
                activeRole = null
                pitchHistory.clear()
                continue
            }

            // Analyze 3 sub-frames to identify simultaneous multi-speaker overlap
            val third = windowSamples / 3
            val p1 = estimatePitchHz(pcm, offset, third, sr)
            val p2 = estimatePitchHz(pcm, offset + third, third, sr)
            val p3 = estimatePitchHz(pcm, offset + third * 2, third, sr)
            val valid = listOf(p1, p2, p3).filter { it in 75..340 }
            val meanPitch = if (valid.isNotEmpty()) valid.average().toInt() else 155
            val spread = if (valid.size >= 2) (valid.max() - valid.min()) else 0

            val detectedRole = when {
                spread > 72 && rms > 0.045f -> SpeakerRole.MULTI
                meanPitch >= 168 -> SpeakerRole.FEMALE
                else -> SpeakerRole.MALE
            }

            if (activeRole == null) {
                activeRole = detectedRole
                segStartMs = currentMs
                pitchHistory.add(meanPitch)
            } else if (activeRole != detectedRole || currentMs - segStartMs > 6000L) {
                flushSegment(currentMs)
                activeRole = detectedRole
                segStartMs = currentMs
                pitchHistory.clear()
                pitchHistory.add(meanPitch)
            } else {
                pitchHistory.add(meanPitch)
            }
        }
        flushSegment(durationMs)

        onProgress(100, "Detected ${segments.size} dialogue segments.")
        AudioAnalysisResult(
            sampleRate = sr,
            channelCount = 1,
            durationMs = durationMs,
            femaleSegments = segments.count { it.role == SpeakerRole.FEMALE },
            maleSegments = segments.count { it.role == SpeakerRole.MALE },
            multiSpeakerSegments = segments.count { it.role == SpeakerRole.MULTI },
            segments = segments,
            monoPcm = pcm
        )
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

    private fun estimatePitchHz(pcm: ShortArray, offset: Int, length: Int, sr: Int): Int {
        val minLag = max(1, sr / 340)
        val maxLag = min(length / 2, sr / 75)
        if (maxLag <= minLag) return 0

        var bestLag = 0
        var bestCorr = 0f
        for (lag in minLag..maxLag step 2) {
            var num = 0f
            var denA = 0f
            var denB = 0f
            val limit = min(pcm.size - lag, offset + length - lag)
            var i = offset
            while (i < limit) {
                val a = pcm[i] / 32768f
                val b = pcm[i + lag] / 32768f
                num += a * b
                denA += a * a
                denB += b * b
                i += 2
            }
            val denom = sqrt((denA * denB).toDouble()).toFloat()
            if (denom > 1e-5f) {
                val corr = num / denom
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestLag = lag
                }
            }
        }
        return if (bestCorr >= 0.34f && bestLag > 0) sr / bestLag else 0
    }

    private fun buildDefaultHindiCue(role: SpeakerRole, index: Int): String = when (role) {
        SpeakerRole.FEMALE -> "हिंदी महिला संवाद खंड $index"
        SpeakerRole.MALE -> "हिंदी पुरुष संवाद खंड $index"
        SpeakerRole.MULTI -> "मल्टी-स्पीकर हिंदी संवाद खंड $index"
    }
}
