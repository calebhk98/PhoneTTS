package com.phonetts.core.model

enum class ModelProblem(val label: String) {
    UNSUPPORTED_ARCHITECTURE("Unsupported architecture"),
    UNSUPPORTED_FORMAT("Unsupported file format"),
    RUNTIME_UNAVAILABLE("Runtime unavailable"),
    MISSING_COMPANIONS("Missing companion files"),
    INCOMPATIBLE_QUANTIZATION("Incompatible quantization"),
    DOWNLOAD_INCOMPLETE("Download incomplete"),
    UNRESOLVED("Unresolved configuration"),
}

class ModelResolutionException(val problem: ModelProblem, val explanation: String) : IllegalStateException(
    explanation,
)
