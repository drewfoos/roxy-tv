package model

// Colors are a video's matrix, primaries and transfer by the names ffprobe and ffmpeg
// give them ("" = not said).
type Colors struct{ Matrix, Primaries, Transfer string }

// ShownColors is how players show the video's colours: each as the file names it or,
// where the file says nothing, as players take it to be. They go by the size of the
// picture then (mpv's rule; browsers and the decoders of a phone or a TV go by it too): HD
// is BT.709, anything smaller BT.601. Many HD files name nothing.
//
// So whoever makes a picture of another size, or a JPEG, has to say or to change its
// colours: what stood for BT.709 at 1920 x 1080 is taken for BT.601 at 854 x 480, and is
// another colour then. Nothing for a video whose size is not known.
func (s MediaStream) ShownColors() Colors {
	if s.Width <= 0 || s.Height <= 0 {
		return Colors{}
	}
	c := Colors{s.ColorSpace, s.ColorPrimaries, s.ColorTransfer}
	if unsaidColor(c.Matrix) {
		switch {
		case s.Width >= 1280 || s.Height > 576:
			c.Matrix = "bt709"
		case s.Height == 576:
			c.Matrix = "bt470bg"
		default:
			c.Matrix = "smpte170m"
		}
	}
	if unsaidColor(c.Primaries) {
		switch {
		case c.Matrix == "bt2020nc" || c.Matrix == "bt2020c":
			c.Primaries = "bt2020"
		case c.Matrix == "bt709":
			c.Primaries = "bt709"
		case s.Height == 576:
			c.Primaries = "bt470bg"
		case s.Height == 480 || s.Height == 486 || s.Height == 488:
			c.Primaries = "smpte170m"
		default:
			c.Primaries = "bt709"
		}
	}
	if unsaidColor(c.Transfer) {
		c.Transfer = "bt709" // players show every SDR curve alike
	}
	return c
}

// unsaidColor: what ffprobe prints for a colour the file does not name.
func unsaidColor(v string) bool {
	return v == "" || v == "unknown" || v == "unspecified" || v == "reserved"
}
