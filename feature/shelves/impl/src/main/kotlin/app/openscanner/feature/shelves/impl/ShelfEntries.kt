// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.KitId
import app.openscanner.core.model.PersonId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CardRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.KitRoute
import app.openscanner.core.navigation.KitsRoute
import app.openscanner.core.navigation.NotesRoute
import app.openscanner.core.navigation.PeopleRoute
import app.openscanner.core.navigation.PersonRoute
import app.openscanner.core.navigation.ShelfRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The shelves' navigation entries (M2 6.6, ADR-0014).
 *
 * The screens take their data from their own ViewModels, so this installer needs only the navigator. A route that carries an id
 * passes it on as the screen's own type, so a document id cannot be handed to a kit screen by mistake.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class ShelfEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 120

        override fun EntryProviderScope<NavKey>.install() {
            entry<ShelfRoute> {
                ShelfScreen(
                    onBack = { navigator.back() },
                    onOpenCard = { id: DocumentId -> navigator.goTo(CardRoute(id.value)) },
                    onOpenPeople = { navigator.goTo(PeopleRoute) },
                    onOpenKits = { navigator.goTo(KitsRoute) },
                )
            }
            entry<CardRoute> { route ->
                CardScreen(
                    documentId = DocumentId(route.documentId),
                    onBack = { navigator.back() },
                    onOpenDocument = { id: DocumentId -> navigator.goTo(DocumentRoute(id.value)) },
                )
            }
            entry<PeopleRoute> {
                PeopleScreen(
                    onBack = { navigator.back() },
                    onOpenPerson = { id: PersonId -> navigator.goTo(PersonRoute(id.value)) },
                )
            }
            entry<PersonRoute> { route ->
                PersonScreen(
                    personId = PersonId(route.personId),
                    onBack = { navigator.back() },
                    onOpenDocument = { id: DocumentId -> navigator.goTo(DocumentRoute(id.value)) },
                )
            }
            entry<KitsRoute> {
                KitsScreen(
                    onBack = { navigator.back() },
                    onOpenKit = { id: KitId -> navigator.goTo(KitRoute(id.value)) },
                )
            }
            entry<KitRoute> { route ->
                KitScreen(
                    kitId = KitId(route.kitId),
                    onBack = { navigator.back() },
                    onOpenDocument = { id: DocumentId -> navigator.goTo(DocumentRoute(id.value)) },
                )
            }
            entry<NotesRoute> { route ->
                NotesScreen(
                    documentId = DocumentId(route.documentId),
                    onBack = { navigator.back() },
                    onOpenDocument = { id: DocumentId -> navigator.goTo(DocumentRoute(id.value)) },
                )
            }
        }
    }
