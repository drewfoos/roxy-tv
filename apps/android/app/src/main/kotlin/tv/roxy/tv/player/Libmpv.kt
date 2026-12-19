package tv.roxy.tv.player

/**
 * What the player's library (the libmpv AAR in app/libs, built by tools/libmpv-build) can
 * do beyond what every build of it can, for the code that would use it. Kept in step with
 * the AAR by LibmpvFeaturesTest, which reads the AAR: a flag that says yes for a library
 * without the thing fails, and so does a library that has it under a flag that still says
 * no (whoever brings the new library in turns the use of it on).
 */
internal object Libmpv {
    /**
     * FFmpeg's `alimiter` filter, with `aresample` to give it the samples it takes, is in
     * the library: mpv's `lavfi=[alimiter=...]` can be used (see [Sound.foldFilter]). The
     * library is built with FFmpeg's filters turned off but these two (recipe.patch, since
     * p11); without them that chain would not open and the track would have no sound.
     */
    const val HAS_LIMITER = true
}
