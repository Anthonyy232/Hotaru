package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.library.LibraryViews
import com.anthonyla.hotaru.application.playback.PlaybackCoordinator
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.StartCause
import com.anthonyla.hotaru.application.realtime.RealtimeCoordinator
import com.anthonyla.hotaru.application.realtime.RealtimeNotice
import com.anthonyla.hotaru.application.servers.OpenServer
import com.anthonyla.hotaru.application.session.SessionEvent
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.stage.Stage
import com.anthonyla.hotaru.application.stage.ViewerPresence
import com.anthonyla.hotaru.domain.DisplayTitles
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.presentation.player.PlayerIntent
import com.anthonyla.hotaru.presentation.player.PlayerViewModel
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_NOTICES = 3
private val NOTICE_LIFETIME = 6.seconds

class ShellNotice(val header: String?, val text: String)

data class ShellState(
    val notices: List<ShellNotice> = emptyList(),
    val views: List<LibraryView> = emptyList(),
    val starting: String? = null,
)

@Singleton
class AppShellModel
@Inject
constructor(
    private val scope: CoroutineScope,
    private val sessions: SessionManager,
    private val open: OpenServer,
    private val libraryViews: LibraryViews,
    private val playback: PlaybackCoordinator,
    private val realtime: RealtimeCoordinator,
    private val stage: Stage,
    private val presence: ViewerPresence,
    private val player: PlayerViewModel,
) {
    val backStack = BackStack(scope, Route.ServerPicker)

    private val _state = MutableStateFlow(ShellState())
    val state: StateFlow<ShellState> = _state.asStateFlow()

    fun start() {
        scope.launch { open.lastUsed() }
        scope.launch {
            sessions.events.filterNotNull().collect { event ->
                when (event) {
                    is SessionEvent.SignedIn -> backStack.replaceAll(Route.Home)
                    is SessionEvent.SignedOut -> {
                        backStack.replaceAll(Route.ServerPicker)
                        if (!event.isAccountForgotten) handle(ScreenEffect.SignIn(event.server))
                    }
                    is SessionEvent.ServerChanged -> {
                        backStack.replaceAll(Route.ServerPicker)
                        notice(event.server.name, AppError.ServerChanged.userMessage())
                    }
                    is SessionEvent.Unauthorized -> {
                        backStack.replaceAll(Route.ServerPicker)
                        handle(ScreenEffect.SignIn(event.server))
                        notice(
                            "Signed out",
                            "${event.server.name} no longer accepts this sign-in. It may have expired or been revoked.",
                        )
                    }
                }
            }
        }
        scope.launch {
            realtime.notices.collect { n ->
                when (n) {
                    is RealtimeNotice.Message -> notice(n.header, n.text)
                    RealtimeNotice.ServerRestarting -> notice(null, "The server is restarting.")
                    RealtimeNotice.LibraryChanged -> Unit
                }
            }
        }
        scope.launch {
            libraryViews.views.collect { views ->
                backStack.dropTabsMissingFrom(views)
                _state.update { it.copy(views = views) }
            }
        }
        scope.launch {
            playback.failures.collect {
                notice(
                    if (it.cause == StartCause.Next) "Can't play the next item" else "Can't play",
                    it.error.userMessage(),
                )
            }
        }
        scope.launch {
            playback.starting.collect { s ->
                _state.update {
                    it.copy(starting = s?.takeIf { it.cause != StartCause.Next }?.item?.let(DisplayTitles::headline))
                }
            }
        }
    }

    fun handle(effect: ScreenEffect) {
        when (effect) {
            is ScreenEffect.OpenItem -> backStack.push(Route.Item(effect.id))
            is ScreenEffect.SignIn -> backStack.push(Route.SignIn(effect.server))
            is ScreenEffect.Play ->
                if (_state.value.starting == null) {
                    playback.play(
                        PlaybackRequest(effect.item, startAt = if (effect.isFromStart) Ticks.ZERO else null),
                        effect.queue,
                    )
                }
        }
    }

    fun cancelStart() = playback.cancelStart()

    inline fun <reified VM : ViewModel<*, *>> viewModel(
        entry: BackStackEntry,
        noinline create: (CoroutineScope) -> VM,
    ): VM = viewModel(entry, VM::class, create)

    @PublishedApi
    internal fun <VM : ViewModel<*, *>> viewModel(
        entry: BackStackEntry,
        type: KClass<VM>,
        create: (CoroutineScope) -> VM,
    ): VM =
        entry.viewModel(type) { entryScope ->
            create(entryScope).also { vm ->
                entryScope.launch(start = CoroutineStart.UNDISPATCHED) { vm.effects.collect(::handle) }
            }
        }

    fun back() {
        when {
            _state.value.starting != null -> cancelStart()
            stage.state.value.playing == null -> backStack.pop()
            else -> player.onIntent(PlayerIntent.Back)
        }
    }

    fun windowOpened() {
        if (stage.state.value.isImmersive) player.onIntent(PlayerIntent.ExitImmersive)
    }

    fun windowClosed() {
        if (!stage.state.value.isImmersive) player.onIntent(PlayerIntent.Stop)
    }

    fun immersiveClosed() {
        if (stage.state.value.isImmersive) player.onIntent(PlayerIntent.Stop)
    }

    private fun notice(header: String?, text: String) {
        val n = ShellNotice(header, text)
        _state.update { it.copy(notices = (it.notices + n).takeLast(MAX_NOTICES)) }
        scope.launch {
            do presence.isWatching.first { it } while (
                withTimeoutOrNull(NOTICE_LIFETIME) { presence.isWatching.first { !it } } != null
            )
            _state.update { st -> st.copy(notices = st.notices - n) }
        }
    }
}
