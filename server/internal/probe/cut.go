package probe

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"io"
	"math"
	"os"
	"strconv"
	"strings"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// A file cut short: one that ends before its own header says (an interrupted copy, a
// download kept before it finished, a release cut short). Its header's length stood for
// it: a player played it to the last byte and then, at the end of the bytes, took the
// end for a dropped connection, and tried again for two minutes ("Lost connection", "Can't
// reach Roxy", "this video keeps failing") without ever counting it as ended; and it had
// seek previews made for the half that is not there. The probe now says such a file is
// incomplete and how far it plays (Result.Incomplete, PlayableMs). Kodi decides that a
// source ended by its bytes, not its clock; the server, which owns the file, can say it
// before anything plays.
//
// Matroska: the Segment's size runs past the end of the file; how far it plays is the
// last cluster's time and the last block in it. MP4: a top-level box runs past the end
// (the sample index, in a moov before it, says more than there is); how far it plays is
// the last sample of the video read whole, as ffmpeg reads it. A Matroska file of
// unknown size (written live) says nothing, and is taken as whole.

const (
	idTimecodeScale = 0x2AD7B1
	idTimestamp     = 0xE7
	idSimpleBlock   = 0xA3
	idBlockGroup    = 0xA0
	idBlock         = 0xA1
	idCRC32         = 0xBF
	idVoid          = 0xEC

	// cutTail is how much of a cut Matroska file's end is looked through, from its last
	// byte back, for its last cluster (a cluster is a few seconds: megabytes).
	cutTail = 64 << 20
	// cutChunk is how much of it is read at a time.
	cutChunk = 1 << 20
)

