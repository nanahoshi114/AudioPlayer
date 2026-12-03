package com.nanahoshi.audioplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import com.nanahoshi.audioplayer.dlsite.SignedPlayFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(UnstableApi::class)
class DlsitePlaybackDataSourceTest {
    @Test
    fun signedMediaOpenPreservesTheOutOfRangeSeekError() {
        val signed = SignedPlayFile("https://media.dlsite.com/fixture", "")
        val outOfRange = DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        val result = runCatching {
            openSignedDlsite(sign = { failedSign ->
                assertNull(failedSign)
                signed
            }) {
                assertSame(signed, it)
                throw outOfRange
            }
        }
        val failure = result.exceptionOrNull() as DataSourceException
        assertSame(outOfRange, failure)
        assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, failure.reason)
    }
}
