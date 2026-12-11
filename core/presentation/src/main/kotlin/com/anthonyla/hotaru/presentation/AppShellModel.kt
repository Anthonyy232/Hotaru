package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.auth.RestoreSession
import com.anthonyla.hotaru.application.library.LibraryViews
import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.playback.PlaybackCoordinator
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.realtime.RealtimeCoordinator
import com.anthonyla.hotaru.application.realtime.RealtimeNotice
import com.anthonyla.hotaru.application.session.SessionEvent
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.stage.Stage
import com.anthonyla.hotaru.domain.DisplayTitles
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.presentation.player.PlayerIntent
import com.anthonyla.hotaru.presentation.player.PlayerViewModel
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.seconds

private const val MAX_NOTICES = 3
private val NOTICE_LIFETIME = 6.seconds

data class ShellNotice(val header: String?, val text: String)

data class ShellState(
    val notices: List<ShellNotice> = emptyList(),
    val views: List<LibraryView> = emptyList(),
    val starting: String? = null,
)

@Singleton
class AppShellModel @Inject constructor(
    private val scope: CoroutineScope,
    private val sessions: SessionManager,
    private val restore: RestoreSession,
    private val libraryViews: LibraryViews,
    private val playback: PlaybackCoordinator,
    private val realtime: RealtimeCoordinator,
    private val stage: Stage,
    private val player: PlayerViewModel,
) {
    val backStack = BackStack(scope, Route.ServerPicker)

    private val _state = MutableStateFlow(ShellState())
    val state: StateFlow<ShellState> = _state.asStateFlow()
    private var viewsJob: Job? = null
    private var starting: Job? = null
    private val isWindowSeen = MutableStateFlow(false)
    private val isNoticeSeen = combine(isWindowSeen, stage.state) { window, s -> window || s.isImmersive }

    fun start() {
        scope.launch { restore() }
        scope.launch {
            sessions.events.filterNotNull().collect { event ->
                viewsJob?.cancel()
                when (event) {
                    is SessionEvent.SignedIn -> { backStack.replaceAll(Route.Home); refreshViews() }
                    is SessionEvent.SignedOut -> {
                        backStack.replaceAll(Route.ServerPicker)
                        if (!event.isAccountForgotten) handle(ScreenEffect.SignIn(event.server))
                    }
                    is SessionEvent.Unauthorized -> {
                        backStack.replaceAll(Route.ServerPicker)
                        handle(ScreenEffect.SignIn(event.server))
                        notice("Signed out", "${event.server.name} no longer accepts this sign-in. It may have expired or been revoked.")
                    }
                }
            }
        }
        scope.launch {
            realtime.notices.collect { n ->
                when (n) {
                    is RealtimeNotice.Message -> notice(n.header, n.text)
                    RealtimeNotice.ServerRestarting -> notice(null, "The server is restarting.")
                    RealtimeNotice.LibraryChanged -> refreshViews()
                    is RealtimeNotice.PlayFailed -> notice("Can't play", n.error.userMessage())
                }
            }
        }
        scope.launch { realtime.reconnects.collect { if (_state.value.views.isEmpty()) refreshViews() } }
        scope.launch { libraryViews.views.collect { views -> _state.update { it.copy(views = views) } } }
        scope.launch { playback.nextFailed.collect { notice("Can't play the next item", it.userMessage()) } }
    }

    fun handle(effect: ScreenEffect) {
        when (effect) {
            is ScreenEffect.OpenItem -> backStack.push(Route.Item(effect.id))
            is ScreenEffect.SignIn -> backStack.push(Route.SignIn(effect.server))
            is ScreenEffect.Play -> if (_state.value.starting == null) {
                _state.update { it.copy(starting = DisplayTitles.headline(effect.item)) }
                starting = scope.launch {
                    try {
                        playback.play(PlaybackRequest(effect.item, startAt = if (effect.isFromStart) Ticks.ZERO else null), effect.queue)
                            .onFailure { notice("Can't play", it.userMessage()) }
                    } finally {
                        _state.update { it.copy(starting = null) }
                    }
                }
            }
        }
    }

    fun cancelStart() {
        starting?.cancel()
    }

    inline fun <reified VM : ViewModel<*, *>> viewModel(entry: BackStackEntry, noinline create: (CoroutineScope) -> VM): VM =
        viewModel(entry, VM::class, create)

    @PublishedApi
    internal fun <VM : ViewModel<*, *>> viewModel(entry: BackStackEntry, type: KClass<VM>, create: (CoroutineScope) -> VM): VM =
        entry.viewModel(type) { entryScope ->
            create(entryScope).also { vm -> entryScope.launch(start = CoroutineStart.UNDISPATCHED) { vm.effects.collect(::handle) } }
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

    /** The window drops out of sight when the headset comes off and the system stops it; the cinema has its own headset signal. */
    fun windowSeen(isSeen: Boolean) {
        isWindowSeen.value = isSeen
        if (!stage.state.value.isImmersive) player.onIntent(PlayerIntent.HeadsetWorn(isSeen))
    }

    fun windowClosed() {
        if (!stage.state.value.isImmersive) player.onIntent(PlayerIntent.Stop)
    }

    fun immersiveClosed() {
        if (stage.state.value.isImmersive) player.onIntent(PlayerIntent.Stop)
    }

    private fun refreshViews() {
        viewsJob?.cancel()
        viewsJob = scope.launch { realtime.retryWhileConnected { sessions.withSession { libraryViews.fetch(it) } } }
    }

    /** A notice waits out its time where it can be read, so one raised as the cinema closes is still there when the window opens. */
    private fun notice(header: String?, text: String) {
        val n = ShellNotice(header, text)
        _state.update { it.copy(notices = (it.notices + n).takeLast(MAX_NOTICES)) }
        scope.launch {
            isNoticeSeen.first { it }
            delay(NOTICE_LIFETIME)
            _state.update { st -> st.copy(notices = st.notices - n) }
        }
    }
}
