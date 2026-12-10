package com.music.spotui.data.offline

import org.junit.Assert.*
import org.junit.Test

class DownloadQualityPolicyTest {
    @Test fun lossyOffersCannotSatisfyFlacEvenIfTheyClaimHighBitDepth() {
        assertFalse(DownloadQualityPolicy.matches("CD", false, 24, 96_000, allowUnknown = true))
        assertFalse(DownloadQualityPolicy.matches("HI_RES", false, 24, 96_000))
    }

    @Test fun metadataMayBeUnknownButTheSavedFlacMustHaveMeasuredParameters() {
        assertTrue(DownloadQualityPolicy.matches("CD", true, null, null, allowUnknown = true))
        assertFalse(DownloadQualityPolicy.matches("CD", true, null, null))
        assertFalse(DownloadQualityPolicy.matches("HI_RES", true, 16, 96_000, allowUnknown = true))
    }

    @Test fun cdRequiresAtLeast16BitsAnd44100HzWithoutRejectingBetterLosslessAudio() {
        assertTrue(DownloadQualityPolicy.matches("CD", true, 16, 44_100))
        assertTrue(DownloadQualityPolicy.matches("CD", true, 24, 192_000))
        assertFalse(DownloadQualityPolicy.matches("CD", true, 12, 44_100))
        assertFalse(DownloadQualityPolicy.matches("CD", true, 16, 32_000))
    }

    @Test fun hiresRequires24BitsAndDoesNotMistakeUpsampled16BitForHires() {
        assertTrue(DownloadQualityPolicy.matches("HI_RES", true, 24, 44_100))
        assertFalse(DownloadQualityPolicy.matches("HI_RES", true, 16, 192_000))
        assertFalse(DownloadQualityPolicy.matches("HI_RES", true, 24, 32_000))
    }

    @Test fun smallStillAcceptsBothNativeLossyFilesAndFlacForAacEncoding() {
        assertTrue(DownloadQualityPolicy.matches("SMALL", false, null, null))
        assertTrue(DownloadQualityPolicy.matches("SMALL", true, 24, 96_000))
    }
}
