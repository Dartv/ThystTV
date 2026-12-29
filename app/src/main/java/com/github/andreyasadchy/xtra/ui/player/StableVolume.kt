package com.github.andreyasadchy.xtra.ui.player

import android.media.audiofx.DynamicsProcessing
import android.os.Build
import androidx.annotation.RequiresApi

// Per band, up to 220, 542, 1336, 3293, 8115 and 20000 Hz: lifts speech, cuts the boom and crack of gunshots.
private val BAND_GAINS_DB = floatArrayOf(-10f, 9f, 13f, 13f, 4f, -10f)

/** Evens out loudness: speech keeps its level, while gunshots and other loud sounds drop to about the same level. */
@RequiresApi(Build.VERSION_CODES.P)
internal fun stableVolume(audioSessionId: Int) = DynamicsProcessing(0, audioSessionId, null).apply {
    BAND_GAINS_DB.forEachIndexed { band, gain ->
        setMbcBandAllChannelsTo(band, getMbcBandByChannelIndex(0, band).apply {
            attackTime = 0f
            releaseTime = 80f
            ratio = 20f
            threshold = -42f
            kneeWidth = 6f
            postGain = gain
        })
    }
    // A gunshot fills every band at once, so their sum needs its own limit.
    setLimiterAllChannelsTo(getLimiterByChannelIndex(0).apply {
        attackTime = 0f
        releaseTime = 80f
        ratio = 20f
        threshold = -28f
        postGain = 4f
    })
    enabled = true
}
