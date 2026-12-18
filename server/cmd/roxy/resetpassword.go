package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"strings"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/store"
)

// roxy reset-password <account> [--stdin]
//
// A way back in for an account whose password is forgotten, the only admin's included.
// It runs on the server's own machine, beside the database (in a container:
// `docker exec -it -u roxy roxy roxy reset-password <account>`): being able to run it there
// is the proof of ownership, as reading the setup code from the log is. Nothing of it goes
// over the network, and the server offers no such thing to a request.
//
// The account gets a new password, made here and printed, or read from the first line
// of standard input with --stdin (so it appears nowhere but where it was typed or piped
// from), and is signed out of every device in the same transaction. A server that runs
// meanwhile stops taking those devices within ten seconds: it remembers who a token is
// for that long (auth/who.go), and the change was made by another process.

const resetUsage = "usage: roxy reset-password <account> [--stdin]"

// resetAlphabet: what a made password is written in. Lower-case letters and digits
// without the ones that look alike (l, o, 0, 1), easy to type on a phone or a remote; 32
// of them, so a random byte picks one evenly.
const resetAlphabet = "abcdefghijkmnpqrstuvwxyz23456789"

func resetPassword(dbPath string, args []string, stdin io.Reader, out io.Writer) error {
	name, fromStdin, err := resetArgs(args)
	if err != nil {
		return err
	}
	// Never a new database: Open would make one where the old one is missing (a data
	// folder not mounted), and the account would be "reset" in a database nobody uses.
	if _, err := os.Stat(dbPath); errors.Is(err, fs.ErrNotExist) {
		return fmt.Errorf("there is no database at %s (is ROXY_DATA_DIR the server's?)", dbPath)
	} else if err != nil {
		return err
	}
	pw := ""
	if fromStdin {
		if pw, err = passwordFrom(stdin); err != nil {
			return err
		}
	} else {
		pw = madePassword()
	}
	if err := auth.ValidateNewPassword(pw); err != nil {
		return err
	}
	ctx := context.Background()
	st, err := store.Open(dbPath)
	if err != nil {
		return err
	}
	defer st.Close()
	u, err := st.GetUserByName(ctx, name)
	if err != nil {
		return err
	}
	if u == nil {
		// Whoever can run this may see the names: the one forgotten may be the name too.
		users, err := st.ListUsers(ctx)
		if err != nil {
			return err
		}
		names := make([]string, 0, len(users))
		for _, u := range users {
			names = append(names, u.Name)
		}
		if len(names) == 0 {
			return fmt.Errorf("there is no account named %q: this server has no account yet (the setup code is in its log)", name)
		}
		return fmt.Errorf("there is no account named %q; the accounts are: %s", name, strings.Join(names, ", "))
	}
	hash, err := auth.HashPassword(pw)
	if err != nil {
		return err
	}
	// The new password and signing every device out are one transaction (no device kept).
	if err := st.ChangePassword(ctx, u.ID, hash, ""); err != nil {
		return err
	}
	if fromStdin {
		fmt.Fprintf(out, "The password of %s was changed.\n", u.Name)
	} else {
		fmt.Fprintf(out, "The new password of %s: %s\n", u.Name, pw)
	}
	fmt.Fprintf(out, "%s was signed out of every device; a running server stops taking them within ten seconds.\n", u.Name)
	if u.IsDisabled {
		fmt.Fprintf(out, "The account is disabled: it cannot sign in until an admin turns it on again.\n")
	}
	return nil
}

// resetArgs reads the account's name and whether the password comes from standard input.
func resetArgs(args []string) (name string, fromStdin bool, err error) {
	for _, a := range args {
		switch {
		case a == "--stdin":
			fromStdin = true
		case strings.HasPrefix(a, "-") || name != "":
			return "", false, errors.New(resetUsage)
		default:
			name = a
		}
	}
	if strings.TrimSpace(name) == "" {
		return "", false, errors.New(resetUsage)
	}
	return name, fromStdin, nil
}

// passwordFrom is the first line of r, without its line ending.
func passwordFrom(r io.Reader) (string, error) {
	line, err := bufio.NewReader(io.LimitReader(r, 4096)).ReadString('\n')
	if err != nil && !errors.Is(err, io.EOF) {
		return "", err
	}
	line = strings.TrimRight(line, "\r\n")
	if line == "" {
		return "", errors.New("--stdin: no password was read from standard input")
	}
	return line, nil
}

// madePassword is 20 random characters of resetAlphabet (100 bits), in groups of four.
func madePassword() string {
	b := make([]byte, 20)
	rand.Read(b) // (never fails: crypto/rand)
	var sb strings.Builder
	for i, c := range b {
		if i > 0 && i%4 == 0 {
			sb.WriteByte('-')
		}
		sb.WriteByte(resetAlphabet[c&31])
	}
	return sb.String()
}
