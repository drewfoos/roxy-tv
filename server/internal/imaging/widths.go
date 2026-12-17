package imaging

// Widths are the only widths a smaller copy of a picture is made at (items' pictures,
// music covers, profile pictures): a request is sent the copy at the width at or above
// the one it asks for, so ?w= cannot fill the disk with copies. Clients ask at these
// widths themselves (the Android app's api/ImageWidths.kt, held to this list by its
// ImageWidthsTest; the web's api/imageWidths.ts), so everything sent one copy shares an
// address. A copy at any other width was made before the requests were snapped and is
// never read: the library's cache sweep removes it.
var Widths = []int{160, 320, 480, 640, 960, 1280, 1920, 2560, 3840}

// SnapWidth is the width at or above w that copies are made at (the largest past them).
func SnapWidth(w int) int {
	for _, b := range Widths {
		if w <= b {
			return b
		}
	}
	return Widths[len(Widths)-1]
}

// IsWidth reports whether copies are made at width w.
func IsWidth(w int) bool {
	for _, b := range Widths {
		if w == b {
			return true
		}
	}
	return false
}
