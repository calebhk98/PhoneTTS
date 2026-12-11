package com.phonetts.engines.pockettts

import com.phonetts.core.engine.Voice
import com.phonetts.engines.common.PackagedSpeechProvider
import com.phonetts.engines.common.PackagedSpeechSpec
import com.phonetts.engines.common.PackagedSpeechVariant
import com.phonetts.engines.common.SpeechFilePin

class PocketTtsEngineProvider : PackagedSpeechProvider(model)

private val model =
    PackagedSpeechSpec(
        id = "pockettts",
        name = "Pocket TTS",
        sampleRate = 24_000,
        allowExplicitVoiceLocale = true,
        voices =
            listOf("alba", "marius", "javert", "jean", "fantine", "cosette", "eponine", "azelma")
                .map { Voice(it, it, "en-US") },
        variants =
            listOf(
                PackagedSpeechVariant(
                    name = "English INT8",
                    sizeBytes = 162_766_856,
                    headerSha256 = "1d6b6841f6ca3a9ca174d4b8d33ed6395cc2f55f69b8fd25485aa9cd53bb312f",
                    peakRamMebibytes = 730,
                    download =
                        SpeechFilePin(
                            repoId = "litert-community/pocket-tts",
                            revision = "00c866f2397788f514ab6bbcb931be22afc3b58f",
                            filename = "pocket_tts_en_int8.litertlm",
                            sha256 = "465e0083cd61188772aed76160b07af0dcf59057497d7659f43f3f2b13a174a1",
                        ),
                ),
            ),
    )
