package io.github.red060324.kirastream.data.music

typealias MusicPlayerBackend = io.github.red060324.kirastream.music.playback.MusicPlayerBackend
typealias MusicPlaybackUiState = io.github.red060324.kirastream.music.playback.MusicPlaybackUiState
typealias MusicPlaybackController = io.github.red060324.kirastream.music.playback.MusicPlaybackController

fun MusicPlaybackController.onServiceAttached(service: KiraMusicService) {
    (backend as? ServiceBackedMusicPlayerBackend)?.onServiceAttached(service)
}
