package imaging

// Widths are the only widths a smaller copy of a picture is made at (items' pictures,
// music covers, profile pictures): a request is sent the copy at the width at or above
// the one it asks for, so ?w= cannot fill the disk with copies. Clients ask at these
// widths themselves (the Android app's api/ImageWidths.kt, held to this list by its
// ImageWidthsTest; the web's api/imageWidths.ts), so everything sent one copy shares an
// address. A copy at any other width was made before the requests were snapped and is
// never read: the library's cache sweep removes it.
//
// The big pictures have steps close to what is drawn (1080 and 1440: a phone's whole
// width; 1600: the picture beside a film's words on a 1080p TV): from 1280 the next was
// 1920, and a phone drawing 1440 was sent 1.8 times the picture it shows.
var Widths = []int{160, 320, 480, 640, 960, 1080, 1280, 1440, 1600, 1920, 2560, 3840}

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
