package io.github.red060324.kirastream.data.local

import okio.Path.Companion.toOkioPath
import java.io.File

fun LocalLibraryStore(storageFile: File): LocalLibraryStore =
    LocalLibraryStore(storageFile.toOkioPath())

fun CatalogTtlCache(cacheRoot: File): CatalogTtlCache =
    CatalogTtlCache(cacheRoot.toOkioPath())
