// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.email

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.IntentDestination
import app.openscanner.feature.sendto.api.MessageContext
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Email to the person's default recipient, with the template they wrote (FR-SND-005).
 *
 * The subject and body come from [SendToSettings]; a blank one takes the app's default, which is written with the same tokens.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class EmailDestination(
    private val settings: TypedSettingsStore<SendToSettings>,
) : IntentDestination {
    override val id: String = DestinationIds.EMAIL

    override val order: Int = 20

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_email_label)

    override suspend fun intent(context: Context, message: MessageContext): Intent {
        val current = settings.get()
        return EmailComposer.compose(context, current, EmailTemplate.recipients(current.emailRecipient), message)
    }
}

/**
 * Email to the person's own address, the "email to myself" preset (FR-SND-005).
 *
 * It is the same message as [EmailDestination] addressed to [SendToSettings.emailSelfAddress]. The share screen only offers it
 * when that address is set, so the preset is never a button that addresses nobody.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class EmailToSelfDestination(
    private val settings: TypedSettingsStore<SendToSettings>,
) : IntentDestination {
    override val id: String = DestinationIds.EMAIL_SELF

    override val order: Int = 21

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_email_self_label)

    override suspend fun intent(context: Context, message: MessageContext): Intent {
        val current = settings.get()
        return EmailComposer.compose(context, current, EmailTemplate.recipients(current.emailSelfAddress), message)
    }
}

/** The shared composition: one place that turns settings and a document into an intent, so the two addresses cannot drift. */
internal object EmailComposer {
    fun compose(
        context: Context,
        settings: SendToSettings,
        recipients: List<String>,
        message: MessageContext,
        now: LocalDateTime = LocalDateTime.now(ZoneId.systemDefault()),
    ): Intent {
        val subjectTemplate = settings.emailSubject.ifBlank { context.getString(R.string.os_destinations_email_default_subject) }
        val bodyTemplate = settings.emailBody.ifBlank { context.getString(R.string.os_destinations_email_default_body) }
        // One moment for both, so the subject and the body never disagree about the date when the send straddles midnight.
        return EmailIntent.build(
            recipients = recipients,
            subject = EmailTemplate.render(subjectTemplate, message.document, message.pageCount, now),
            body = EmailTemplate.render(bodyTemplate, message.document, message.pageCount, now),
            attachments = message.attachments,
            mimeType = message.mimeType,
            displayName = message.displayName,
        )
    }
}
