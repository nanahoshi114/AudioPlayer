package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okio.BufferedSource
import okio.buffer
import okio.sink
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class WhisperClientQwen3Test {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun parsesExactTimestampsExampleAndRoundsMilliseconds() {
        val payload = """
            {
              "timestamps": [
                {"text": "你", "start_time": 0.12, "end_time": 0.29},
                {"text": "好", "start_time": 0.29, "end_time": 0.56},
                {"text": "欢", "start_time": 0.78, "end_time": 0.96},
                {"text": "迎", "start_time": 0.96, "end_time": 1.14},
                {"text": "收", "start_time": 1.14, "end_time": 1.33},
                {"text": "听", "start_time": 1.33, "end_time": 1.59}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf(WhisperCue(120L, 1590L, "你好欢迎收听")),
            cuesFromQwen3(parseObject(payload), 2_000L),
        )

        val splitRounding = """
            {
              "timestamps": [
                {"text": "你", "start_time": 0.12, "end_time": 0.29},
                {"text": "好", "start_time": 0.80, "end_time": 1.00}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf(
                WhisperCue(120L, 290L, "你"),
                WhisperCue(800L, 1000L, "好"),
            ),
            cuesFromQwen3(parseObject(splitRounding), 2_000L),
        )
    }

    @Test
    fun timestampsWithoutPunctuationSplitOnPause() {
        val payload = """
            {
              "timestamps": [
                {"text": "こん", "start_time": 0.10, "end_time": 0.30},
                {"text": "にちは", "start_time": 0.30, "end_time": 0.60},
                {"text": "次", "start_time": 1.10, "end_time": 1.35},
                {"text": "へ", "start_time": 1.35, "end_time": 1.55}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf(
                WhisperCue(100L, 600L, "こんにちは"),
                WhisperCue(1100L, 1550L, "次へ"),
            ),
            cuesFromQwen3(parseObject(payload), 2_000L),
        )
    }

    @Test
    fun timestampsRecoverPunctuationAndQuotesFromText() {
        val payload = """
            {
              "text": "language Japanese<asr_text>こんにちは！「おはよう。」",
              "timestamps": [
                {"text": "こん", "start_time": 0.00, "end_time": 0.25},
                {"text": "にちは", "start_time": 0.25, "end_time": 0.55},
                {"text": "お", "start_time": 0.77, "end_time": 0.90},
                {"text": "はよう", "start_time": 0.90, "end_time": 1.25}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf(
                WhisperCue(0L, 550L, "こんにちは！"),
                WhisperCue(770L, 1250L, "「おはよう。」"),
            ),
            cuesFromQwen3(parseObject(payload), 2_000L),
        )
    }

    @Test
    fun mismatchedTranscriptFallsBackSafelyWithoutCorruptingTimestamps() {
        val payload = """
            {
              "text": "123",
              "timestamps": [
                {"text": "一", "start_time": 0.10, "end_time": 0.20},
                {"text": "二", "start_time": 0.20, "end_time": 0.30},
                {"text": "三", "start_time": 0.30, "end_time": 0.40}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf(WhisperCue(100L, 400L, "一二三")),
            cuesFromQwen3(parseObject(payload), 1_000L),
        )
    }

    @Test
    fun longUnpunctuatedTimestampsSplitAtShortPauseMicroPauseAndHardLimit() {
        val shortPausePieces = (0 until 45).map { index ->
            val startMs = index * 100L + if (index >= 35) 260L else 0L
            WhisperCue(startMs, startMs + 90L, "字")
        }
        val shortPauseCues = groupQwen3TimedPieces(shortPausePieces)
        assertEquals(2, shortPauseCues.size)
        assertEquals(35, shortPauseCues[0].text.length)
        assertEquals(10, shortPauseCues[1].text.length)

        val microPausePieces = (0 until 55).map { index ->
            val gapOffset = when {
                index >= 46 -> 230L
                index >= 40 -> 80L
                else -> 0L
            }
            val startMs = index * 120L + gapOffset
            WhisperCue(startMs, startMs + 100L, "あ")
        }
        val microPauseCues = groupQwen3TimedPieces(microPausePieces)
        assertEquals(2, microPauseCues.size)
        assertEquals(46, microPauseCues[0].text.length)
        assertEquals(9, microPauseCues[1].text.length)

        val zeroGapPieces = (0 until 55).map { index ->
            val startMs = index * 100L
            WhisperCue(startMs, startMs + 100L, "か")
        }
        val zeroGapCues = groupQwen3TimedPieces(zeroGapPieces)
        assertEquals(2, zeroGapCues.size)
        assertEquals(50, zeroGapCues[0].text.length)
        assertEquals(5, zeroGapCues[1].text.length)
    }

    @Test
    fun englishWordTimestampsJoinWithAsciiSpacesWithoutAddingSpacesBetweenCjk() {
        val englishPayload = """
            {
              "timestamps": [
                {"text": "Hello", "start_time": 0.0, "end_time": 0.4},
                {"text": "world", "start_time": 0.45, "end_time": 0.9}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf(WhisperCue(0L, 900L, "Hello world")),
            cuesFromQwen3(parseObject(englishPayload), 1_000L),
        )
    }

    @Test
    fun supportsTimeStampsAliasPrecedenceAndFiltersInvalidItems() {
        val segmentsWin = """
            {
              "segments": [{"start": 0.0, "end": 1.0, "text": "seg"}],
              "words": [{"word": "w", "start": 0.0, "end": 0.5}],
              "timestamps": [{"text": "t", "start_time": 0.0, "end_time": 0.5}],
              "text": "plain"
            }
        """.trimIndent()
        assertEquals(listOf(WhisperCue(0L, 1000L, "seg")), cuesFromQwen3(parseObject(segmentsWin), 2_000L))

        val wordsWinOverTimestamps = """
            {
              "segments": [],
              "words": [{"word": "word", "start": 0.1, "end": 0.5}],
              "timestamps": [{"text": "ts", "start_time": 0.1, "end_time": 0.5}],
              "text": "word"
            }
        """.trimIndent()
        assertEquals(listOf(WhisperCue(100L, 500L, "word")), cuesFromQwen3(parseObject(wordsWinOverTimestamps), 2_000L))

        val emptyArraysFallbackAndAlias = """
            {
              "segments": [],
              "words": [],
              "time_stamps": [
                {"text": "", "start_time": 0.0, "end_time": 0.1},
                {"text": "badNeg", "start_time": -0.2, "end_time": 0.2},
                {"text": "badNan", "start_time": "NaN", "end_time": 0.2},
                {"text": "badInf", "start_time": "Infinity", "end_time": 0.2},
                {"text": "badMissingEnd", "start_time": 0.3},
                {"text": "ok", "start_time": 0.5, "end_time": 0.5}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf(WhisperCue(500L, 501L, "ok")),
            cuesFromQwen3(parseObject(emptyArraysFallbackAndAlias), 2_000L),
        )

        val allInvalidFallsBackToText = """
            {
              "timestamps": [
                {"text": "   ", "start_time": 0.1, "end_time": 0.2},
                {"text": "bad", "start_time": -1.0, "end_time": 0.2}
              ],
              "text": "fallback"
            }
        """.trimIndent()
        assertEquals(
            listOf(WhisperCue(0L, 3_000L, "fallback")),
            cuesFromQwen3(parseObject(allInvalidFallsBackToText), 3_000L),
        )
    }

    @Test(timeout = 15_000)
    fun submitsAndPollsEveryRemoteStageBeforeFetchingCues() = runBlocking {
        val stages = listOf(
            Reply(200, """{"status":"queued"}"""),
            running("preparing_audio"),
            running("allocating"),
            running("preparing_colab"),
            running("uploading", ""","uploaded_parts":0,"total_parts":24"""),
            running("uploading", ""","uploaded_parts":12,"total_parts":24"""),
            running("uploading", ""","uploaded_parts":24,"total_parts":24"""),
            running("transcribing"),
            running("downloading"),
            succeeded,
        )
        val report = reporter()
        val snapshots = mutableListOf<TaskProgressSnapshot>()
        val submissions = mutableListOf<Pair<Qwen3RemoteJob, Long>>()
        val audio = audioFile()
        FixtureServer(
            listOf(Reply(404), accepted) + stages + transcript,
            onRequest = { if (it.path == STATUS || it.path == RESULT) snapshots += requireNotNull(report.snapshot()) },
        ).use { server ->
            assertEquals(cues, server.transcribe(audio, report) { job, time -> submissions += job to time })
            assertEquals(listOf(remote to NOW), submissions)
            assertEquals(listOf("GET $MODELS", "POST $SUBMIT") + List(stages.size) { "GET $STATUS" } + "GET $RESULT", server.routes)
            assertTrue(server.requests.all { it.headers["authorization"] == "Bearer $TOKEN" && TOKEN !in it.path })
            val upload = server.requests[1]
            assertTrue(upload.headers.getValue("content-type").startsWith("multipart/form-data;"))
            assertPart(upload, "model", QWEN3_ASR_MODEL)
            assertPart(upload, "language", "ja")
            assertPart(upload, "response_format", "json")
            assertPart(upload, "timestamps", "true")
            assertTrue(upload.body.contains("name=\"file\"; filename=\"audio.wav\""))

            assertEquals(ProgressPhase.SUBMITTING, snapshots[0].summary.phase)
            assertEquals(ProgressPhase.REMOTE_PENDING, snapshots[1].summary.phase)
            assertEquals(
                listOf(
                    R.string.progress_detail_remote_preparing_audio,
                    R.string.progress_detail_remote_allocating,
                    R.string.progress_detail_remote_preparing_colab,
                    R.string.progress_detail_remote_upload_parts,
                    R.string.progress_detail_remote_upload_parts,
                    R.string.progress_detail_remote_upload_parts,
                    R.string.progress_detail_remote_transcribing,
                    R.string.progress_detail_remote_downloading,
                ),
                snapshots.subList(2, 10).map { (it.detail as TextRef.Res).id },
            )
            assertEquals(listOf(0f, 0.5f, 1f), snapshots.subList(5, 8).map { it.fraction() })
            assertEquals(TextRef.Res(R.string.progress_detail_remote_upload_parts, listOf(12L, 24L)), snapshots[6].detail)
            assertNull(snapshots[8].fraction())
            assertNull(snapshots[8].summary.done)
            assertEquals(audio.length(), snapshots[8].summary.transferredBytes)
            assertEquals(ProgressPhase.FETCHING_RESULT, snapshots.last().summary.phase)
        }
    }

    @Test(timeout = 15_000)
    fun modelAuthenticationFailureStopsBeforeAnyUpload() {
        val audio = audioFile()
        for (status in listOf(401, 403)) {
            FixtureServer(listOf(Reply(status))).use { server ->
                val error = server.expectFailure(audio)
                assertEquals(TextRef.Res(R.string.whisper_error_auth_failed), error.userText)
                assertEquals(listOf("GET $MODELS"), server.routes)
            }
        }
    }

    @Test(timeout = 15_000)
    fun onlyUnsupportedSubmitStatusesFallBackToFreshSyncUpload() = runBlocking {
        val audio = audioFile()
        for (status in listOf(404, 405, 501)) {
            val report = reporter()
            FixtureServer(listOf(models, Reply(status), transcript)).use { server ->
                assertEquals(cues, server.transcribe(audio, report) { _, _ -> error("Unexpected async submission") })
                assertEquals(listOf("GET $MODELS", "POST $SUBMIT", "POST $SYNC"), server.routes)
                val (async, sync) = server.requests.drop(1)
                assertPart(async, "timestamps", "true")
                assertFalse(sync.body.contains("name=\"timestamps\""))
                assertPart(sync, "model", QWEN3_ASR_MODEL)
                assertPart(sync, "language", "ja")
                assertPart(sync, "response_format", "json")
                assertTrue(sync.body.contains("name=\"file\"; filename=\"audio.wav\""))
                assertEquals("Bearer $TOKEN", sync.headers["authorization"])
                assertEquals(ProgressPhase.WAITING_TRANSCRIPT, report.snapshot()?.summary?.phase)
            }
        }
    }

    @Test(timeout = 15_000)
    fun submitRejectsRedirectsAndUndocumentedSuccessStatuses() {
        val audio = audioFile()
        for (status in listOf(301, 302, 303, 200, 201)) {
            val response = Reply(status, accepted.body, mapOf("Location" to SYNC))
            FixtureServer(listOf(models, response)).use { server ->
                assertEquals(TextRef.Res(R.string.whisper_error_failed), server.expectFailure(audio).userText)
                assertEquals(listOf("GET $MODELS", "POST $SUBMIT"), server.routes)
            }
        }
    }

    @Test(timeout = 15_000)
    fun acceptedSubmissionRequiresACompleteHandle() {
        val audio = audioFile()
        val responses = listOf(
            Reply(202, """{"status_url":"$STATUS","result_url":"$RESULT"}"""),
            Reply(202, """{"job_id":"job","result_url":"$RESULT"}"""),
            Reply(202, """{"job_id":"job","status_url":"$STATUS"}"""),
        )
        for (response in responses) {
            FixtureServer(listOf(models, response)).use { server ->
                server.expectFailure(audio)
                assertEquals(listOf("GET $MODELS", "POST $SUBMIT"), server.routes)
            }
        }
    }

    @Test(timeout = 15_000)
    fun pooledConnectionEofAfterUploadDoesNotReplayAudio() {
        val audio = audioFile()
        val report = reporter()
        FixtureServer(listOf(models, null)).use { server ->
            val error = server.expectFailure(audio, report)
            assertEquals(TextRef.Res(R.string.whisper_error_connection), error.userText)
            assertEquals(listOf("GET $MODELS", "POST $SUBMIT"), server.routes)
            assertEquals(server.requests[0].connectionId, server.requests[1].connectionId)
            val summary = requireNotNull(report.snapshot()).summary
            assertEquals(0, summary.retries)
            assertEquals(audio.length(), summary.transferredBytes)
        }
    }

    @Test(timeout = 15_000)
    fun uploadDoesNotReplayOn307408Or503() {
        val audio = audioFile()
        for (status in listOf(307, 408, 503)) {
            val report = reporter()
            val response = Reply(status, headers = mapOf("Location" to SYNC, "Retry-After" to "0"))
            FixtureServer(listOf(models, response)).use { server ->
                val error = server.expectFailure(audio, report)
                val expected = if (status == 503) R.string.whisper_error_server_busy else R.string.whisper_error_failed
                assertEquals("HTTP $status", TextRef.Res(expected), error.userText)
                assertEquals("HTTP $status", listOf("GET $MODELS", "POST $SUBMIT"), server.routes)
                assertEquals("HTTP $status", 0, report.snapshot()?.summary?.retries)
            }
        }
    }

    @Test(timeout = 15_000)
    fun result202ReturnsToStatusPolling() = runBlocking {
        val report = reporter()
        val snapshots = mutableListOf<TaskProgressSnapshot>()
        FixtureServer(
            listOf(succeeded, Reply(202), succeeded, transcript),
            onRequest = { snapshots += requireNotNull(report.snapshot()) },
        ).use { server ->
            assertEquals(cues, server.transcribe(report = report, job = remote))
            assertEquals(listOf("GET $STATUS", "GET $RESULT", "GET $STATUS", "GET $RESULT"), server.routes)
            assertEquals(ProgressPhase.REMOTE_RUNNING, snapshots[2].summary.phase)
            assertEquals(TextRef.Res(R.string.progress_detail_remote_processing), snapshots[2].detail)
        }
    }

    @Test(timeout = 15_000)
    fun failedJobForwardsDetailOrUsesItsNestedStatusCode() {
        val report = reporter()
        FixtureServer(listOf(Reply(200, """{"status":"failed","error":{"status_code":504,"detail":"Worker timed out"}}"""))).use { server ->
            assertEquals(TextRef.Raw("Worker timed out"), server.expectFailure(report = report, job = remote).userText)
            assertEquals(ProgressPhase.REMOTE_FAILED, report.snapshot()?.summary?.phase)
            assertEquals(listOf("GET $STATUS"), server.routes)
        }
        FixtureServer(listOf(Reply(200, """{"status":"failed","error":{"status_code":504}}"""))).use { server ->
            assertEquals(TextRef.Res(R.string.whisper_error_remote_timeout), server.expectFailure(job = remote).userText)
        }
    }

    @Test(timeout = 15_000)
    fun formatsFastApiErrorsAndSanitizesBeforeTruncating() {
        val audio = audioFile()
        val detail = """
            {"detail":[
                {"loc":["body","file"],"msg":"Required","type":"missing"},
                {"loc":["body","chunks",0],"msg":"Invalid","type":"value_error"},
                {"loc":["body","ignored"],"msg":"Third message"}
            ]}
        """.trimIndent()
        FixtureServer(listOf(models, Reply(422, detail))).use { server ->
            assertEquals(TextRef.Raw("body.file: Required; body.chunks.0: Invalid"), server.expectFailure(audio).userText)
        }

        val longUrl = "https://example.com/" + "a".repeat(180)
        val unsafe = """{"error":{"message":"$TOKEN bEaReR other-secret $longUrl http://example.net/audio Safe message"}}"""
        FixtureServer(listOf(succeeded, Reply(500, unsafe))).use { server ->
            assertEquals(TextRef.Raw("Safe message"), server.expectFailure(job = remote).userText)
        }
    }

    @Test(timeout = 15_000)
    fun retriesTransientStatusAndResultConnectionsWithinTheBudget() = runBlocking {
        val report = reporter()
        val snapshots = mutableListOf<TaskProgressSnapshot>()
        FixtureServer(
            listOf(null, Reply(503, headers = mapOf("Retry-After" to "0")), succeeded, null, transcript),
            onRequest = { snapshots += requireNotNull(report.snapshot()) },
        ).use { server ->
            assertEquals(cues, server.transcribe(report = report, job = remote))
            assertEquals(List(3) { "GET $STATUS" } + List(2) { "GET $RESULT" }, server.routes)
            assertEquals(ProgressPhase.RESTORING_REMOTE, snapshots[0].summary.phase)
            assertEquals(ProgressPhase.REMOTE_UNKNOWN, snapshots[1].summary.phase)
            assertEquals(listOf(0, 1, 2, 2, 3), snapshots.map { it.summary.retries })
            assertEquals(ProgressPhase.FETCHING_RESULT, snapshots.last().summary.phase)
        }
    }

    @Test(timeout = 15_000)
    fun expiresOn404Or410AndPrefersForwardedResultDetail() {
        val expired = TextRef.Res(R.string.whisper_error_remote_expired)
        for (status in listOf(404, 410)) {
            FixtureServer(listOf(Reply(status))).use { server ->
                assertEquals(expired, server.expectFailure(job = remote).userText)
                assertEquals(listOf("GET $STATUS"), server.routes)
            }
            FixtureServer(listOf(succeeded, Reply(status))).use { server ->
                assertEquals(expired, server.expectFailure(job = remote).userText)
                assertEquals(listOf("GET $STATUS", "GET $RESULT"), server.routes)
            }
        }
        FixtureServer(listOf(succeeded, Reply(404, """{"detail":"Result no longer exists"}"""))).use { server ->
            assertEquals(TextRef.Raw("Result no longer exists"), server.expectFailure(job = remote).userText)
        }
    }

    @Test(timeout = 15_000)
    fun missingSubmitAndSyncEndpointsDoNotReportExpiredJobs() {
        val audio = audioFile()
        val failed = TextRef.Res(R.string.whisper_error_failed)
        FixtureServer(listOf(models, Reply(410))).use { server ->
            assertEquals(failed, server.expectFailure(audio).userText)
            assertEquals(listOf("GET $MODELS", "POST $SUBMIT"), server.routes)
        }
        for (status in listOf(404, 410)) {
            FixtureServer(listOf(models, Reply(404), Reply(status))).use { server ->
                assertEquals(failed, server.expectFailure(audio).userText)
                assertEquals(listOf("GET $MODELS", "POST $SUBMIT", "POST $SYNC"), server.routes)
            }
        }
    }

    @Test(timeout = 15_000)
    fun resultHttpFailureDoesNotRetryEvenWithRetryAfterZero() {
        val response = Reply(503, """{"detail":"Worker unavailable"}""", mapOf("Retry-After" to "0"))
        FixtureServer(listOf(succeeded, response, transcript)).use { server ->
            assertEquals(TextRef.Raw("Worker unavailable"), server.expectFailure(job = remote).userText)
            assertEquals(listOf("GET $STATUS", "GET $RESULT"), server.routes)
        }
    }

    @Test(timeout = 15_000)
    fun rejectsCrossOriginHandlesBeforeAnyAuthenticatedPoll() {
        val audio = audioFile()
        val invalid = TextRef.Res(R.string.whisper_error_invalid_remote_url)
        val urls: List<(String) -> String> = listOf(
            { it.replace("127.0.0.1", "evil.com") + STATUS },
            { "http://127.0.0.1:1$STATUS" },
            { it.replace("http:", "https:") + STATUS },
            { "//evil.com$STATUS" },
        )
        for (url in urls) {
            FixtureServer(listOf(models, accepted), adjustReply = { request, reply ->
                if (request.path == SUBMIT) accepted.copy(body = accepted.body.replace(STATUS, url(request.origin))) else reply
            }).use { server ->
                assertEquals(invalid, server.expectFailure(audio).userText)
                assertEquals(listOf("GET $MODELS", "POST $SUBMIT"), server.routes)
            }
        }
        FixtureServer(emptyList()).use { server ->
            val badResult = remote.copy(resultUrl = "//evil.com/result")
            assertEquals(invalid, server.expectFailure(job = badResult).userText)
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test(timeout = 15_000)
    fun resolvesLocationAndRelativeResultUnderProxyPathWithQueries() = runBlocking {
        val audio = audioFile()
        val proxy = "/proxy/asr"
        val relativeStatus = "jobs/id?include=stage%2Fdetail"
        val relativeResult = "jobs/id/result?response_format=json"
        val response = Reply(202, """{"job_id":"id","result_url":"$relativeResult"}""", mapOf("Location" to relativeStatus))
        FixtureServer(listOf(Reply(404), response, succeeded, transcript), basePath = proxy).use { server ->
            val expected = Qwen3RemoteJob("id", "$proxy$SYNC/$relativeStatus", "$proxy$SYNC/$relativeResult")
            assertEquals(cues, server.transcribe(audio) { job, _ -> assertEquals(expected, job) })
            assertEquals(
                listOf("GET $proxy$MODELS", "POST $proxy$SUBMIT", "GET ${expected.statusUrl}", "GET ${expected.resultUrl}"),
                server.routes,
            )
            assertTrue(server.requests.all { it.headers["authorization"] == "Bearer $TOKEN" })
        }
    }

    @Test(timeout = 15_000)
    fun resumesWithoutAudioModelLookupOrSubmission() = runBlocking {
        FixtureServer(listOf(Reply(200, """{"status":"pending"}"""), succeeded, transcript)).use { server ->
            assertEquals(cues, server.transcribe(job = remote) { _, _ -> error("Unexpected async submission") })
            assertEquals(listOf("GET $STATUS", "GET $STATUS", "GET $RESULT"), server.routes)
        }
    }

    @Test(timeout = 15_000)
    fun expiredRecoveryOnlyQueriesStatusOnceAndFetchesAtMostOnceAfterSuccess() = runBlocking {
        val timeout = TextRef.Res(R.string.whisper_error_timeout)
        val pending = listOf(
            Reply(200, """{"status":"queued"}"""),
            running("transcribing"),
            Reply(200, """{"status":"indeterminate"}"""),
            Reply(503, headers = mapOf("Retry-After" to "0")),
            null,
        )
        for (reply in pending) {
            FixtureServer(listOf(reply, succeeded, transcript)).use { server ->
                assertEquals(timeout, server.expectFailure(job = remote, submittedAt = 0).userText)
                assertEquals(listOf("GET $STATUS"), server.routes)
            }
        }
        for (reply in listOf(Reply(202), null)) {
            val report = reporter()
            FixtureServer(listOf(succeeded, reply, transcript)).use { server ->
                assertEquals(timeout, server.expectFailure(report = report, job = remote, submittedAt = 0).userText)
                assertEquals(listOf("GET $STATUS", "GET $RESULT"), server.routes)
                val phase = if (reply == null) ProgressPhase.FETCHING_RESULT else ProgressPhase.REMOTE_RUNNING
                assertEquals(phase, report.snapshot()?.summary?.phase)
            }
        }
        FixtureServer(listOf(succeeded, transcript)).use { server ->
            assertEquals(cues, server.transcribe(job = remote, submittedAt = 0))
            assertEquals(listOf("GET $STATUS", "GET $RESULT"), server.routes)
        }
    }

    @Test(timeout = 15_000)
    fun coroutineCancellationDuringPollingCancelsTheCallAndRethrows() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val failure = CompletableDeferred<Throwable>()
        val report = reporter()
        FixtureServer(listOf(Reply(200, waitForDisconnect = true)), onRequest = { started.complete(Unit) }).use { server ->
            val task = async {
                try {
                    server.transcribe(report = report, job = remote)
                } catch (e: CancellationException) {
                    failure.complete(e)
                    throw e
                }
            }
            withTimeout(3_000L) { started.await() }
            task.cancelAndJoin()
            assertTrue(failure.isCompleted)
            assertTrue(failure.await() is CancellationException)
            assertEquals(0, report.snapshot()?.summary?.retries)
            assertEquals(listOf("GET $STATUS"), server.routes)
        }
    }

    @Test(timeout = 15_000)
    fun cancellingTheCallBeforeTheCoroutineDoesNotRecordAPollRetry() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val calls = InflightCalls()
        val report = reporter()
        FixtureServer(listOf(Reply(200, waitForDisconnect = true)), onRequest = { started.complete(Unit) }).use { server ->
            val task = async { server.transcribe(report = report, job = remote, calls = calls) }
            withTimeout(3_000L) { started.await() }
            calls.cancel("job")
            val failure = runCatching { withTimeout(3_000L) { task.await() } }.exceptionOrNull()
            assertEquals(CancellationException::class.java, failure?.javaClass)
            assertEquals(ProgressPhase.RESTORING_REMOTE, report.snapshot()?.summary?.phase)
            assertEquals(0, report.snapshot()?.summary?.retries)
            assertEquals(listOf("GET $STATUS"), server.routes)
        }
    }

    private fun parseObject(raw: String): JsonObject = checkNotNull(parseJsonObjectOrNull(raw))

    private fun audioFile() = temp.newFile("audio.wav").apply { writeBytes(ByteArray(32_000) { 7 }) }

    private fun reporter() = TaskProgressTracker().begin(TaskKey(TaskKind.WHISPER, 1), ProgressPart.TRANSCRIPTION)

    private fun assertPart(request: RecordedRequest, name: String, value: String) {
        val headersAndValue = request.body.substringAfter("name=\"$name\"", "")
        assertEquals("Multipart field $name", value, headersAndValue.substringAfter("\r\n\r\n", "").substringBefore("\r\n"))
    }

    private suspend fun FixtureServer.transcribe(
        audio: File? = null,
        report: TaskReporter? = null,
        job: Qwen3RemoteJob? = null,
        submittedAt: Long? = null,
        calls: InflightCalls = InflightCalls(),
        onSubmitted: suspend (Qwen3RemoteJob, Long) -> Unit = { _, _ -> },
    ): List<WhisperCue> {
        val root = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            if (url.scheme != "http" || url.host != "127.0.0.1" || url.port != port) {
                throw IOException("Unexpected fixture request origin")
            }
            chain.proceed(chain.request())
        }.build()
        val client = WhisperClient(
            { canonicalWhisperEndpoint(base, WHISPER_MODEL_QWEN3) to TOKEN },
            calls, root, pollIntervalMs = 1, pollTimeoutMs = 5_000, recoveryGraceMs = 3_000,
            backoffDelaysMs = longArrayOf(1, 2, 3, 4), clockMs = { NOW },
        )
        try {
            return client.transcribeQwen3(
                audio, whisperTranscriptionBase(base), 2_000L, calls.prepare("job", report), WHISPER_MODEL_QWEN3,
                remoteJob = job, submittedAt = submittedAt, onSubmitted = onSubmitted,
            )
        } finally {
            root.connectionPool.evictAll()
            root.dispatcher.executorService.shutdown()
        }
    }

    private fun FixtureServer.expectFailure(
        audio: File? = null,
        report: TaskReporter? = null,
        job: Qwen3RemoteJob? = null,
        submittedAt: Long? = null,
    ): WhisperException = assertThrows(WhisperException::class.java) {
        runBlocking { transcribe(audio, report, job, submittedAt) }
    }

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
        val connectionId: Int,
        val origin: String,
    )

    private data class Reply(
        val code: Int,
        val body: String = "",
        val headers: Map<String, String> = emptyMap(),
        val waitForDisconnect: Boolean = false,
    )

    private class FixtureServer(
        private val replies: List<Reply?>,
        basePath: String = "",
        private val onRequest: (RecordedRequest) -> Unit = {},
        private val adjustReply: (RecordedRequest, Reply?) -> Reply? = { _, reply -> reply },
    ) : AutoCloseable {
        private val loopback = InetAddress.getByName("127.0.0.1")
        private val listener = ServerSocket(0, 8, loopback)
        val port = listener.localPort
        private val origin = "http://127.0.0.1:$port"
        val base = origin + basePath
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val routes get() = requests.map { "${it.method} ${it.path}" }
        private val worker = FutureTask {
            var connectionId = 0
            while (listener.accept().use { serve(it, ++connectionId) }) {
                // Serve reconnects after deliberate EOFs.
            }
        }.also { task -> Thread(task, "qwen3-test-http").apply { isDaemon = true }.start() }

        private fun serve(socket: Socket, connectionId: Int): Boolean {
            socket.soTimeout = 5_000
            val input = socket.getInputStream().source().buffer()
            val output = socket.getOutputStream().sink().buffer()
            while (!input.exhausted()) {
                val (method, path) = input.readUtf8LineStrict().split(' ')
                val headers = buildMap {
                    while (true) {
                        val line = input.readUtf8LineStrict()
                        if (line.isEmpty()) break
                        put(line.substringBefore(':').lowercase(), line.substringAfter(':').trim())
                    }
                }
                if (path == "/stop") return false

                val request = RecordedRequest(method, path, headers, "", connectionId, origin)
                val body = try {
                    input.readBody(headers)
                } catch (_: EOFException) {
                    // Count a replay even if it sends only the POST headers.
                    requests += request
                    return true
                }
                val recorded = request.copy(body = body)
                val index = requests.size
                requests += recorded
                onRequest(recorded)
                val reply = adjustReply(recorded, if (index < replies.size) replies[index] else Reply(400)) ?: return true
                if (reply.waitForDisconnect) {
                    check(input.exhausted())
                    return true
                }
                val bytes = reply.body.encodeToByteArray()
                output.writeUtf8("HTTP/1.1 ${reply.code} Fixture\r\nConnection: keep-alive\r\nContent-Length: ${bytes.size}\r\n")
                reply.headers.forEach { (name, value) -> output.writeUtf8("$name: $value\r\n") }
                output.writeUtf8("\r\n").write(bytes).flush()
            }
            return true
        }

        private fun BufferedSource.readBody(headers: Map<String, String>): String =
            readUtf8(headers["content-length"]?.toLong() ?: 0L)

        override fun close() {
            listener.use {
                Socket(loopback, port).use { socket ->
                    socket.getOutputStream().sink().buffer().use { output ->
                        output.writeUtf8("GET /stop HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                    }
                }
                worker.get(5, TimeUnit.SECONDS)
            }
        }
    }

    private companion object {
        const val TOKEN = "test-token"
        const val NOW = 10_000L
        const val MODELS = "/v1/models"
        const val SYNC = "/v1/audio/transcriptions"
        const val SUBMIT = "$SYNC/jobs"
        const val STATUS = "$SUBMIT/job"
        const val RESULT = "$STATUS/result"
        val remote = Qwen3RemoteJob("job", STATUS, RESULT)
        val models = Reply(200, """{"data":[{"id":"$QWEN3_ASR_MODEL"}]}""")
        val accepted = Reply(202, """{"job_id":"job","status_url":"$STATUS","result_url":"$RESULT"}""")
        val succeeded = Reply(200, """{"status":"succeeded"}""")
        val transcript = Reply(200, """{"timestamps":[{"text":"こんにちは","start_time":0.12,"end_time":1.59}]}""")
        val cues = listOf(WhisperCue(120, 1590, "こんにちは"))

        fun running(stage: String, extraFields: String = "") =
            Reply(200, """{"status":"running","stage":"$stage"$extraFields}""")
    }
}
