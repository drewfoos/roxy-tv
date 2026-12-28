package tv.roxy.tv.api

/**
 * The widths the server keeps copies of pictures at (server/internal/imaging/widths.go,
 * `Widths`; a request between two is sent the larger). The app asks at these widths
 * itself, so everything that is sent the same copy asks the same address: one download,
 * one copy on disk. Asked at its own width each, one cover was fetched and decoded three
 * times as the mini-player's (163 px), the blurred background's (240 px) and a car's
 * (320 px), all the server's 320 px copy. `ImageWidthsTest` holds the list to the server's.
 */
val SERVER_IMAGE_WIDTHS = intArrayOf(160, 320, 480, 640, 960, 1080, 1280, 1440, 1600, 1920, 2560, 3840)

/** [px] as the server's width at or above it. */
fun serverWidth(px: Int): Int = SERVER_IMAGE_WIDTHS.firstOrNull { px <= it } ?: SERVER_IMAGE_WIDTHS.last()
