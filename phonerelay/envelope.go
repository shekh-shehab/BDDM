// Package phonerelay is the PC side of the BDDM phone-to-PC relay
// (items 61-64). It derives the channel id, access token and encryption key
// from the 32-byte pairing secret, seals/opens message envelopes, and talks
// to the relay Worker in ../relay. The wire format is specified in
// docs/PHONE-PC-RELAY.md; the Android side implements the same thing.
package phonerelay

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hkdf"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
)

// SecretSize is the length of the pairing secret shared by QR code.
const SecretSize = 32

// EnvelopeVersion is the first byte of every sealed message.
const EnvelopeVersion byte = 1

const (
	hkdfSalt    = "BDDM phone-PC relay v1"
	infoChannel = "bddm-relay-v1 channel"
	infoToken   = "bddm-relay-v1 token"
	infoEnc     = "bddm-relay-v1 aes-256-gcm"
	aadPrefix   = "bddm-relay-v1"
	nonceSize   = 12
	tagSize     = 16
)

// Boxes: the mailbox a message is addressed TO.
const (
	BoxPC    = "pc"
	BoxPhone = "phone"
)

var (
	ErrBadSecret   = errors.New("phonerelay: pairing secret must be 32 bytes")
	ErrBadEnvelope = errors.New("phonerelay: malformed envelope")
	ErrDecrypt     = errors.New("phonerelay: envelope failed authentication")
	ErrBadBox      = errors.New("phonerelay: box must be \"pc\" or \"phone\"")
)

var b64 = base64.RawURLEncoding

// Keys are everything derived from one pairing secret.
type Keys struct {
	Channel string   // 22-char base64url, goes in the URL
	Token   string   // 43-char base64url, Bearer token (never log it)
	Enc     [32]byte // AES-256-GCM key, never leaves the device
}

// NewSecret returns a fresh random pairing secret.
func NewSecret() ([]byte, error) {
	s := make([]byte, SecretSize)
	if _, err := io.ReadFull(rand.Reader, s); err != nil {
		return nil, err
	}
	return s, nil
}

// EncodeSecret / DecodeSecret convert the secret to/from the base64url text
// carried in the QR code.
func EncodeSecret(s []byte) string { return b64.EncodeToString(s) }

func DecodeSecret(text string) ([]byte, error) {
	s, err := b64.DecodeString(text)
	if err != nil || len(s) != SecretSize {
		return nil, ErrBadSecret
	}
	return s, nil
}

// DeriveKeys runs HKDF-SHA256 over the pairing secret.
func DeriveKeys(secret []byte) (Keys, error) {
	var k Keys
	if len(secret) != SecretSize {
		return k, ErrBadSecret
	}
	ch, err := hkdf.Key(sha256.New, secret, []byte(hkdfSalt), infoChannel, 16)
	if err != nil {
		return k, err
	}
	tok, err := hkdf.Key(sha256.New, secret, []byte(hkdfSalt), infoToken, 32)
	if err != nil {
		return k, err
	}
	enc, err := hkdf.Key(sha256.New, secret, []byte(hkdfSalt), infoEnc, 32)
	if err != nil {
		return k, err
	}
	k.Channel = b64.EncodeToString(ch)
	k.Token = b64.EncodeToString(tok)
	copy(k.Enc[:], enc)
	return k, nil
}

// String hides the token and key so Keys can never leak through a log line.
func (k Keys) String() string { return fmt.Sprintf("phonerelay.Keys{Channel:%s}", k.Channel) }

// GoString does the same for %#v.
func (k Keys) GoString() string { return k.String() }

func aad(channel, box string) []byte {
	return []byte(aadPrefix + "\x00" + channel + "\x00" + box)
}

func validBox(box string) bool { return box == BoxPC || box == BoxPhone }

func (k Keys) gcm() (cipher.AEAD, error) {
	block, err := aes.NewCipher(k.Enc[:])
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(block)
}

// Seal encrypts plaintext for the given mailbox with a random nonce.
func (k Keys) Seal(box string, plaintext []byte) ([]byte, error) {
	nonce := make([]byte, nonceSize)
	if _, err := io.ReadFull(rand.Reader, nonce); err != nil {
		return nil, err
	}
	return k.sealWithNonce(box, nonce, plaintext)
}

func (k Keys) sealWithNonce(box string, nonce, plaintext []byte) ([]byte, error) {
	if !validBox(box) {
		return nil, ErrBadBox
	}
	g, err := k.gcm()
	if err != nil {
		return nil, err
	}
	out := make([]byte, 0, 1+nonceSize+len(plaintext)+tagSize)
	out = append(out, EnvelopeVersion)
	out = append(out, nonce...)
	return g.Seal(out, nonce, plaintext, aad(k.Channel, box)), nil
}

// Open authenticates and decrypts an envelope addressed to box.
func (k Keys) Open(box string, env []byte) ([]byte, error) {
	if !validBox(box) {
		return nil, ErrBadBox
	}
	if len(env) < 1+nonceSize+tagSize || env[0] != EnvelopeVersion {
		return nil, ErrBadEnvelope
	}
	g, err := k.gcm()
	if err != nil {
		return nil, err
	}
	pt, err := g.Open(nil, env[1:1+nonceSize], env[1+nonceSize:], aad(k.Channel, box))
	if err != nil {
		return nil, ErrDecrypt
	}
	return pt, nil
}
