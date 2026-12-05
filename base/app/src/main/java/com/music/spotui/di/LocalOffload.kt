package com.music.spotui.di

/** When the local player may hand its audio to the phone's DSP (see LocalPlayer.offload); pure, unit-tested. */
internal object LocalOffload {
    fun flatEffects(eq: EqTuning?, spatialWidth: Float?) =
        (eq?.flat ?: true) && spatialFlat(spatialWidth)

    private fun spatialFlat(spatialWidth: Float?) = spatialWidth == null || spatialWidth <= 1f

    /**
     * Only when no stage of ours changes the samples, as Media3 leaves them out in offload:
     * the equalizer off or flat, no spatial width (null or 1), AutoMix and the crossfade off, the
     * speed at 1, no silence skipping.
     */
    fun allowed(eqFlat: Boolean, spatialWidth: Float?, autoMix: Boolean, crossfadeSeconds: Int, speed: Float, skipSilence: Boolean): Boolean =
        eqFlat && spatialFlat(spatialWidth) && !autoMix && crossfadeSeconds <= 0 && speed == 1f && !skipSilence

    /** Adding DSP requires PCM immediately. Returning to offload can wait for a pause or new track. */
    fun enabledForTrack(allowed: Boolean, alreadyEnabled: Boolean, playWhenReady: Boolean, trackBoundary: Boolean) =
        allowed && (alreadyEnabled || !playWhenReady || trackBoundary)
}
