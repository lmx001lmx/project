package com.huangguo.drama.testutil

/** An MP4 container header for tests that exercise storage or routing without decoding. */
internal fun mp4HeaderFixture(size: Int = 64): ByteArray {
    val header = byteArrayOf(
        0, 0, 0, 24, 102, 116, 121, 112, // ftyp
        105, 115, 111, 109, 0, 0, 0, 0, // isom
        105, 115, 111, 109, 109, 112, 52, 50 // isom, mp42
    )
    return header.copyOf(size.coerceAtLeast(header.size))
}
