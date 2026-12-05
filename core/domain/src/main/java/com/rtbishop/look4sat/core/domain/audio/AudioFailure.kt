package com.rtbishop.look4sat.core.domain.audio

/** Stable error identity across existing string-based service boundaries. Details stay diagnostic. */
enum class AudioFailureCode {
    INPUT_UNAVAILABLE,
    INPUT_ROUTE_CHANGED,
    INPUT_READ_FAILED,
    INPUT_FORMAT_UNSUPPORTED,
    OUTPUT_UNAVAILABLE,
    OUTPUT_ROUTE_CHANGED,
    CONNECTION_REQUIRED,
    TIMING_INVALID,
    SELF_CHECK_REQUIRED,
    LINK_FAILED
}

class AudioFailure(
    val code: AudioFailureCode,
    detail: String = "",
    cause: Throwable? = null
) : IllegalStateException("[audio:${code.name}]" + detail.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty(), cause)

fun audioFailureCode(message: String): AudioFailureCode? {
    val start = message.indexOf("[audio:")
    if (start < 0) return null
    val end = message.indexOf(']', start)
    if (end < 0) return null
    val name = message.substring(start + 7, end)
    return AudioFailureCode.entries.firstOrNull { it.name == name }
}

fun audioFailureMessage(error: Throwable, fallback: AudioFailureCode): String =
    error.message?.takeIf { audioFailureCode(it) != null }
        ?: AudioFailure(fallback, error.message.orEmpty()).message.orEmpty()
