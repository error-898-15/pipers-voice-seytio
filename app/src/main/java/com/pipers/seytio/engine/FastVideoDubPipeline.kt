package com.pipers.seytio.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import com.pipers.seytio.data.SeytioVoiceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.tanh

data class DubExportResult(
    val outputFile: File,
    val elapsedMs: Long,
    val segmentCount: Int
)

class FastVideoDubPipeline(
    private val context: Context,
    private val voiceManager: SeytioVoiceManager
) {

    /**
     * Ultra-fast Offline Hindi Video Dubbing Pipeline:
     * 1. Synthesizes every REAL translated Hindi sentence matched to your personal Voice/samples/
     *    pitch & 3-band vocal formant profile.
     * 2. Strongly suppresses the original English speech (4% during dialogue, 14% in pauses)
     *    so zero English bleeds over your loud Hindi dub.
     * 3. Encodes crisp 160 kbps AAC Hindi audio and stream-copies the original video track
     *    via MediaMuxer (zero video re-encoding, preserves portrait orientation).
     */
    suspend fun dubVideoToHindi(
        sourceVideoUri: Uri,
        analysis: AudioAnalysisResult,
        outputTitle: String,
        loudnessBoost: Float = 1.55f,
        onProgress: (Int, String) -> Unit
    ): DubExportResult = withContext(Dispatchers.Default) {
        val startedAt = System.currentTimeMillis()
        val engine = SeytioPiperEngine(context, voiceManager)

        engine.use { piper ->
            onProgress(6, "Initializing Pipers Voice Seytio Hindi engine...")
            piper.initializeOffline()

            val sr = analysis.sampleRate
            val origPcm = analysis.monoPcm
            // Keep quiet ambient bed (14%) in pauses and suppress speech windows to 4%
            val duckMask = FloatArray(origPcm.size) { 0.14f }
            val hindiTrack = FloatArray(origPcm.size)

            val totalSegs = analysis.segments.size.coerceAtLeast(1)
            val rampSamples = (sr * 0.05f).toInt().coerceAtLeast(1)
            var lastHindiEnd = 0

            analysis.segments.forEachIndexed { idx, seg ->
                val pct = 12 + (((idx + 1) * 58) / totalSegs)
                onProgress(pct, "Dubbing Hindi (${idx + 1}/$totalSegs): ${seg.hindiText.take(36)}")

                val dubbedPcm = piper.synthesizeHindiSegment(seg, sr, loudnessBoost)
                val rawStart = ((seg.startMs * sr) / 1000L).toInt().coerceIn(0, origPcm.size)
                val placedStart = if (rawStart < lastHindiEnd && (lastHindiEnd - rawStart) < (sr * 0.45f).toInt()) {
                    lastHindiEnd
                } else {
                    rawStart
                }.coerceIn(0, origPcm.size)
                val writeLimit = min(dubbedPcm.size, origPcm.size - placedStart)
                val endIdx = min(origPcm.size, maxOf(((seg.endMs * sr) / 1000L).toInt(), placedStart + writeLimit))

                // Duck original English voice to 4% across the full spoken window
                val duckStart = (min(rawStart, placedStart) - rampSamples).coerceAtLeast(0)
                val duckEnd = (endIdx + rampSamples).coerceAtMost(origPcm.size)
                for (p in duckStart until duckEnd) {
                    duckMask[p] = 0.04f
                }

                // Place loud Hindi speech into master Hindi track
                for (i in 0 until writeLimit) {
                    hindiTrack[placedStart + i] += dubbedPcm[i]
                }
                lastHindiEnd = placedStart + writeLimit
            }

            onProgress(74, "Mastering loud Hindi dialogue over suppressed original audio...")
            val pcmOut = ShortArray(origPcm.size)
            for (i in origPcm.indices) {
                val bg = (origPcm[i] / 32768f) * duckMask[i]
                val fg = hindiTrack[i] * 1.15f
                val mastered = tanh((bg + fg).toDouble()).toFloat().coerceIn(-1f, 1f)
                pcmOut[i] = (mastered * 32767f).toInt().toShort()
            }

            val moviesDir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
                "PipersVoiceSeytio"
            ).apply { mkdirs() }
            val safeName = outputTitle.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val outFile = File(moviesDir, "${safeName}_Hindi_Seytio_${System.currentTimeMillis() % 10000}.mp4")

            onProgress(82, "Fast stream-copy remuxing Hindi audio onto video...")
            remuxVideoWithNewHindiAudio(sourceVideoUri, pcmOut, sr, outFile)

            val elapsed = System.currentTimeMillis() - startedAt
            onProgress(100, "Hindi dub ready in ${elapsed / 1000}s! Playing dubbed video.")
            DubExportResult(
                outputFile = outFile,
                elapsedMs = elapsed,
                segmentCount = analysis.segments.size
            )
        }
    }

    private fun remuxVideoWithNewHindiAudio(
        sourceUri: Uri,
        monoPcm: ShortArray,
        sampleRate: Int,
        outputFile: File
    ) {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, sourceUri, null)

        var videoTrackIndex = -1
        var videoFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) {
                videoTrackIndex = i
                videoFormat = format
                break
            }
        }
        require(videoTrackIndex >= 0 && videoFormat != null) { "Source has no video track." }

        val aacFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
            runCatching { muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION)) }
        }
        var muxVideoTrack = -1
        var muxAudioTrack = -1
        var muxerStarted = false

        val encodedAudioFrames = mutableListOf<Pair<ByteArray, MediaCodec.BufferInfo>>()
        var actualOutputAudioFormat: MediaFormat? = null
        var lastAudioPtsUs = -1L

        try {
            val info = MediaCodec.BufferInfo()
            var sampleOffset = 0
            var inputDone = false
            var outputDone = false
            val chunkSamples = 1024

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = encoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = encoder.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        if (sampleOffset >= monoPcm.size) {
                            encoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val maxSamplesForBuf = (inBuf.capacity() / 2).coerceAtLeast(1)
                            val count = min(min(chunkSamples, maxSamplesForBuf), monoPcm.size - sampleOffset)
                            val byteBuf = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until count) byteBuf.putShort(monoPcm[sampleOffset + i])
                            inBuf.put(byteBuf.array())
                            val ptsUs = (sampleOffset.toLong() * 1_000_000L) / sampleRate
                            encoder.queueInputBuffer(inIdx, 0, count * 2, ptsUs, 0)
                            sampleOffset += count
                        }
                    }
                }

                val outIdx = encoder.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        actualOutputAudioFormat = encoder.outputFormat
                    }
                    outIdx >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(outIdx)!!
                        if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val data = ByteArray(info.size)
                            outBuf.get(data)
                            val safePtsUs = if (info.presentationTimeUs <= lastAudioPtsUs) {
                                lastAudioPtsUs + 1L
                            } else {
                                info.presentationTimeUs
                            }
                            lastAudioPtsUs = safePtsUs
                            val copyInfo = MediaCodec.BufferInfo().apply {
                                set(0, info.size, safePtsUs, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                            }
                            encodedAudioFrames.add(data to copyInfo)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            muxVideoTrack = muxer.addTrack(videoFormat)
            muxAudioTrack = muxer.addTrack(actualOutputAudioFormat ?: aacFormat)
            muxer.start()
            muxerStarted = true

            extractor.selectTrack(videoTrackIndex)
            val copyBuf = ByteBuffer.allocate(1024 * 1024)
            val vInfo = MediaCodec.BufferInfo()
            while (true) {
                val readSize = extractor.readSampleData(copyBuf, 0)
                if (readSize < 0) break
                vInfo.offset = 0
                vInfo.size = readSize
                vInfo.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                vInfo.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(muxVideoTrack, copyBuf, vInfo)
                extractor.advance()
            }

            for ((frameBytes, aInfo) in encodedAudioFrames) {
                muxer.writeSampleData(muxAudioTrack, ByteBuffer.wrap(frameBytes), aInfo)
            }
        } finally {
            encoder.stop()
            encoder.release()
            extractor.release()
            if (muxerStarted) {
                muxer.stop()
            }
            muxer.release()
        }
    }
}
