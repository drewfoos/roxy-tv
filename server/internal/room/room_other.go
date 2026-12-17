//go:build !unix

package room

func freeIn(string) (int64, bool) { return 0, false }
