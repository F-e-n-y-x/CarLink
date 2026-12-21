package com.shilapi.xcertplay.media

/**
 * CarLink: new file. Video hooks a host app sets; standalone DiPlay leaves them unset and decodes
 * exactly as upstream.
 */
object HostVideo {
    /**
     * The main screen's decoder failed at configure or on a frame (the `decoder failed …` and
     * `decoder configuration failed …` report lines). Any thread; null: nobody listens.
     */
    @Volatile
    @JvmStatic
    var mainDecoderFailed: ((detail: String) -> Unit)? = null

    /**
     * A report line that means the picture cannot play: a whole configure round failed, or an
     * opened decoder failed on its work. Not one candidate refused at `stage=configure`: the
     * sink then tries the next candidate, which often opens.
     */
    @JvmStatic
    fun isDecoderFailure(line: String): Boolean =
        line.startsWith("decoder configuration failed") ||
            (line.startsWith("decoder failed") && !line.contains(" stage=configure "))
}
