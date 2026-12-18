package probe

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

func TestLegacyCharset(t *testing.T) {
	korean := "<SAMI><HEAD><STYLE>.KRCC { Name: Korean; lang: ko-KR; }</STYLE></HEAD><BODY><SYNC Start=1000><P Class=KRCC>\xbe\xc8\xb3\xe7</BODY></SAMI>"
	for _, c := range []struct {
		name, text, want string
	}{
		{"UTF-8", "<SAMI>Café “quoted”</SAMI>", ""},
		{"UTF-8 with its mark", "\xef\xbb\xbf<SAMI>Café</SAMI>", ""},
		{"UTF-16 with its mark", "\xff\xfe<\x00S\x00", ""},
		{"ASCII", "{25}{50}A line", ""},
		{"Windows-1252", "<SAMI>Caf\xe9 \x93quoted\x94 don\x92t</SAMI>", "CP1252"},
		{"a Korean SAMI", korean, "CP949"},
		{"a Russian SAMI", "<STYLE>.RUCC { lang: ru-RU; }</STYLE><P Class=RUCC>\xcf\xf0\xe8\xe2\xe5\xf2", "CP1251"},
		{"an English and Korean SAMI", strings.Replace(korean, "<STYLE>", "<STYLE>.ENCC { lang: en-US; }", 1), "CP949"},
		{"a Taiwanese SAMI", "<STYLE>.TWCC { lang: zh-TW; }</STYLE>\xa7\x41", "BIG5"},
		{"Windows-1252 ending in a letter of its own", "{25}{50}Caf\xe9", "CP1252"},
	} {
		if got := legacyCharset([]byte(c.text), false); got != c.want {
			t.Errorf("%s: %q, want %q", c.name, got, c.want)
		}
	}
	// Only the first part of a long file is looked at, and it may end inside a character.
	if got := legacyCharset([]byte("Café “quoted\xe2\x80"), true); got != "" {
		t.Errorf("UTF-8 cut in a character at the end of what is read: %q", got)
	}
}

// A SAMI or MicroDVD file that is not UTF-8 is converted with its character set named:
// ffmpeg dropped every line of it otherwise. A video's tracks and a UTF-8 file are not.
func TestConvertedSidecarsNameTheirCharacterSet(t *testing.T) {
	data := t.TempDir()
	safefs.Init(data)
	dir := t.TempDir()
	argsFile := filepath.Join(dir, "args")
	script := filepath.Join(dir, "ffmpeg")
	src := "#!/bin/sh\necho \"$*\" >> '" + argsFile + "'\nfor a; do out=\"$a\"; done\nprintf x > \"$out\"\n"
	if err := os.WriteFile(script, []byte(src), 0o755); err != nil {
		t.Fatal(err)
	}
	ff := &ffmpeg.FFmpeg{FFmpeg: script}
	files := map[string]string{
		"latin.smi": "<SAMI><BODY><SYNC Start=1000><P Class=ENCC>Caf\xe9 \x93quoted\x94</BODY></SAMI>",
		"latin.sub": "{25}{50}Caf\xe9",
		"utf8.smi":  "<SAMI><BODY><SYNC Start=1000><P Class=ENCC>Café</BODY></SAMI>",
	}
	for name, body := range files {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	cache := filepath.Join(data, "cache", "subtitles", "src")
	for _, c := range []struct {
		file, codec, want string
	}{
		{"latin.smi", "sami", "-sub_charenc CP1252"},
		{"latin.sub", "microdvd", "-sub_charenc CP1252"},
		{"utf8.smi", "sami", ""},
		{"latin.smi", "subrip", ""}, // not a converted file: copied as it is
	} {
		os.Remove(argsFile)
		dst := filepath.Join(cache, c.file+"."+c.codec+".srt")
		if err := EnsureTextSubtitle(context.Background(), ff, filepath.Join(dir, c.file), 0, c.codec, dst); err != nil {
			t.Fatalf("%s: %v", c.file, err)
		}
		b, _ := os.ReadFile(argsFile)
		args := string(b)
		named := strings.Index(args, "-sub_charenc")
		if c.want == "" && named >= 0 || c.want != "" && (!strings.Contains(args, c.want) || named > strings.Index(args, " -i ")) {
			t.Errorf("%s as %s: ffmpeg was given %q, want %q", c.file, c.codec, args, c.want)
		}
	}
}
