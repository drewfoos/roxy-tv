package music

import "strings"

// audioDemuxers are the kinds of file a song may be read as, by ffmpeg's own names for
// them: one for each extension the scan takes (IsAudioFile) and what such a file
// sometimes really is (FLAC in Ogg, a WAV past 4 GB).
//
// Without the list ffmpeg decides what a file is by looking inside it, whatever it is
// called, and some of the things it knows are not sound at all but scripts that name
// other files to read. A "song.mka" holding two lines ("ffconcat version 1.0", "file
// data.ub") was read as a song whose sound is the file data.ub, taken byte for byte as
// samples; with data.ub a link to the server's database, anybody signed in could ask
// for that song converted to FLAC and decode the database out of it. Every check of the
// song's own file passed: it is an ordinary file inside the music folder.
const audioDemuxers = "flac,mp3,ogg,mov,matroska,wav,w64,aiff,asf,ape,wv,dsf,aac"

// songInput is how a song's file is handed to ffmpeg or ffprobe: as input, to be read as
// one of audioDemuxers and as nothing else (the list goes for whatever that file makes
// ffmpeg open in turn, too).
func songInput(path string) []string {
	return []string{"-format_whitelist", audioDemuxers, "-i", path}
}

// isAudioFormat reports whether ffprobe's name for what it read a file as ("mp3",
// "mov,mp4,m4a,3gp,3g2,mj2", "matroska,webm") is one of audioDemuxers. Asked again of
// the answer, for an ffmpeg that does not know the option or was not told.
func isAudioFormat(formatName string) bool {
	for _, got := range strings.Split(formatName, ",") {
		for _, ok := range strings.Split(audioDemuxers, ",") {
			if strings.TrimSpace(got) == ok {
				return true
			}
		}
	}
	return false
}

// Input and IsAudio are the same two for what else is listened to (internal/listen): an
// episode is a file from a stranger's server.
func Input(path string) []string     { return songInput(path) }
func IsAudio(formatName string) bool { return isAudioFormat(formatName) }

// toneInput is a sound ffmpeg makes itself, as an input (the meter is tried on one when
// file after file fails): no file is opened, so there is nothing to name a format for.
func toneInput(tone string) []string {
	return []string{"-f", "lavfi", "-i", tone}
}
