// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.slack

import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SlackUploadHostTest {
    private val hosts = setOf("files.slack.com")

    @Test
    fun slacksOwnFileHostOverHttpsIsTrusted() {
        assertThat(isTrustedUpload("https://files.slack.com/upload/v1/abc", hosts, "https")).isTrue()
        assertThat(isTrustedUpload("https://FILES.SLACK.COM/upload", hosts, "https")).isTrue()
    }

    @Test
    fun anotherHostIsNotTrusted() {
        assertThat(isTrustedUpload("https://evil.example/upload", hosts, "https")).isFalse()
    }

    @Test
    fun aLookalikeOrAUserPartIsNotTrusted() {
        assertThat(isTrustedUpload("https://files.slack.com.example/upload", hosts, "https")).isFalse()
        assertThat(isTrustedUpload("https://files.slack.com@evil.example/upload", hosts, "https")).isFalse()
    }

    @Test
    fun plainHttpIsNotTrustedUnlessTheSchemeAllowsIt() {
        assertThat(isTrustedUpload("http://files.slack.com/upload", hosts, "https")).isFalse()
        assertThat(isTrustedUpload("http://127.0.0.1:8080/upload", setOf("127.0.0.1:8080"), "http")).isTrue()
    }
}

class SlackChannelIdTest {
    @Test
    fun channelIdsOfEachKindAreAccepted() {
        assertThat(ChannelId.isValid("C0123456789")).isTrue()
        assertThat(ChannelId.isValid("G0123ABCD")).isTrue()
        assertThat(ChannelId.isValid(" D01234567 ")).isTrue()
    }

    @Test
    fun otherTextIsRefused() {
        assertThat(ChannelId.isValid("#receipts")).isFalse()
        assertThat(ChannelId.isValid("C1")).isFalse()
        assertThat(ChannelId.isValid("https://slack.com/archives/C0123456789")).isFalse()
        assertThat(ChannelId.isValid("")).isFalse()
    }
}

class SlackErrorsTest {
    private val logged = mutableListOf<String>()

    private fun map(error: String, status: Int = 200, retryAfter: Long? = null): UploadResult =
        SlackErrors.result(error, status, retryAfter) { logged += it }

    @Test
    fun aRevokedOrInvalidTokenNeedsSignIn() {
        assertThat(map("invalid_auth")).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(map("token_revoked")).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(map("not_authed")).isEqualTo(UploadResult.NeedsSignIn)
    }

    @Test
    fun rateLimitingAndServerErrorsAreRetriedWithSlackWait() {
        assertThat(map("ratelimited", 429, 5_000L)).isEqualTo(UploadResult.Retry(SlackReasons.RATE_LIMITED, 5_000L))
        assertThat(map("service_unavailable", 503)).isEqualTo(UploadResult.Retry(SlackReasons.UNAVAILABLE, null))
        assertThat(map("request_timeout")).isEqualTo(UploadResult.Retry(SlackReasons.UNAVAILABLE, null))
    }

    @Test
    fun scopeAndChannelErrorsAreFailedWithTheirOwnReasons() {
        assertThat(map("missing_scope")).isEqualTo(UploadResult.Failed(SlackReasons.MISSING_SCOPE))
        assertThat(map("not_in_channel")).isEqualTo(UploadResult.Failed(SlackReasons.CHANNEL))
        assertThat(map("channel_not_found")).isEqualTo(UploadResult.Failed(SlackReasons.CHANNEL))
        assertThat(map("storage_limit_reached")).isEqualTo(UploadResult.Failed(SlackReasons.STORAGE_FULL))
        assertThat(map("file_type_not_allowed")).isEqualTo(UploadResult.Failed(SlackReasons.REJECTED))
    }

    @Test
    fun anUnnamedErrorIsFailedAndLoggedByItsString() {
        assertThat(map("brand_new_error")).isEqualTo(UploadResult.Failed(SlackReasons.REFUSED))
        assertThat(logged.single()).contains("brand_new_error")
    }
}

class SlackFormEncodingTest {
    @Test
    fun spacesAreEncodedAsPercentTwentyAndSymbolsArePercentEncoded() {
        assertThat(SlackClient.formString(linkedMapOf("a" to "b c", "d" to "x&y=z")))
            .isEqualTo("a=b%20c&d=x%26y%3Dz")
    }

    @Test
    fun theFakeServerReadsWhatTheClientWrites() {
        val form = FakeSlackServer.formOf(SlackClient.formString(linkedMapOf("files" to "[{\"id\":\"F1\"}]", "note" to "a+b c")))
        assertThat(form["files"]).isEqualTo("[{\"id\":\"F1\"}]")
        assertThat(form["note"]).isEqualTo("a+b c")
    }
}
