package org.munajaat.maqbool

import android.app.Application
import android.content.ComponentName
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.munajaat.maqbool.audio.AudioService
import org.munajaat.maqbool.audio.DuaTimeline
import org.munajaat.maqbool.data.Content
import org.munajaat.maqbool.data.ContentRepository
import org.munajaat.maqbool.data.Day
import org.munajaat.maqbool.data.PrefsRepository
import org.munajaat.maqbool.data.ThemePreference
import org.munajaat.maqbool.data.UserPrefs

/** UI state for the content asset. */
sealed interface ContentState {
    data object Loading : ContentState
    data class Ready(val content: Content) : ContentState
    data class Error(val message: String) : ContentState
}

data class AudioPlaybackState(
    val dayId: String? = null,
    val activeDuaN: Int? = null,
    val singleDuaN: Int? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentPositionMs: Int = 0,
    val durationMs: Int = 0
)

data class SearchResult(
    val dayId: String,
    val dayTitle: String,
    val itemN: Int,
    val arabic: String,
    val english: String
)

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val contentRepository = ContentRepository(application)
    private val prefsRepository = PrefsRepository(application)

    private val _contentState = MutableStateFlow<ContentState>(ContentState.Loading)
    val contentState: StateFlow<ContentState> = _contentState

    val prefs: StateFlow<UserPrefs> = prefsRepository.prefs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserPrefs())

    init {
        reload()
    }

    fun reload() {
        viewModelScope.launch {
            _contentState.value = ContentState.Loading
            _contentState.value = try {
                ContentState.Ready(contentRepository.load())
            } catch (e: Exception) {
                ContentState.Error(e.message ?: "Failed to load content.")
            }
        }
    }

    fun search(query: String): List<SearchResult> {
        val content = (_contentState.value as? ContentState.Ready)?.content ?: return emptyList()
        return searchContent(content, query)
    }

    fun isBookmarked(dayId: String, itemN: Int): Boolean =
        PrefsRepository.bookmarkKey(dayId, itemN) in prefs.value.bookmarks

    fun toggleBookmark(dayId: String, itemN: Int) {
        viewModelScope.launch {
            prefsRepository.toggleBookmark(PrefsRepository.bookmarkKey(dayId, itemN))
        }
    }

    fun setArabicFontScale(scale: Float) =
        viewModelScope.launch { prefsRepository.setArabicFontScale(scale) }

    fun setEnglishFontScale(scale: Float) =
        viewModelScope.launch { prefsRepository.setEnglishFontScale(scale) }

    fun setUrduFontScale(scale: Float) =
        viewModelScope.launch { prefsRepository.setUrduFontScale(scale) }

    fun setTheme(theme: ThemePreference) =
        viewModelScope.launch { prefsRepository.setTheme(theme) }

    fun setShowEnglish(show: Boolean) =
        viewModelScope.launch { prefsRepository.setShowEnglish(show) }

    fun setShowUrdu(show: Boolean) =
        viewModelScope.launch { prefsRepository.setShowUrdu(show) }

    fun setShowTransliteration(show: Boolean) =
        viewModelScope.launch { prefsRepository.setShowTransliteration(show) }

    fun setTransliterationFontScale(scale: Float) =
        viewModelScope.launch { prefsRepository.setTransliterationFontScale(scale) }

    fun setArabicLineSpacing(scale: Float) =
        viewModelScope.launch { prefsRepository.setArabicLineSpacing(scale) }

    /* ================= Audio Player ================= */
    // Playback itself lives in AudioService, so it carries on in the background.
    private var controller: MediaController? = null
    private var trackerJob: Job? = null
    private val _audioState = MutableStateFlow(AudioPlaybackState())
    val audioState: StateFlow<AudioPlaybackState> = _audioState

    private val _audioError = MutableStateFlow<String?>(null)
    val audioError: StateFlow<String?> = _audioError

    fun clearAudioError() { _audioError.value = null }

    private val _openRequest = MutableStateFlow<Pair<String, Int>?>(null)
    /** Day and dua to open, after a tap on the media notification. */
    val openRequest: StateFlow<Pair<String, Int>?> = _openRequest

    fun requestOpen(dayId: String, itemN: Int) { _openRequest.value = dayId to itemN }
    fun clearOpenRequest() { _openRequest.value = null }

    private val controllerFuture = MediaController.Builder(
        application,
        SessionToken(application, ComponentName(application, AudioService::class.java))
    ).buildAsync()

    init {
        controllerFuture.addListener({
            val mc = runCatching { controllerFuture.get() }.getOrNull() ?: return@addListener
            controller = mc
            mc.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refreshAudioState()
                override fun onPlayerError(error: PlaybackException) {
                    _audioError.value = audioErrorMessage(error.errorCode)
                    refreshAudioState()
                }
            })
            refreshAudioState()
        }, ContextCompat.getMainExecutor(application))
        // The dua marks come from the content, which may load after the player connects.
        viewModelScope.launch { _contentState.collect { refreshAudioState() } }
    }

    private fun dayOf(dayId: String): Day? =
        (_contentState.value as? ContentState.Ready)?.content?.days?.find { it.id == dayId }

    private fun refreshAudioState() {
        val mc = controller ?: return
        val dayId = mc.currentMediaItem?.mediaId
        val state = mc.playbackState
        if (dayId.isNullOrEmpty() || state == Player.STATE_IDLE) {
            trackerJob?.cancel()
            _audioState.value = AudioPlaybackState()
            return
        }
        val ended = state == Player.STATE_ENDED
        val position = if (ended) 0L else mc.currentPosition
        _audioState.value = AudioPlaybackState(
            dayId = dayId,
            activeDuaN = if (ended) null else dayOf(dayId)?.let { DuaTimeline.itemAt(it, position)?.n },
            singleDuaN = AudioService.singleDua.value,
            isPlaying = mc.isPlaying,
            isBuffering = state == Player.STATE_BUFFERING && mc.playWhenReady,
            currentPositionMs = position.toInt(),
            durationMs = mc.duration.coerceAtLeast(0L).toInt()
        )
        if (mc.isPlaying) _audioError.value = null
        if (!mc.isPlaying) {
            trackerJob?.cancel()
        } else if (trackerJob?.isActive != true) {
            trackerJob = viewModelScope.launch {
                while (true) {
                    delay(400)
                    refreshAudioState()
                }
            }
        }
    }

    /** True when [dayId] is loaded and can simply be paused, resumed or moved within. */
    private fun MediaController.hasLoaded(dayId: String) =
        currentMediaItem?.mediaId == dayId && playbackState != Player.STATE_IDLE

    private fun MediaController.isActive() =
        isPlaying || (playWhenReady && playbackState == Player.STATE_BUFFERING)

    private fun MediaController.start(dayId: String, positionMs: Long) {
        if (hasLoaded(dayId)) {
            seekTo(0, positionMs)
        } else {
            setMediaItem(MediaItem.Builder().setMediaId(dayId).build(), positionMs)
            prepare()
        }
        play()
    }

    /** Plays one dua and stops at its end, or pauses it. */
    fun playDua(dayId: String, itemN: Int, audioStart: Double) {
        val mc = controller ?: return
        _audioError.value = null
        val startMs = (audioStart * 1000).toLong()
        val isCurrent = mc.hasLoaded(dayId) && _audioState.value.activeDuaN == itemN
        if (isCurrent && mc.isActive()) {
            mc.pause()
            return
        }
        AudioService.singleDua.value = itemN
        val endMs = dayOf(dayId)?.items?.find { it.n == itemN }?.let(DuaTimeline::endMs) ?: 0L
        val finished = endMs > 0 && mc.currentPosition >= endMs - 500
        if (isCurrent && !finished) mc.play() else mc.start(dayId, startMs)
    }

    /** Plays the whole day, or pauses it. */
    fun toggleAudio(dayId: String) {
        val mc = controller ?: return
        _audioError.value = null
        if (mc.hasLoaded(dayId) && mc.isActive()) {
            mc.pause()
            return
        }
        AudioService.singleDua.value = null
        if (mc.hasLoaded(dayId) && mc.playbackState != Player.STATE_ENDED) {
            mc.play()
        } else {
            mc.start(dayId, dayOf(dayId)?.items?.firstOrNull()?.let(DuaTimeline::startMs) ?: 0L)
        }
    }

    override fun onCleared() {
        super.onCleared()
        MediaController.releaseFuture(controllerFuture)
        controller = null
    }

    companion object {
        /**
         * Normalise Arabic/Urdu text for forgiving search matching: strips harakat
         * (diacritics), Quranic marks, tatweel, and unifies letter variants
         * (أإآٱ→ا, ةہھۃ→ه, ىیئے→ي, ک→ك, ؤ→و). The stored/displayed text is never
         * modified — this runs in memory only, on both the query and the content.
         */
        internal fun normalizeArabicUrdu(s: String): String {
            val b = StringBuilder(s.length)
            for (ch in s) {
                when (ch) {
                    in '\u064B'..'\u065F',
                    in '\u0610'..'\u061A',
                    in '\u06D6'..'\u06ED',
                    '\u0670',
                    '\u0640' -> Unit // strip harakat, quranic marks, superscript alef, tatweel
                    'أ', 'إ', 'آ', 'ٱ' -> b.append('ا')
                    'ة' -> b.append('ه')
                    'ى' -> b.append('ي')
                    'ی', 'ے' -> b.append('ي')
                    'ک' -> b.append('ك')
                    'ہ', 'ھ', 'ۃ' -> b.append('ه')
                    'ؤ' -> b.append('و')
                    'ئ' -> b.append('ي')
                    else -> b.append(ch)
                }
            }
            return b.toString()
        }

        internal fun searchContent(content: Content, query: String): List<SearchResult> {
            val q = query.trim()
            if (q.isEmpty()) return emptyList()
            val qLower = q.lowercase()
            val qNorm = normalizeArabicUrdu(q)
            return buildList {
                for (day in content.days) {
                    for (item in day.items) {
                        if (item.english.lowercase().contains(qLower) ||
                            normalizeArabicUrdu(item.arabic).contains(qNorm) ||
                            normalizeArabicUrdu(item.urdu).contains(qNorm)
                        ) {
                            add(
                                SearchResult(
                                    dayId = day.id,
                                    dayTitle = day.title,
                                    itemN = item.n,
                                    arabic = item.arabic,
                                    english = item.english
                                )
                            )
                        }
                    }
                }
            }
        }

        internal fun audioErrorMessage(errorCode: Int): String = when (errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                "Unable to play audio. Check your internet connection."
            else ->
                "Unable to play audio right now."
        }
    }
}
