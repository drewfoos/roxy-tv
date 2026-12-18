package store

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"os"
)

// What the write-ahead log beside a database's file is.
//
// SQLite lays the log beside a database's file over that file at the next open, and
// does not ask whether the log is that file's: a file put back from a backup with the
// replaced database's log beside it is undone or damaged by it (restore.go). Of the two
// files alone, that cannot be told in every case: a log written on top of the database
// as it stood the moment before a backup was taken looks like the backup's own. What
// can be told is said for sure: a log whose pages are of another size, or one written
// before the file last changed, is not the file's. (Each first page SQLite puts in the
// log carries the file's change counter as the writer read it, plus one; a later run
// that writes it again counts on from the file. A file whose counter is past the log's
// newest is of a later run than the log.) Anything else is "a log lies beside it", for
// the doctor to say what that means.

// LogLook is what was found of the log beside a database's file.
type LogLook struct {
	Bytes  int64 // the log's size (0: none, or an empty one)
	Frames int   // the pages in it that a commit made whole, which the next open lays over the file
	// NotItsOwn says why the log cannot be the file's ("": it may be, as far as can be
	// told).
	NotItsOwn string
}

// walHeader and walFrameHeader are the sizes of SQLite's write-ahead log's header and of
// each frame's (its file format, sqlite.org/fileformat2.html, "The WAL File Format").
const (
	walHeader      = 32
	walFrameHeader = 24
)

// LogBeside reads the log beside the database at path (path + "-wal"), changing nothing.
func LogBeside(path string) (LogLook, error) {
	var look LogLook
	log, err := os.Open(path + "-wal")
	if err != nil {
		if os.IsNotExist(err) {
			return look, nil
		}
		return look, err
	}
	defer log.Close()
	info, err := log.Stat()
	if err != nil {
		return look, err
	}
	look.Bytes = info.Size()
	head := make([]byte, walHeader)
	if _, err := io.ReadFull(log, head); err != nil {
		return look, nil // (shorter than its header: nothing in it is laid over the file)
	}
	magic := binary.BigEndian.Uint32(head)
	if magic&^1 != 0x377f0682 {
		return look, nil // (not a log SQLite would read)
	}
	var order binary.ByteOrder = binary.LittleEndian
	if magic&1 == 1 {
		order = binary.BigEndian
	}
	pageSize := int(binary.BigEndian.Uint32(head[8:]))
	salt1, salt2 := binary.BigEndian.Uint32(head[16:]), binary.BigEndian.Uint32(head[20:])
	s0, s1 := walChecksum(order, head[:24], 0, 0)
	if s0 != binary.BigEndian.Uint32(head[24:]) || s1 != binary.BigEndian.Uint32(head[28:]) || pageSize < 512 || pageSize > 65536 || pageSize&(pageSize-1) != 0 {
		return look, nil // (a header SQLite would not take: the log is not read)
	}

	// The frames that are whole and committed, and the change counter in the newest
	// first page among them.
	frame := make([]byte, walFrameHeader+pageSize)
	frames, counter, haveCounter := 0, uint32(0), false
	pending, pendingCounter, pendingHave := 0, uint32(0), false
	for {
		if _, err := io.ReadFull(log, frame); err != nil {
			break
		}
		if binary.BigEndian.Uint32(frame[8:]) != salt1 || binary.BigEndian.Uint32(frame[12:]) != salt2 {
			break
		}
		c0, c1 := walChecksum(order, frame[:8], s0, s1)
		c0, c1 = walChecksum(order, frame[walFrameHeader:], c0, c1)
		if c0 != binary.BigEndian.Uint32(frame[16:]) || c1 != binary.BigEndian.Uint32(frame[20:]) {
			break
		}
		s0, s1 = c0, c1
		pending++
		if binary.BigEndian.Uint32(frame) == 1 {
			pendingCounter, pendingHave = binary.BigEndian.Uint32(frame[walFrameHeader+24:]), true
		}
		if binary.BigEndian.Uint32(frame[4:]) != 0 { // a commit
			frames += pending
			pending = 0
			if pendingHave {
				counter, haveCounter = pendingCounter, true
			}
			pendingHave = false
		}
	}
	look.Frames = frames
	if frames == 0 {
		return look, nil
	}

	// The file's own first page.
	db, err := os.Open(path)
	if err != nil {
		return look, nil
	}
	defer db.Close()
	first := make([]byte, 100)
	if _, err := io.ReadFull(db, first); err != nil || !bytes.HasPrefix(first, []byte("SQLite format 3\x00")) {
		return look, nil
	}
	filePage := int(binary.BigEndian.Uint16(first[16:]))
	if filePage == 1 {
		filePage = 65536
	}
	switch {
	case filePage != pageSize:
		look.NotItsOwn = fmt.Sprintf("its pages are of %d bytes and the database's of %d", pageSize, filePage)
	case haveCounter && int32(counter-binary.BigEndian.Uint32(first[24:])) < 0:
		look.NotItsOwn = "it was written before the database's file last changed: it is an older state's"
	}
	return look, nil
}

// walChecksum is the log's checksum of b (a multiple of 8 bytes) going on from s0, s1.
func walChecksum(order binary.ByteOrder, b []byte, s0, s1 uint32) (uint32, uint32) {
	for i := 0; i+8 <= len(b); i += 8 {
		s0 += order.Uint32(b[i:]) + s1
		s1 += order.Uint32(b[i+4:]) + s0
	}
	return s0, s1
}
