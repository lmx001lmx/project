package com.huangguo.drama.comic

import android.net.Uri

/** Navigation only. IDs must be resolved again against the live project and edition. */
data class ComicLink(val project: String, val chapter: String, val panel: String? = null) {
    fun uri(): Uri = Uri.Builder().scheme("huangguo").authority("comic")
        .appendPath(project).appendPath(chapter).apply { panel?.let { appendPath(it) } }.build()

    companion object {
        fun parse(uri: Uri?): ComicLink? {
            if (uri == null || uri.scheme != "huangguo" || uri.encodedAuthority != "comic" ||
                uri.query != null || uri.fragment != null || uri.toString().length > 4096) return null
            val ids = uri.pathSegments
            if (ids.size !in 2..3 || uri.encodedPath?.count { it == '/' } != ids.size) return null
            if (ids.any { id -> id.length !in 1..255 || id != id.trim() || id == "." || ".." in id ||
                    id.any { it.isISOControl() || it in "/\\%\uFFFD" } }) return null
            return ComicLink(ids[0], ids[1], ids.getOrNull(2))
        }
    }
}
