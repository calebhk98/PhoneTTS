package com.phonetts.engines.kokoromediapipe

import com.phonetts.core.engine.Voice
import com.phonetts.core.runtime.SpeechDelegate
import com.phonetts.engines.common.PackagedSpeechProvider
import com.phonetts.engines.common.PackagedSpeechSpec
import com.phonetts.engines.common.PackagedSpeechVariant
import com.phonetts.engines.common.SpeechFilePin

class KokoroMediaPipeEngineProvider : PackagedSpeechProvider(model)

private val model =
    PackagedSpeechSpec(
        id = "kokoromediapipe",
        name = "Kokoro 82M",
        sampleRate = 24_000,
        allowExplicitVoiceLocale = true,
        voices = kokoroVoices(),
        variants =
            listOf(
                PackagedSpeechVariant(
                    name = "LiteRT-LM INT8 CPU",
                    sizeBytes = 294_783_298,
                    headerSha256 = "c15a30554294772464ddcece2f14e6dc21269180734877c36ed2fe37d0b29f76",
                    peakRamMebibytes = 1_010,
                    download =
                        SpeechFilePin(
                            repoId = "litert-community/Kokoro-82M",
                            revision = "bdb0c6b9f81ad6622711236de0d1f1188b296fca",
                            filename = "kokoro_int8_fp16.litertlm",
                            sha256 = "e7b931ee5d4b7104012a838c9eee240d19ea69cb3ca269041a3274f83dbb7fa1",
                        ),
                ),
                PackagedSpeechVariant(
                    name = "LiteRT-LM INT8 GPU",
                    sizeBytes = 294_750_530,
                    headerSha256 = "98aa51eb29136ba865359efe8b1cd5d8f8cd7db76a3d04fd3be5dc7ba87d6cec",
                    delegates = listOf(SpeechDelegate.GPU),
                    download =
                        SpeechFilePin(
                            repoId = "litert-community/Kokoro-82M",
                            revision = "bdb0c6b9f81ad6622711236de0d1f1188b296fca",
                            filename = "kokoro_int8_gpu_fp16.litertlm",
                            sha256 = "1ef178b127ec48c737daf17eabb4cea5f6b3ffbc510aced270fe5c267bbeac52",
                        ),
                ),
            ),
    )

private fun kokoroVoices(): List<Voice> =
    listOf(
        "en-US" to listOf("af_heart", "af_alloy", "af_aoede", "af_bella", "af_jessica", "af_kore"),
        "en-US" to listOf("af_nicole", "af_nova", "af_river", "af_sarah", "af_sky", "am_adam"),
        "en-US" to listOf("am_echo", "am_eric", "am_fenrir", "am_liam", "am_michael", "am_onyx"),
        "en-US" to listOf("am_puck", "am_santa"),
        "en-GB" to listOf("bf_alice", "bf_emma", "bf_isabella", "bf_lily", "bm_daniel", "bm_fable"),
        "en-GB" to listOf("bm_george", "bm_lewis"),
        "es" to listOf("ef_dora", "em_alex", "em_santa"),
        "fr" to listOf("ff_siwis"),
        "hi" to listOf("hf_alpha", "hf_beta", "hm_omega", "hm_psi"),
        "it" to listOf("if_sara", "im_nicola"),
        "ja" to listOf("jf_alpha", "jf_gongitsune", "jf_nezumi", "jf_tebukuro", "jm_kumo"),
        "pt-BR" to listOf("pf_dora", "pm_alex", "pm_santa"),
        "zh-CN" to listOf("zf_xiaobei", "zf_xiaoni", "zf_xiaoxiao", "zf_xiaoyi", "zm_yunjian", "zm_yunxi"),
        "zh-CN" to listOf("zm_yunxia", "zm_yunyang"),
    ).flatMap { (locale, ids) -> ids.map { Voice(it, it, locale) } }
