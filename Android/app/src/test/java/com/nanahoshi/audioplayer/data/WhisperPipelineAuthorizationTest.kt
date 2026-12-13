package com.nanahoshi.audioplayer.data

import org.junit.Assert.*
import org.junit.Test

class WhisperPipelineAuthorizationTest {
    private val key = "asmr:RJ00123:key:voice"
    private val lan = "http://192.168.1.5:8080"
    private val remote = "https://example.invalid"
    private val engine = WHISPER_MODEL_QWEN3
    private val auth = WhisperExecutionAuthorization(key, engine, lan, engine, false)

    @Test fun changedEndpointCannotReceiveStagedAudioEvenIfAnotherCloudWasConfirmed() {
        assertTrue(auth.permits(key, engine, lan, engine))
        assertFalse(auth.permits(key, engine, remote, engine))
        assertFalse(auth.copy(cloudUploadConfirmed = true).permits(key, engine, remote, engine))
        assertFalse(auth.copy(confirmedEndpoint = remote).permits(key, engine, remote, engine))
        assertTrue(auth.copy(confirmedEndpoint = remote, cloudUploadConfirmed = true).permits(key, engine, remote, engine))
    }

    @Test fun executionRequiresSameTargetEngineAndEffectiveModel() {
        assertFalse(auth.permits("other", engine, lan, engine))
        assertFalse(auth.permits(key, WHISPER_MODEL_GEMINI, lan, engine))
        assertFalse(auth.permits(key, engine, lan, "other"))
        assertFalse(auth.permits(key, engine, null, engine))
    }

    @Test fun partialCannotBecomeAnArchive() {
        assertFalse(supportsDownloadMode(DlsiteDownloadMode.PARTIAL, null))
        assertFalse(supportsDownloadMode(DlsiteDownloadMode.PARTIAL, "  "))
        assertFalse(supportsDownloadMode(DlsiteDownloadMode.PARTIAL, "original:audio/a"))
        assertTrue(supportsDownloadMode(DlsiteDownloadMode.PARTIAL, "abc"))
        assertTrue(supportsDownloadMode(DlsiteDownloadMode.ARCHIVE, null))
    }
}