// cutFile says whether the file at path ends before its header says, and how far it plays
// (ms; 0 not known). Any other file, or one that cannot be read, is taken as whole.
func cutFile(ctx context.Context, ff *ffmpeg.FFmpeg, path, container string, durationMs int64) (incomplete bool, playableMs int64) {
	f, err := os.Open(path)
	if err != nil {
		return false, 0
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil || !fi.Mode().IsRegular() {
		return false, 0
	}
	switch container {
	case "mkv", "webm":
		return matroskaCut(f, fi.Size())
	case "mp4", "m4v", "mov":
		end, cut := mp4Cut(f, fi.Size())
		if !cut {
			return false, 0
		}
		return true, mp4Playable(ctx, ff, path, fi.Size(), end, durationMs)
	}
	return false, 0
}

// matroskaCut is cutFile for a Matroska file.
func matroskaCut(r io.ReaderAt, size int64) (incomplete bool, playableMs int64) {
	e := ebmlFile{r: r, size: size}
	id, data, n, err := e.header(0)
	if err != nil || id != idEBML || n == mkvUnknownSize {
		return false, 0
	}
	// The segment's own header, read without the check that it fits.
	off := data + n
	var segData, segSize int64 = -1, 0
	for i := 0; i < 4 && off < size; i++ {
		var buf [12]byte
		got, _ := r.ReadAt(buf[:], off)
		sid, idLen, sn, nLen, err := elementHeader(buf[:got])
		if err != nil {
			return false, 0
		}
		if sid == idSegment {
			segData, segSize = off+int64(idLen+nLen), sn
			break
		}
		if sn == mkvUnknownSize {
			return false, 0
		}
		off += int64(idLen+nLen) + sn
	}
	if segData < 0 || segSize == mkvUnknownSize || segSize <= size-segData {
		return false, 0
	}
	scale := matroskaTimecodeScale(e, segData, size)
	return true, lastClusterMs(r, size, segData, scale)
}

// matroskaTimecodeScale is the segment's TimecodeScale (ns a tick): the Info before the
// first cluster says it; 1 ms when it does not.
func matroskaTimecodeScale(e ebmlFile, segData, size int64) int64 {
	off := segData
	for i := 0; i < mkvMaxTopLevel && off < size; i++ {
		id, data, n, err := e.header(off)
		if err != nil || n == mkvUnknownSize || id == idCluster {
			break
		}
		if id == idInfo {
			b, err := e.read(data, n)
			if err != nil {
				break
			}
			scale := int64(0)
			_ = children(b, func(id uint32, v []byte) error {
				if id == idTimecodeScale {
					if u := ebmlUint(v); u > 0 && u < 1<<40 {
						scale = int64(u)
					}
				}
				return nil
			})
			if scale > 0 {
				return scale
			}
			break
		}
		off = data + n
	}
	return 1_000_000
}

// lastClusterMs is the time of the last block of the last cluster that is in the file
// (ms), found by looking back from the file's end; 0 when none is found.
func lastClusterMs(r io.ReaderAt, size, segData int64, scale int64) int64 {
	magic := []byte{0x1F, 0x43, 0xB6, 0x75}
	end := size
	for looked := int64(0); looked < cutTail && end > segData; {
		start := max(segData, end-cutChunk)
		buf := make([]byte, end-start+3) // three bytes into the chunk after, for an id across the border
		got, _ := r.ReadAt(buf, start)
		buf = buf[:got]
		for at := len(buf) - 4; at >= 0; at-- {
			if at = bytes.LastIndex(buf[:at+4], magic); at < 0 {
				break
			}
			if ms, ok := clusterEndMs(r, size, start+int64(at), scale); ok {
				return ms
			}
		}
		looked += end - start
		end = start
	}
	return 0
}

// clusterEndMs reads the cluster at off: its timestamp (its first child), and the latest
// block time among its blocks that are in the file. ok is false for what is no cluster.
func clusterEndMs(r io.ReaderAt, size, off, scale int64) (int64, bool) {
	var buf [12]byte
	got, _ := r.ReadAt(buf[:], off)
	id, idLen, n, nLen, err := elementHeader(buf[:got])
	if err != nil || id != idCluster {
		return 0, false
	}
	data := off + int64(idLen+nLen)
	end := size
	if n != mkvUnknownSize && data+n < size {
		end = data + n
	}
	// Its first child is its time, after a checksum (CRC-32: ffmpeg writes one first) or
	// a Void.
	at := data
	for i := 0; i < 3; i++ {
		got, _ = r.ReadAt(buf[:], at)
		cid, cIDLen, cn, cnLen, err := elementHeader(buf[:got])
		if err != nil || (cid != idCRC32 && cid != idVoid) || cn < 0 || cn > 64 {
			break
		}
		at += int64(cIDLen+cnLen) + cn
	}
	got, _ = r.ReadAt(buf[:], at)
	tid, tIDLen, tn, tnLen, err := elementHeader(buf[:got])
	if err != nil || tid != idTimestamp || tn < 1 || tn > 8 || int(tIDLen+tnLen)+int(tn) > got {
		return 0, false
	}
	ts := int64(ebmlUint(buf[tIDLen+tnLen : tIDLen+tnLen+int(tn)]))
	if ts < 0 || ts > 1<<50 {
		return 0, false
	}
	latest := int64(0)
	at += int64(tIDLen+tnLen) + tn
	for i := 0; i < 1<<16 && at < end; i++ {
		got, _ := r.ReadAt(buf[:], at)
		cid, cIDLen, cn, cnLen, err := elementHeader(buf[:got])
		if err != nil || cn == mkvUnknownSize {
			break
		}
		cdata := at + int64(cIDLen+cnLen)
		if cdata+cn > size {
			break // the block the file was cut in
		}
		switch cid {
		case idSimpleBlock:
			if rel, ok := blockTime(r, cdata); ok && rel > latest {
				latest = rel
			}
		case idBlockGroup:
			inner := make([]byte, min(cn, 64))
			if g, _ := r.ReadAt(inner, cdata); g > 0 {
				bid, bIDLen, _, bnLen, err := elementHeader(inner[:g])
				if err == nil && bid == idBlock {
					if rel, ok := blockTime(r, cdata+int64(bIDLen+bnLen)); ok && rel > latest {
						latest = rel
					}
				}
			}
		}
		at = cdata + cn
	}
	ms := math.Round(float64(ts+latest) * float64(scale) / 1e6)
	if ms < 0 || ms > 1e12 { // past thirty years: no time a cluster has
		return 0, false
	}
	return int64(ms), true
}

// blockTime reads a block's time relative to its cluster (after its track number).
func blockTime(r io.ReaderAt, off int64) (int64, bool) {
	var b [12]byte
	got, _ := r.ReadAt(b[:], off)
	if got < 3 {
		return 0, false
	}
	l := vintLen(b[0])
	if l == 0 || l+2 > got {
		return 0, false
	}
	return int64(int16(binary.BigEndian.Uint16(b[l : l+2]))), true
}

// mp4Cut says whether a top-level box of an MP4 runs past the file's end, and where the
// file would end by the boxes (end).
func mp4Cut(r io.ReaderAt, size int64) (end int64, cut bool) {
	off := int64(0)
	for i := 0; i < 1024 && off+8 <= size; i++ {
		var h [16]byte
		if _, err := r.ReadAt(h[:8], off); err != nil {
			return 0, false
		}
		n := int64(binary.BigEndian.Uint32(h[:4]))
		switch n {
		case 0:
			return 0, false // to the end of the file, whatever that is
		case 1:
			if _, err := r.ReadAt(h[8:16], off+8); err != nil {
				return 0, false
			}
			big := binary.BigEndian.Uint64(h[8:16])
			if big > 1<<62 {
				return 0, false
			}
			n = int64(big)
		}
		if n < 8 {
			return 0, false
		}
		if off+n > size {
			return off + n, true
		}
		off += n
	}
	return 0, false
}

// mp4Playable is how far an MP4 cut short plays (ms; 0 not known): the end of the last
// video sample ffmpeg reads whole, read from a little before where the bytes run out
// (the sample index is whole: the read goes straight there).
func mp4Playable(ctx context.Context, ff *ffmpeg.FFmpeg, path string, size, claimed, durationMs int64) int64 {
	if durationMs <= 0 || claimed <= 0 || ff == nil {
		return 0
	}
	from := float64(durationMs) / 1000 * float64(size) / float64(claimed)
	for _, back := range []float64{30, 300} {
		start := max(0, from-back)
		if ms, ok := lastWholePacketMs(ctx, ff, path, size, start); ok {
			return ms
		}
		if start == 0 {
			break
		}
	}
	return 0
}

// lastWholePacketMs reads the video's packets from start to where the file ends and gives
// the end of the last one whose bytes are all in it. ok is false when none read from start
// was (the read began past the end).
func lastWholePacketMs(ctx context.Context, ff *ffmpeg.FFmpeg, path string, size int64, start float64) (int64, bool) {
	out, err := ff.Probe(ctx, "-v", "quiet", "-print_format", "json", "-select_streams", "V:0",
		"-read_intervals", strconv.FormatFloat(start, 'f', 3, 64)+"%", "-show_entries", "packet=pts_time,duration_time,pos,size", "-i", path)
	if len(out) == 0 && err != nil {
		return 0, false
	}
	var raw struct {
		Packets []struct {
			PTS      string `json:"pts_time"`
			Duration string `json:"duration_time"`
			Pos      string `json:"pos"`
			Size     string `json:"size"`
		} `json:"packets"`
	}
	if json.Unmarshal(out, &raw) != nil {
		return 0, false
	}
	best, found := 0.0, false
	for _, p := range raw.Packets {
		pos, err1 := strconv.ParseInt(strings.TrimSpace(p.Pos), 10, 64)
		n, err2 := strconv.ParseInt(strings.TrimSpace(p.Size), 10, 64)
		pts, err3 := strconv.ParseFloat(strings.TrimSpace(p.PTS), 64)
		if err1 != nil || err2 != nil || err3 != nil || pos+n > size {
			continue
		}
		d, _ := strconv.ParseFloat(strings.TrimSpace(p.Duration), 64)
		if end := pts + d; end > best {
			best, found = end, true
		}
	}
	return int64(best * 1000), found
}
