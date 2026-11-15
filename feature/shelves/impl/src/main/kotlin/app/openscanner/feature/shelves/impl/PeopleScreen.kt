// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Person
import app.openscanner.core.model.PersonId
import app.openscanner.core.model.PersonKind
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.osViewModel

/**
 * The people, pets, vehicles and homes (M2 6.6, FR-LIB-015).
 *
 * Adding one takes a name and a kind, nothing more. Each entity's documents and reminders are on its own page.
 */
@Composable
fun PeopleScreen(
    onBack: () -> Unit,
    onOpenPerson: (PersonId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<PeopleViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    PeopleContent(
        state = state,
        onDismissError = { viewModel.onAction(PeopleAction.DismissError) },
        onAdd = { name, kind -> viewModel.onAction(PeopleAction.Add(name, kind)) },
        onBack = onBack,
        onOpenPerson = onOpenPerson,
        modifier = modifier,
    )
}

/** The people screen's body, given its state as a value, so the screenshot tests draw it without a ViewModel. */
@Composable
internal fun PeopleContent(
    state: PeopleUiState,
    onAdd: (String, PersonKind) -> Unit,
    onBack: () -> Unit,
    onOpenPerson: (PersonId) -> Unit,
    modifier: Modifier = Modifier,
    onDismissError: (() -> Unit)? = null,
) {
    // Saved, not remembered: a name being typed survives a rotation (library-organise #26).
    var name by rememberSaveable { mutableStateOf("") }
    var pendingAdd by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.added) {
        val sent = pendingAdd ?: return@LaunchedEffect
        if (name == sent) name = ""
        pendingAdd = null
    }

    // Saved with the name, so a rotation does not reset the kind chosen for the entity being added.
    var kind by rememberSaveable { mutableStateOf(PersonKind.PERSON) }
    var choosingKind by remember { mutableStateOf(false) }
    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_shelves_impl_people_title),
        onBack = onBack,
        modifier = modifier,
        meta = stringResource(R.string.os_feature_shelves_impl_people_subtitle),
    ) { contentModifier ->
        // One list: the form, the empty note and the people scroll together, so a large font cannot push the people off the screen.
        LazyColumn(contentModifier) {
            item {
                OsBanner(visible = state.failed, onDismiss = onDismissError) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_error_generic),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.os_feature_shelves_impl_people_name_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OsListRow(
                        title = stringResource(R.string.os_feature_shelves_impl_people_kind_row),
                        subtitle = stringResource(personKindLabel(kind)),
                        leading = personKindIcon(kind),
                        onClick = { choosingKind = true },
                        trailing = { OsIcon(icon = OsIcons.ChevronDown, contentDescription = null, tint = OsTheme.colors.inkMuted) },
                    )
                    if (choosingKind) {
                        OsBottomSheet(
                            onDismiss = { choosingKind = false },
                            title = stringResource(R.string.os_feature_shelves_impl_people_kind_row),
                        ) {
                            PersonKind.entries.forEach { option ->
                                OsListRow(
                                    title = stringResource(personKindLabel(option)),
                                    leading = personKindIcon(option),
                                    onClick = {
                                        kind = option
                                        choosingKind = false
                                    },
                                    trailing = if (option == kind) {
                                        { OsIcon(icon = OsIcons.Check, contentDescription = null, tint = OsTheme.colors.accent) }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_shelves_impl_people_add),
                        enabled = name.isNotBlank(),
                        onClick = {
                            pendingAdd = name
                            onAdd(name, kind)
                        },
                    )
                }
            }
            if (state.loaded && state.people.isEmpty()) {
                item {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_shelves_impl_people_empty_title),
                        message = stringResource(R.string.os_feature_shelves_impl_people_empty_message),
                        icon = OsIcons.Page,
                    )
                }
            }
            items(state.people, key = { it.id.value }) { person ->
                PersonRow(person = person, onClick = { onOpenPerson(person.id) })
            }
        }
    }
}

@Composable
private fun PersonRow(person: Person, onClick: () -> Unit) {
    val kind = stringResource(personKindLabel(person.kind))
    val count = pluralStringResource(
        R.plurals.os_feature_shelves_impl_documents_count,
        person.documentCount,
        person.documentCount,
    )
    OsListRow(
        title = person.name,
        subtitle = "$kind · $count",
        leading = personKindIcon(person.kind),
        onClick = onClick,
    )
}

/** The name a kind of entity is given on screen. */
@StringRes
internal fun personKindLabel(kind: PersonKind): Int = when (kind) {
    PersonKind.PERSON -> R.string.os_feature_shelves_impl_kind_person
    PersonKind.PET -> R.string.os_feature_shelves_impl_kind_pet
    PersonKind.VEHICLE -> R.string.os_feature_shelves_impl_kind_vehicle
    PersonKind.HOME -> R.string.os_feature_shelves_impl_kind_home
}

/** The line icon for a kind of entity. */
internal fun personKindIcon(kind: PersonKind) = when (kind) {
    PersonKind.PERSON -> OsIcons.Page
    PersonKind.PET -> OsIcons.Tag
    PersonKind.VEHICLE -> OsIcons.Receipt
    PersonKind.HOME -> OsIcons.Folder
}
