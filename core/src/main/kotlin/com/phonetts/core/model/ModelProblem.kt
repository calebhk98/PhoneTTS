package com.phonetts.core.model

enum class ModelProblem(val label: String) {
    UNSUPPORTED_ARCHITECTURE("Unsupported architecture"),
    UNSUPPORTED_FORMAT("Unsupported file format"),
    RUNTIME_UNAVAILABLE("Runtime unavailable"),
    MISSING_COMPANIONS("Missing companion files"),
    INCOMPATIBLE_QUANTIZATION("Incompatible quantization"),
    DOWNLOAD_INCOMPLETE("Download incomplete"),
    UNRESOLVED("Unresolved configuration"),
    ;

    val unsupported: Boolean get() =
        this in
            setOf(
                UNSUPPORTED_ARCHITECTURE, UNSUPPORTED_FORMAT, INCOMPATIBLE_QUANTIZATION, RUNTIME_UNAVAILABLE,
            )
    val incomplete: Boolean get() = this == MISSING_COMPANIONS || this == DOWNLOAD_INCOMPLETE
}

class ModelResolutionException(val problem: ModelProblem, val explanation: String) : IllegalStateException(
    explanation,
)
