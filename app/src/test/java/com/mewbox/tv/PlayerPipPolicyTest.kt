package com.mewbox.tv

import com.mewbox.tv.player.PlaybackState
import com.mewbox.tv.ui.player.PipPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPipPolicyTest {

    @Test
    fun `computeClampedAspectRatio returns 16 by 9 when dimensions are non positive`() {
        assertEquals(16 to 9, PipPolicy.computeClampedAspectRatio(0, 0))
        assertEquals(16 to 9, PipPolicy.computeClampedAspectRatio(1920, 0))
        assertEquals(16 to 9, PipPolicy.computeClampedAspectRatio(0, 1080))
        assertEquals(16 to 9, PipPolicy.computeClampedAspectRatio(-1280, 720))
    }

    @Test
    fun `computeClampedAspectRatio preserves standard landscape and portrait ratios`() {
        assertEquals(1920 to 1080, PipPolicy.computeClampedAspectRatio(1920, 1080))
        assertEquals(1080 to 1920, PipPolicy.computeClampedAspectRatio(1080, 1920))
        assertEquals(4 to 3, PipPolicy.computeClampedAspectRatio(4, 3))
    }

    @Test
    fun `computeClampedAspectRatio clamps ultra wide and ultra tall ratios within system bounds`() {
        assertEquals(238 to 100, PipPolicy.computeClampedAspectRatio(3840, 1080))
        assertEquals(100 to 238, PipPolicy.computeClampedAspectRatio(900, 3200))
    }

    @Test
    fun `shouldAutoEnterPip requires setting active player non exiting and playing or buffering`() {
        assertTrue(
            PipPolicy.shouldAutoEnterPip(
                isPlayerActive = true,
                isPlaying = true,
                playbackState = PlaybackState.READY,
                isSettingEnabled = true,
                isExiting = false,
            ),
        )
        assertTrue(
            PipPolicy.shouldAutoEnterPip(
                isPlayerActive = true,
                isPlaying = false,
                playbackState = PlaybackState.BUFFERING,
                isSettingEnabled = true,
                isExiting = false,
            ),
        )
        assertFalse(
            PipPolicy.shouldAutoEnterPip(
                isPlayerActive = true,
                isPlaying = false,
                playbackState = PlaybackState.READY,
                isSettingEnabled = true,
                isExiting = false,
            ),
        )
        assertFalse(
            PipPolicy.shouldAutoEnterPip(
                isPlayerActive = true,
                isPlaying = false,
                playbackState = PlaybackState.IDLE,
                isSettingEnabled = true,
                isExiting = false,
            ),
        )
        assertFalse(
            PipPolicy.shouldAutoEnterPip(
                isPlayerActive = true,
                isPlaying = false,
                playbackState = PlaybackState.ERROR,
                isSettingEnabled = true,
                isExiting = false,
            ),
        )
        assertFalse(
            PipPolicy.shouldAutoEnterPip(
                isPlayerActive = true,
                isPlaying = true,
                playbackState = PlaybackState.READY,
                isSettingEnabled = false,
                isExiting = false,
            ),
        )
        assertFalse(
            PipPolicy.shouldAutoEnterPip(
                isPlayerActive = false,
                isPlaying = true,
                playbackState = PlaybackState.READY,
                isSettingEnabled = true,
                isExiting = false,
            ),
        )
        assertFalse(
            PipPolicy.shouldAutoEnterPip(
                isPlayerActive = true,
                isPlaying = true,
                playbackState = PlaybackState.READY,
                isSettingEnabled = true,
                isExiting = true,
            ),
        )
    }

    @Test
    fun `shouldPauseOnStop only pauses when playing outside pip and not changing configs`() {
        assertTrue(
            PipPolicy.shouldPauseOnStop(
                isInPipMode = false,
                isChangingConfigurations = false,
                isPlaying = true,
            ),
        )
        assertFalse(
            PipPolicy.shouldPauseOnStop(
                isInPipMode = true,
                isChangingConfigurations = false,
                isPlaying = true,
            ),
        )
        assertFalse(
            PipPolicy.shouldPauseOnStop(
                isInPipMode = false,
                isChangingConfigurations = true,
                isPlaying = true,
            ),
        )
        assertFalse(
            PipPolicy.shouldPauseOnStop(
                isInPipMode = false,
                isChangingConfigurations = false,
                isPlaying = false,
            ),
        )
    }
}
