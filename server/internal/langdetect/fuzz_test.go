package langdetect

import "testing"

// A subtitle's text (it comes with a download) is looked at whatever it holds.
func FuzzDetect(f *testing.F) {
	f.Add("eng", "1\n00:00:01,000 --> 00:00:02,000\nHello there, how are you?\n")
	f.Add("", "[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\an8}Bonjour\n")
	f.Fuzz(func(t *testing.T, tag, text string) {
		Detect(text)
		DetectTagged(tag, text)
		Normalize(tag)
	})
}
