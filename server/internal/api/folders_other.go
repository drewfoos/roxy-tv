//go:build !linux

package api

// kernelFilesystem: only Linux has them where a folder of media could be picked.
func kernelFilesystem(string) string { return "" }
