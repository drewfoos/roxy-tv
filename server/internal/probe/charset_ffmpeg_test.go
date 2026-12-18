package probe

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// The real ffmpeg, behind the fence as the server runs it, converts a SAMI file that is not
// UTF-8 with every line in it: one of Windows-1252, and the classic Korean one in CP949
// that names its language. Without the set named, ffmpeg dropped the lines (or failed:
// "Decode error rate exceeds maximum"). The fence lets in what converting a set needs.
func TestLegacySAMIConvertedByRealFFmpeg(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	base := t.TempDir()
	dir, data := filepath.Join(base, "media"), filepath.Join(base, "config")
	for _, d := range []string{dir, filepath.Join(data, "cache")} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	safefs.Init(data)
	fenced(t, ff, dir, data, filepath.Join(data, "cache"))
	files := map[string]struct{ body, want string }{
		"latin.smi": {"<SAMI>\n<BODY>\n<SYNC Start=1000><P Class=ENCC>Caf\xe9 \x93quoted\x94 don\x92t\n<SYNC Start=3000><P Class=ENCC>&nbsp;\n</BODY>\n</SAMI>\n",
			"Café “quoted” don’t"},
		"korean.smi": {"<SAMI>\n<HEAD>\n<STYLE TYPE=\"text/css\">\n<!--\n.KRCC { Name: Korean; lang: ko-KR; SAMIType: CC; }\n-->\n</STYLE>\n</HEAD>\n<BODY>\n" +
			"<SYNC Start=1000><P Class=KRCC>\xbe\xc8\xb3\xe7\xc7\xcf\xbc\xbc\xbf\xe4\n<SYNC Start=3000><P Class=KRCC>&nbsp;\n</BODY>\n</SAMI>\n", "안녕하세요"},
	}
	for name, f := range files {
		src := filepath.Join(dir, name)
		if err := os.WriteFile(src, []byte(f.body), 0o644); err != nil {
			t.Fatal(err)
		}
		dst := filepath.Join(data, "cache", "subtitles", "src", name+".srt")
		if err := EnsureTextSubtitle(ctx, ff, src, 0, "sami", dst); err != nil {
			t.Errorf("%s: %v", name, err)
			continue
		}
		if b, _ := os.ReadFile(dst); !strings.Contains(string(b), f.want) {
			t.Errorf("%s converted to %q, want %q in it", name, b, f.want)
		}
	}
}
