package com.pipers.seytio.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

data class TranscribedUtterance(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

@Serializable
private data class VoskWord(
    val word: String = "",
    val start: Double = 0.0,
    val end: Double = 0.0
)

@Serializable
private data class VoskChunkResult(
    val result: List<VoskWord> = emptyList(),
    val text: String = ""
)

class OfflineSpeechRecognizer {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Transcribes mono PCM audio offline at ~10x real-time using Vosk,
     * returning real spoken English sentences with millisecond timestamps.
     */
    suspend fun transcribeOffline(
        modelDir: File,
        monoPcm: ShortArray,
        sourceSampleRate: Int,
        onProgress: (Int, String) -> Unit
    ): List<TranscribedUtterance> = withContext(Dispatchers.Default) {
        onProgress(15, "Resampling audio to 16 kHz for offline speech recognition...")
        val pcm16k = resampleTo16k(monoPcm, sourceSampleRate)
        if (pcm16k.isEmpty()) return@withContext emptyList()

        onProgress(25, "Loading offline Vosk speech recognizer...")
        val model = Model(modelDir.absolutePath)
        val allWords = mutableListOf<VoskWord>()

        try {
            val recognizer = Recognizer(model, 16000.0f)
            recognizer.setWords(true)
            try {
                val chunkSamples = 4096
                val byteBuf = ByteArray(chunkSamples * 2)
                var offset = 0
                val total = pcm16k.size

                while (offset < total) {
                    val count = min(chunkSamples, total - offset)
                    val bb = ByteBuffer.wrap(byteBuf, 0, count * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until count) {
                        bb.putShort(pcm16k[offset + i])
                    }
                    if (recognizer.acceptWaveForm(byteBuf, count * 2)) {
                        parseWordsInto(recognizer.result, allWords)
                    }
                    offset += count
                    val pct = 28 + ((offset.toLong() * 58L) / total.coerceAtLeast(1)).toInt()
                    onProgress(pct, "Transcribing real video speech offline...")
                }
                parseWordsInto(recognizer.finalResult, allWords)
            } finally {
                recognizer.close()
            }
        } finally {
            model.close()
        }

        onProgress(92, "Grouping ${allWords.size} recognized words into timed sentences...")
        groupWordsIntoUtterances(allWords)
    }

    private fun parseWordsInto(jsonStr: String, target: MutableList<VoskWord>) {
        if (jsonStr.isBlank()) return
        runCatching {
            val parsed = json.decodeFromString<VoskChunkResult>(jsonStr)
            target.addAll(parsed.result.filter { it.word.isNotBlank() })
        }
    }

    private fun groupWordsIntoUtterances(words: List<VoskWord>): List<TranscribedUtterance> {
        if (words.isEmpty()) return emptyList()
        val utterances = mutableListOf<TranscribedUtterance>()
        val bucket = mutableListOf<VoskWord>()

        fun flush() {
            if (bucket.isEmpty()) return
            val startMs = (bucket.first().start * 1000.0).toLong().coerceAtLeast(0L)
            val endMs = (bucket.last().end * 1000.0).toLong().coerceAtLeast(startMs + 350L)
            val sentence = bucket.joinToString(" ") { it.word }.trim()
            if (sentence.isNotBlank()) {
                utterances.add(TranscribedUtterance(startMs, endMs, sentence))
            }
            bucket.clear()
        }

        for (w in words) {
            if (bucket.isNotEmpty()) {
                val gapSec = w.start - bucket.last().end
                val durSec = w.end - bucket.first().start
                if (gapSec >= 0.45 || bucket.size >= 14 || durSec >= 5.5) {
                    flush()
                }
            }
            bucket.add(w)
        }
        flush()
        return utterances
    }

    private fun resampleTo16k(pcm: ShortArray, srcRate: Int): ShortArray {
        if (srcRate == 16000 || pcm.isEmpty()) return pcm
        val ratio = srcRate.toDouble() / 16000.0
        val outLen = (pcm.size / ratio).toInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, pcm.size - 1)
            val idx1 = min(idx0 + 1, pcm.size - 1)
            val frac = srcPos - idx0
            val sample = pcm[idx0] * (1.0 - frac) + pcm[idx1] * frac
            out[i] = sample.toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
}
