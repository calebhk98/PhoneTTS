package com.phonetts.engines.phonon

import com.phonetts.core.engine.Voice
import com.phonetts.engines.common.PackagedSpeechProvider
import com.phonetts.engines.common.PackagedSpeechSpec
import com.phonetts.engines.common.PackagedSpeechVariant
import com.phonetts.engines.common.SpeechFilePin

class PhononEngineProvider : PackagedSpeechProvider(model)

private val model =
    PackagedSpeechSpec(
        id = "phonon",
        name = "Phonon 31M",
        sampleRate = 24_000,
        allowExplicitVoiceLocale = true,
        voices =
            listOf(
                Voice("freya", "Freya", "en-US"),
                Voice("claire", "Claire", "fr-FR"),
                Voice("lukas", "Lukas", "de-DE"),
                Voice("sofia", "Sofia", "es-ES"),
                Voice("lucas", "Lucas", "pt-BR"),
            ),
        variants =
            listOf(
                PackagedSpeechVariant(
                    name = "English INT8",
                    sizeBytes = 87_205_888,
                    headerSha256 = "c86a82653e0e31081254a3d2f84106dd27116e89b81926723e99421d4bfbb90b",
                    peakRamMebibytes = 465,
                    download =
                        SpeechFilePin(
                            repoId = "litert-community/phonon-31m-en",
                            revision = "ee374c33f0f6f8ed1d9f761e21cdb97df6accfe8",
                            filename = "phonon_int8.litertlm",
                            sha256 = "b33a9a0d65acec36762db38a2bff6d899f4aab34b196bb56d89fab5665eabebe",
                        ),
                ),
            ),
    )
