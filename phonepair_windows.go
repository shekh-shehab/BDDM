//go:build windows

package main

import (
	"errors"
	"unsafe"

	"golang.org/x/sys/windows"
)

const cryptUIForbidden = 0x1 // CRYPTPROTECT_UI_FORBIDDEN

// protectSecret wraps the pairing secret with Windows DPAPI: only this
// Windows user on this PC can unwrap it.
func protectSecret(b []byte) ([]byte, string, error) {
	in := windows.DataBlob{Size: uint32(len(b)), Data: &b[0]}
	var out windows.DataBlob
	if err := windows.CryptProtectData(&in, nil, nil, 0, nil, cryptUIForbidden, &out); err != nil {
		return nil, "", err
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(out.Data)))
	return append([]byte(nil), unsafe.Slice(out.Data, out.Size)...), "dpapi", nil
}

func unprotectSecret(b []byte, label string) ([]byte, error) {
	if label != "dpapi" {
		return nil, errors.New("unknown protection")
	}
	if len(b) == 0 {
		return nil, errors.New("empty secret")
	}
	in := windows.DataBlob{Size: uint32(len(b)), Data: &b[0]}
	var out windows.DataBlob
	if err := windows.CryptUnprotectData(&in, nil, nil, 0, nil, cryptUIForbidden, &out); err != nil {
		return nil, err
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(out.Data)))
	return append([]byte(nil), unsafe.Slice(out.Data, out.Size)...), nil
}
