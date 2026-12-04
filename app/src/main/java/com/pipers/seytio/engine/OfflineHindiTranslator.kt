package com.pipers.seytio.engine

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

class OfflineHindiTranslator {

    /**
     * Detects the source language of transcribed video speech and translates
     * every real sentence into natural Hindi (Devanagari) completely offline
     * using ML Kit on-device neural translation models.
     */
    suspend fun translateAllToHindi(
        sentences: List<String>,
        onProgress: (Int, String) -> Unit
    ): Pair<String, List<String>> = withContext(Dispatchers.IO) {
        if (sentences.isEmpty()) return@withContext ("en" to emptyList())

        val sampleText = sentences.take(6).joinToString(". ")
        val detectedLang = runCatching {
            val langId = LanguageIdentification.getClient()
            val code = langId.identifyLanguage(sampleText).await()
            langId.close()
            if (code == "und") TranslateLanguage.ENGLISH else (TranslateLanguage.fromLanguageTag(code) ?: TranslateLanguage.ENGLISH)
        }.getOrDefault(TranslateLanguage.ENGLISH)

        if (detectedLang == TranslateLanguage.HINDI) {
            onProgress(100, "Source audio is already Hindi.")
            return@withContext ("hi" to sentences)
        }

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(detectedLang)
            .setTargetLanguage(TranslateLanguage.HINDI)
            .build()
        val translator = Translation.getClient(options)

        try {
            onProgress(15, "Preparing offline $detectedLang -> Hindi neural translator...")
            val conditions = DownloadConditions.Builder().build()
            translator.downloadModelIfNeeded(conditions).await()

            val translated = ArrayList<String>(sentences.size)
            sentences.forEachIndexed { idx, line ->
                val hiLine = runCatching {
                    translator.translate(line).await()
                }.getOrDefault(line)
                translated.add(hiLine)
                val pct = 20 + (((idx + 1) * 80) / sentences.size.coerceAtLeast(1))
                onProgress(pct, "Translating line ${idx + 1}/${sentences.size} into Hindi...")
            }
            detectedLang to translated
        } finally {
            translator.close()
        }
    }
}
