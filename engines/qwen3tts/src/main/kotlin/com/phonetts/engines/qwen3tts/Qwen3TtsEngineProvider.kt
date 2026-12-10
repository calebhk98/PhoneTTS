package com.phonetts.engines.qwen3tts

import com.phonetts.core.engine.Voice
import com.phonetts.core.model.ModelParameter
import com.phonetts.core.runtime.SpeechDelegate
import com.phonetts.engines.common.PackagedSpeechProvider
import com.phonetts.engines.common.PackagedSpeechSpec
import com.phonetts.engines.common.PackagedSpeechVariant
import com.phonetts.engines.common.SpeechFilePin

class Qwen3TtsEngineProvider : PackagedSpeechProvider(model)

private val model =
    PackagedSpeechSpec(
        id = "qwen3tts",
        name = "Qwen3-TTS 0.6B",
        sampleRate = 24_000,
        voices = listOf(Voice("demo_speaker", "Demo speaker", "en-US")),
        variants =
            listOf(
                PackagedSpeechVariant(
                    name = "LiteRT-LM INT8",
                    sizeBytes = 2_444_070_912,
                    headerSha256 = "b7f5c59a747ab20e133b81d5e91d5a2b39579fa9b247a256d28b2598e55ab163",
                    delegates = listOf(SpeechDelegate.CPU, SpeechDelegate.GPU),
                    peakRamMebibytes = 1_990,
                    download =
                        SpeechFilePin(
                            repoId = "litert-community/Qwen3-TTS-12Hz-0.6B-Base",
                            revision = "3993383816e7108c6c57cf9329e6446e55fd3bde",
                            filename = "qwen3_tts_int8_v2.litertlm",
                            sha256 = "467b160502ad945e7abe2b4ce012c393b143d0ee5bdc20f115d80b95e39ebca7",
                        ),
                ),
                PackagedSpeechVariant(
                    name = "LiteRT-LM INT4",
                    sizeBytes = 2_237_911_040,
                    headerSha256 = "df520415b89d222ac25bcd3e7ecb557ff0a621687da4110b18a7caf96643b3ff",
                    delegates = listOf(SpeechDelegate.CPU, SpeechDelegate.GPU),
                    peakRamMebibytes = 1_745,
                    download =
                        SpeechFilePin(
                            repoId = "litert-community/Qwen3-TTS-12Hz-0.6B-Base",
                            revision = "3993383816e7108c6c57cf9329e6446e55fd3bde",
                            filename = "qwen3_tts_int4_v2.litertlm",
                            sha256 = "516a09d05911b2a1681e810b24b120a894099f288ddf6db307a8be6be315e49f",
                        ),
                ),
            ),
        language =
            ModelParameter(
                id = "language",
                displayName = "Language",
                kind = ModelParameter.Kind.CHOICE,
                choices = listOf("en", "zh", "ja", "ko", "es", "fr", "de", "it", "pt", "ru"),
                default = 0f,
            ),
    )
