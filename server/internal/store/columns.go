package store

import (
	"encoding/json"
	"fmt"
	"strconv"
	"time"
)

// How the store's columns are read into Go values, said once (docs/DATABASE.md). A scan
// function hands these to Scan in place of the value itself:
//
//	r.Scan(&u.ID, text(&u.PasswordHash), flag(&u.IsAdmin), timeOf(&u.CreatedAt))
//
// in place of a sql.NullString, an int and a string declared beside it and worked into
// the value afterwards, at every one of the places a row is read. They read what SQLite
// hands the driver (nil, a text, a whole number, a real) and nothing else; each is a
// pointer in a struct, so handing one to Scan allocates nothing.

func textOf(src any, what string) (string, error) {
	switch v := src.(type) {
	case nil:
		return "", nil
	case string:
		return v, nil
	case []byte:
		return string(v), nil
	}
	return "", fmt.Errorf("store: a %T where %s was expected", src, what)
}

func intOf(src any, what string) (n int64, null bool, err error) {
	switch v := src.(type) {
	case nil:
		return 0, true, nil
	case int64:
		return v, false, nil
	case bool:
		if v {
			return 1, false, nil
		}
		return 0, false, nil
	}
	return 0, false, fmt.Errorf("store: a %T where %s was expected", src, what)
}

// text reads a text column into a string: "" for NULL.
func text(at *string) textCol { return textCol{at} }

type textCol struct{ at *string }

func (c textCol) Scan(src any) (err error) {
	*c.at, err = textOf(src, "a text")
	return err
}

// textOrNone reads a text column into a *string: nil for NULL (and a pointer to "" for
// an empty text, which is not the same thing).
func textOrNone(at **string) textOrNoneCol { return textOrNoneCol{at} }

type textOrNoneCol struct{ at **string }

func (c textOrNoneCol) Scan(src any) error {
	if src == nil {
		*c.at = nil
		return nil
	}
	s, err := textOf(src, "a text")
	*c.at = &s
	return err
}

// flag reads a column that holds 0 or 1 into a bool (NULL is false).
func flag(at *bool) flagCol { return flagCol{at} }

type flagCol struct{ at *bool }

func (c flagCol) Scan(src any) error {
	n, _, err := intOf(src, "0 or 1")
	*c.at = n == 1
	return err
}

// number reads a whole-number column into an int: 0 for NULL.
func number(at *int) numberCol { return numberCol{at} }

type numberCol struct{ at *int }

func (c numberCol) Scan(src any) error {
	n, _, err := intOf(src, "a whole number")
	if err == nil {
		err = fitsInt(n, strconv.IntSize)
	}
	*c.at = int(n)
	return err
}

// fitsInt: n can be held in an int of that many bits. (An int is 64 bits where the
// server is built today; on a 32-bit build a number past two thousand million would be
// cut to another number without a word.)
func fitsInt(n int64, bits int) error {
	if bits < 64 && (n >= 1<<(bits-1) || n < -(1<<(bits-1))) {
		return fmt.Errorf("store: the number %d does not fit an int of %d bits", n, bits)
	}
	return nil
}

// numberOrNone reads a whole-number column into an *int: nil for NULL.
func numberOrNone(at **int) numberOrNoneCol { return numberOrNoneCol{at} }

type numberOrNoneCol struct{ at **int }

func (c numberOrNoneCol) Scan(src any) error {
	n, null, err := intOf(src, "a whole number")
	if err == nil && !null {
		err = fitsInt(n, strconv.IntSize)
	}
	if null || err != nil {
		*c.at = nil
		return err
	}
	v := int(n)
	*c.at = &v
	return nil
}

// bigOrNone reads a whole-number column into an *int64: nil for NULL.
func bigOrNone(at **int64) bigOrNoneCol { return bigOrNoneCol{at} }

type bigOrNoneCol struct{ at **int64 }

func (c bigOrNoneCol) Scan(src any) error {
	n, null, err := intOf(src, "a whole number")
	if null || err != nil {
		*c.at = nil
		return err
	}
	*c.at = &n
	return nil
}

// realOrNone reads a real column into a *float64: nil for NULL.
func realOrNone(at **float64) realOrNoneCol { return realOrNoneCol{at} }

type realOrNoneCol struct{ at **float64 }

func (c realOrNoneCol) Scan(src any) error {
	switch v := src.(type) {
	case nil:
		*c.at = nil
	case float64:
		*c.at = &v
	case int64:
		f := float64(v)
		*c.at = &f
	default:
		return fmt.Errorf("store: a %T where a number was expected", src)
	}
	return nil
}

// timeOf reads a time kept as text (TimeFormat) into a time.Time: the zero time for NULL,
// ” and a text that is no time.
func timeOf(at *time.Time) timeCol { return timeCol{at} }

type timeCol struct{ at *time.Time }

func (c timeCol) Scan(src any) error {
	s, err := textOf(src, "a time")
	*c.at = ParseTime(s)
	return err
}

// timeOrNone reads such a time into a *time.Time: nil for NULL, ” and a text that is no
// time.
func timeOrNone(at **time.Time) timeOrNoneCol { return timeOrNoneCol{at} }

type timeOrNoneCol struct{ at **time.Time }

func (c timeOrNoneCol) Scan(src any) error {
	s, err := textOf(src, "a time")
	*c.at = nil
	if t := ParseTime(s); !t.IsZero() {
		*c.at = &t
	}
	return err
}

// list reads a list of texts kept as JSON in a text column into a []string: nil for NULL,
// ” and a text that is no such list (as the store has always read them: a list that
// cannot be read is no list, not an error of the whole row). No such list at all: a
// list of which only some entries are texts is not read as its texts with gaps.
func list(at *[]string) listCol { return listCol{at} }

type listCol struct{ at *[]string }

func (c listCol) Scan(src any) error {
	s, err := textOf(src, "a list")
	*c.at = nil
	if s != "" {
		if json.Unmarshal([]byte(s), c.at) != nil {
			*c.at = nil
		}
	}
	return err
}
