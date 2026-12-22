package io.github.red060324.kirastream.data.rule

import okio.Path.Companion.toOkioPath
import java.io.File

fun M3u8LocalRewriter.writeLocalPlaylist(
    cacheRootDir: File,
    rawM3u8Body: String,
    baseUrl: String,
): String = writeLocalPlaylist(cacheRootDir.toOkioPath(), rawM3u8Body, baseUrl)
