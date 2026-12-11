package com.phonetts.core.download.hf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HfDownloadPlanTest {
    private val tree =
        listOf(
            HfTreeEntry(type = "directory", path = "onnx"),
            HfTreeEntry(type = "file", path = "config.json", size = 1200),
            HfTreeEntry(type = "file", path = "onnx/model.onnx", size = 8_400_000),
        )

    @Test
    fun buildsDownloadItemsForFilesOnlyWithResolveUrls() {
        val items = HfDownloadPlan.forFiles("hexgrad/Kokoro-82M", tree)

        assertEquals(2, items.size, "directories must be excluded")
        val config = items.first { it.relativePath == "config.json" }
        assertEquals("https://huggingface.co/hexgrad/Kokoro-82M/resolve/main/config.json", config.url)
        assertEquals(1200L, config.sizeBytes)
        assertTrue(items.any { it.url.endsWith("/resolve/main/onnx/model.onnx") })
    }

    @Test
    fun rejectsATraversalPathInTheRepoFileList() {
        val hostile = listOf(HfTreeEntry(type = "file", path = "../../evil.bin", size = 10))
        assertFailsWith<IllegalArgumentException> { HfDownloadPlan.forFiles("owner/repo", hostile) }
    }

    @Test
    fun excludesVcsAndRepoMetadataFilesButKeepsRealModelFiles() {
        val repo =
            listOf(
                HfTreeEntry(type = "file", path = ".gitattributes", size = 500),
                HfTreeEntry(type = "file", path = ".gitignore", size = 20),
                HfTreeEntry(type = "file", path = "subdir/.gitattributes", size = 500),
                HfTreeEntry(type = "file", path = "README.md", size = 2000),
                HfTreeEntry(type = "file", path = "config.json", size = 1200),
                HfTreeEntry(type = "file", path = "model.safetensors", size = 900_000_000),
                HfTreeEntry(type = "file", path = "pytorch_model.bin", size = 900_000_000),
                HfTreeEntry(type = "file", path = "weights.pt", size = 500_000),
                HfTreeEntry(type = "file", path = "model.gguf", size = 500_000),
            )

        val items = HfDownloadPlan.forFiles("sesame/csm-1b", repo)

        val paths = items.map { it.relativePath }.toSet()
        assertTrue(".gitattributes" !in paths, "root .gitattributes must be excluded")
        assertTrue(".gitignore" !in paths, ".gitignore must be excluded")
        assertTrue("subdir/.gitattributes" !in paths, "nested .gitattributes must be excluded")
        assertTrue("README.md" !in paths, "README docs are not a runnable payload and must be excluded")
        assertEquals(5, items.size, "only the 5 real model/config files should remain")
        assertTrue("model.safetensors" in paths, "safetensors weights must be kept for future engine support")
        assertTrue("pytorch_model.bin" in paths, "pytorch .bin weights must be kept")
        assertTrue("weights.pt" in paths, ".pt weights must be kept")
        assertTrue("model.gguf" in paths, ".gguf weights must be kept")
        assertTrue("config.json" in paths, "config.json must be kept")
    }

    @Test
    fun dropsDocsSourceAndMediaButKeepsRequiredCompanionFiles() {
        val repo =
            listOf(
                // non-payload: docs, source (at depth), media, training/CI bookkeeping
                HfTreeEntry(type = "file", path = "README.md", size = 2000),
                HfTreeEntry(type = "file", path = "matcha/utils/audio.py", size = 3000),
                HfTreeEntry(type = "file", path = "demo.ipynb", size = 4000),
                HfTreeEntry(type = "file", path = "assets/banner.png", size = 50_000),
                HfTreeEntry(type = "file", path = "LICENSE", size = 1000),
                HfTreeEntry(type = "file", path = "requirements.txt", size = 100),
                HfTreeEntry(type = "file", path = "training_args.bin", size = 2000),
                HfTreeEntry(type = "file", path = "events.out.tfevents.123", size = 9000),
                HfTreeEntry(type = "file", path = ".github/workflows/ci.yml", size = 800),
                // required companion/payload files that share ambiguous extensions - must be kept
                HfTreeEntry(type = "file", path = "config.json", size = 1200),
                HfTreeEntry(type = "file", path = "tokens.txt", size = 1200),
                HfTreeEntry(type = "file", path = "vocab.txt", size = 1200),
                HfTreeEntry(type = "file", path = "hparams.yaml", size = 1200),
                HfTreeEntry(type = "file", path = "voices/af.bin", size = 500_000),
                HfTreeEntry(type = "file", path = "alice.reference.wav", size = 300_000),
                HfTreeEntry(type = "file", path = "alice.reference.txt", size = 100),
                HfTreeEntry(type = "file", path = "model.onnx", size = 8_400_000),
            )

        val paths = HfDownloadPlan.forFiles("owner/repo", repo).map { it.relativePath }.toSet()

        // dropped
        listOf(
            "README.md", "matcha/utils/audio.py", "demo.ipynb", "assets/banner.png",
            "LICENSE", "requirements.txt", "training_args.bin", "events.out.tfevents.123",
            ".github/workflows/ci.yml",
        ).forEach { assertTrue(it !in paths, "$it must be dropped as non-payload") }

        // kept
        listOf(
            "config.json",
            "tokens.txt",
            "vocab.txt",
            "hparams.yaml",
            "voices/af.bin",
            "alice.reference.wav",
            "alice.reference.txt",
            "model.onnx",
        ).forEach { assertTrue(it in paths, "$it is a required payload/companion file and must be kept") }
    }

    @Test
    fun excludesExecutableArtifactsFromModelDownloads() {
        val paths = listOf("tools/Helper.APK", "model.dex", "helper.jar", "lib/native.so.1", "install.sh", "model.onnx")
        val files = paths.map { HfTreeEntry(type = "file", path = it) }

        assertEquals(listOf("model.onnx"), HfDownloadPlan.forFiles("owner/repo", files).map { it.relativePath })
    }

    @Test
    fun classifiesWeightFilesAsEssentialAndEverythingElseAsNot() {
        // Issue #102: a per-item download failure is only fatal for an actual weight file - a
        // config/tokenizer/voice-sample failure must be recoverable (see HfDownloader).
        listOf(
            "model.onnx", "pytorch_model.bin", "model.safetensors", "weights.pt", "weights.pth",
            "model.gguf", "model.pte", "model.mlx", "model.tflite", "model.nemo", "voices.npz",
            "model.ckpt", "model.ort", "nested/dir/model.onnx",
        ).forEach { assertTrue(HfDownloadPlan.isEssentialPayload(it), "$it is a model-weight file, must be essential") }

        listOf(
            "config.json",
            "tokenizer.json",
            "vocab.txt",
            "hparams.yaml",
            "alice.reference.wav",
            "alice.reference.txt",
            "kitten_config.json",
        ).forEach { name ->
            assertTrue(
                !HfDownloadPlan.isEssentialPayload(name),
                "$name is a companion file, must not be essential",
            )
        }
    }
}
