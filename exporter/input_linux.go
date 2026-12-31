//go:build linux

package main

import (
	"errors"
	"io"
	"os"
	"syscall"
)

// Use an anchored directory descriptor and reject symlinks, hard links and pipes.
func readFile(dir *os.File, name string) ([]byte, error) {
	fd, err := syscall.Openat(int(dir.Fd()), name, syscall.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_CLOEXEC|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, err
	}
	f := os.NewFile(uintptr(fd), name)
	defer f.Close()
	var stat syscall.Stat_t
	if syscall.Fstat(fd, &stat) != nil || stat.Mode&syscall.S_IFMT != syscall.S_IFREG || stat.Nlink != 1 || stat.Size > maxHeartbeat {
		return nil, errors.New("not a single small regular file")
	}
	return io.ReadAll(io.LimitReader(f, maxHeartbeat+1))
}
