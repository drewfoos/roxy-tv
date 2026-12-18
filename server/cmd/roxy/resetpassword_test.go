package main

import (
	"bytes"
	"context"
	"log/slog"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// aServerWithAccounts makes a database with two accounts, each signed in on two devices,
// closed; it says where it is.
func aServerWithAccounts(t *testing.T) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "roxy.db")
	st, err := store.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	ctx := context.Background()
	// (A cheap hash: what is looked at is that it is replaced.)
	for _, u := range []*model.User{
		{ID: "u-admin", Name: "Drew", PasswordHash: "$2a$04$forgottenforgottenforgottenforgottenforgottenforgo", IsAdmin: true},
		{ID: "u-other", Name: "coffee", PasswordHash: "$2a$04$keptkeptkeptkeptkeptkeptkeptkeptkeptkeptkeptkeptkep"},
	} {
		if err := st.CreateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
		for _, d := range []string{"phone", "tv"} {
			if err := st.CreateDevice(ctx, &model.Device{ID: u.ID + "-" + d, UserID: u.ID, Name: d, TokenHash: u.ID + d}); err != nil {
				t.Fatal(err)
			}
		}
	}
	return path
}

// accountNow reads an account and how many devices it is signed in on.
func accountNow(t *testing.T, path, id string) (*model.User, int) {
	t.Helper()
	st, err := store.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	ctx := context.Background()
	u, err := st.GetUser(ctx, id)
	if err != nil || u == nil {
		t.Fatalf("account %s: %v", id, err)
	}
	devices, err := st.ListDevices(ctx, id)
	if err != nil {
		t.Fatal(err)
	}
	return u, len(devices)
}

// A sole admin who forgot the password had no way back in but writing a bcrypt hash into
// the database by hand. On the server's machine, `roxy reset-password <account>` gives the
// account a new password (made and printed, or read from standard input), signs it out of
// every device, and leaves every other account as it was.
func TestResetPasswordOnTheServersMachine(t *testing.T) {
	path := aServerWithAccounts(t)
	otherBefore, _ := accountNow(t, path, "u-other")

	// Made and printed; the name in any case.
	var out bytes.Buffer
	if err := resetPassword(path, []string{"drew"}, strings.NewReader(""), &out); err != nil {
		t.Fatalf("reset: %v\n%s", err, out.String())
	}
	m := regexp.MustCompile(`The new password of Drew: (\S+)`).FindStringSubmatch(out.String())
	if m == nil {
		t.Fatalf("no new password was printed: %q", out.String())
	}
	made := m[1]
	if err := auth.ValidateNewPassword(made); err != nil {
		t.Errorf("the made password %q is not one the server takes: %v", made, err)
	}
	u, devices := accountNow(t, path, "u-admin")
	if !auth.CheckPassword(u.PasswordHash, made) {
		t.Error("the printed password does not sign the account in")
	}
	if devices != 0 {
		t.Errorf("the account is still signed in on %d devices", devices)
	}
	if !u.IsAdmin || u.IsDisabled {
		t.Errorf("the account changed beyond its password: admin %v, disabled %v", u.IsAdmin, u.IsDisabled)
	}
	other, otherDevices := accountNow(t, path, "u-other")
	if other.PasswordHash != otherBefore.PasswordHash || otherDevices != 2 {
		t.Errorf("another account was touched: hash changed %v, %d devices", other.PasswordHash != otherBefore.PasswordHash, otherDevices)
	}

	// Read from standard input: the password is not printed.
	out.Reset()
	if err := resetPassword(path, []string{"--stdin", "Drew"}, strings.NewReader("a new one, typed\r\n"), &out); err != nil {
		t.Fatalf("reset from standard input: %v", err)
	}
	if strings.Contains(out.String(), "a new one, typed") {
		t.Errorf("a password read from standard input was printed: %q", out.String())
	}
	if u, _ := accountNow(t, path, "u-admin"); !auth.CheckPassword(u.PasswordHash, "a new one, typed") || auth.CheckPassword(u.PasswordHash, made) {
		t.Error("the password from standard input is not the account's")
	}
	// Two made passwords are not the same.
	if a, b := madePassword(), madePassword(); a == b {
		t.Errorf("two made passwords are the same: %s", a)
	}
}

// What is refused changes nothing: an account that does not exist (the names are said: the
// name may be what was forgotten), a password the server would not take, no database
// where the server keeps it (none is made), and a command that is not understood.
func TestResetPasswordRefusesAndChangesNothing(t *testing.T) {
	path := aServerWithAccounts(t)
	var out bytes.Buffer
	err := resetPassword(path, []string{"nobody"}, strings.NewReader(""), &out)
	if err == nil || !strings.Contains(err.Error(), "coffee, Drew") {
		t.Errorf("an unknown account: %v", err)
	}
	if err := resetPassword(path, []string{"Drew", "--stdin"}, strings.NewReader("short\n"), &out); err == nil {
		t.Error("a password of five letters was taken")
	}
	if err := resetPassword(path, []string{"Drew", "--stdin"}, strings.NewReader(""), &out); err == nil {
		t.Error("nothing on standard input was taken for a password")
	}
	for _, args := range [][]string{nil, {"--stdin"}, {"Drew", "coffee"}, {"Drew", "--force"}} {
		if err := resetPassword(path, args, strings.NewReader("long enough password\n"), &out); err == nil {
			t.Errorf("%q was taken", args)
		}
	}
	if u, devices := accountNow(t, path, "u-admin"); devices != 2 || !strings.HasPrefix(u.PasswordHash, "$2a$04$forgotten") {
		t.Errorf("a refusal changed the account: %d devices, hash %q", devices, u.PasswordHash)
	}

	missing := filepath.Join(t.TempDir(), "roxy.db")
	if err := resetPassword(missing, []string{"Drew"}, strings.NewReader(""), &out); err == nil {
		t.Error("no database, and yet a reset")
	}
	if _, err := os.Stat(missing); !os.IsNotExist(err) {
		t.Errorf("a database was made where there was none: %v", err)
	}
}

// `roxy reset-password` is a command of its own, run before anything of the server's: no
// ffmpeg is looked for (the machine may have none), nothing is scanned or served.
func TestResetPasswordIsACommand(t *testing.T) {
	path := aServerWithAccounts(t)
	t.Setenv("ROXY_DATA_DIR", filepath.Dir(path))
	t.Setenv("ROXY_FFMPEG_PATH", filepath.Join(t.TempDir(), "no-ffmpeg-here"))
	was := slog.Default()
	t.Cleanup(func() { slog.SetDefault(was) })
	if err := run([]string{"reset-password", "Drew"}); err != nil {
		t.Fatalf("roxy reset-password Drew: %v", err)
	}
	if u, devices := accountNow(t, path, "u-admin"); devices != 0 || strings.HasPrefix(u.PasswordHash, "$2a$04$forgotten") {
		t.Errorf("the command left the account as it was: %d devices", devices)
	}
}
