//go:build !windows

package main

import "errors"

// BDDM's PC app ships for Windows (DPAPI). On other systems (tests, Linux
// builds) the secret is kept as is in a file only the user can read (0600).
func protectSecret(b []byte) ([]byte, string, error) {
	return append([]byte(nil), b...), "plain", nil
}

func unprotectSecret(b []byte, label string) ([]byte, error) {
	if label != "plain" {
		return nil, errors.New("this pairing was saved on Windows")
	}
	return append([]byte(nil), b...), nil
}
