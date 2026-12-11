package com.phonetts.engines.voxtream3

internal object LlamaNative {
    val available: Boolean by lazy {
        try {
            System.loadLibrary("phonetts_voxtream3")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic
    external fun open(
        path: String,
        dimensions: IntArray,
        embed: Boolean,
        flash: Boolean,
    ): Long

    @JvmStatic
    external fun run(
        handle: Long,
        input: FloatArray,
        start: Int,
        streams: Int,
        outputRows: Int,
    ): FloatArray

    @JvmStatic
    external fun clear(handle: Long)

    @JvmStatic
    external fun savePromptCopies(
        handle: Long,
        copies: Int,
        streams: Int,
    )

    @JvmStatic
    external fun applyPromptBias(
        handle: Long,
        promptLength: Int,
        copies: Int,
        streams: Int,
    )

    @JvmStatic
    external fun dropBefore(
        handle: Long,
        position: Int,
    )

    @JvmStatic
    external fun close(handle: Long)
}

internal class LlamaStack(private val handle: Long) : AutoCloseable {
    fun decode(
        input: FloatArray,
        start: Int,
        streams: Int,
        outputRows: Int,
    ): FloatArray = LlamaNative.run(handle, input, start, streams, outputRows)

    fun reset() = LlamaNative.clear(handle)

    fun savePromptCopies(
        copies: Int,
        streams: Int,
    ) = LlamaNative.savePromptCopies(handle, copies, streams)

    fun applyPromptBias(
        promptLength: Int,
        copies: Int,
        streams: Int,
    ) = LlamaNative.applyPromptBias(
        handle,
        promptLength,
        copies,
        streams,
    )

    fun dropBefore(position: Int) = LlamaNative.dropBefore(handle, position)

    override fun close() = LlamaNative.close(handle)
}
