package library

import (
	"testing"
)

// Japanese and Chinese releases and hand-named folders: "第2期", "第二季", "第２期" (full-width
// digits), "【Grp】" brackets, "第02話" / "第02集" for an episode. Only "第N季", "シーズンN" and
// "시즌 N" with ASCII digits were read. Full-width letters and digits are read as ASCII for
// the numbers alone: a title keeps what it was written with.
func TestCJKSeasonAndEpisodeWords(t *testing.T) {
	for dir, want := range map[string]int{
		"第2期": 2, "第２期": 2, "シーズン２": 2, "Ｓｅａｓｏｎ １": 1, "第二季": 2, "第十二期": 12, "第二十季": 20, "第十季": 10,
		"第2季": 2, "シーズン2": 2, "시즌 2": 2, "Season 03": 3,
	} {
		if n, ok := ParseSeasonDir(dir); !ok || n != want {
			t.Errorf("season folder %q: %d %v, want %d", dir, n, ok, want)
		}
	}
	for _, dir := range []string{"第期", "第二十一季", "期間限定"} {
		if n, ok := ParseSeasonDir(dir); ok {
			t.Errorf("%q read as season %d", dir, n)
		}
	}
	for name, want := range map[string][2]int{ // {episode, absolute}
		"【Grp】Show - 01 【1080p】.mkv":  {0, 1},
		"Show - ０１.mkv":               {0, 1},
		"Show 第02話.mkv":               {2, 0},
		"Show 第 3 集 [1080p].mkv":      {3, 0},
		"Show 第１２話.mkv":               {12, 0},
		"Show S01E01.mkv":             {1, 0},
		"[Grp] Show - 05 [1080p].mkv": {0, 5},
	} {
		p := ParseEpisodeFile(name)
		if num(p.Episode) != want[0] || num(p.Absolute) != want[1] {
			t.Errorf("%s: episode %v absolute %v, want %v", name, deref(p.Episode), deref(p.Absolute), want)
		}
	}
	if n, ok := ParseWeakEpisode("【Grp】Show【07】【1080p】"); !ok || n != 7 {
		t.Errorf("a number in its own brackets: %d %v", n, ok)
	}
	// The numbers only: the name's title keeps its own letters.
	if p := ParseEpisodeFile("ＡＢＣ Show - ０１.mkv"); p.CleanTitle != "ＡＢＣ Show - ０１" && p.CleanTitle != "ＡＢＣ Show" {
		t.Errorf("the title became %q", p.CleanTitle)
	}
}
