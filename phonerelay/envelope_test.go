package phonerelay

import (
	"bytes"
	"encoding/hex"
	"fmt"
	"strings"
	"testing"
)

// Fixed vectors, also listed in docs/PHONE-PC-RELAY.md so the Kotlin side
// can check itself against the same numbers. Cross-checked with WebCrypto.
const (
	vecSecret  = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8" // bytes 0x00..0x1f
	vecChannel = "HY5ZqJKvTzDY_uBJzw103Q"
	vecToken   = "yMKXBgLk7rfN_9h3Xm0dx2QHZe8U8fQZrpb033-1ZfM"
	vecEncKey  = "7baf15363cf6974229612a628792141b89b755ab7f1be4756576e1610f23de3c"
	vecNonce   = "a0a1a2a3a4a5a6a7a8a9aaab"
	vecPlain   = `{"v":1,"id":"test","type":"link","sentAt":0,"url":"https://example.com/file.zip"}`
	vecEnvPC   = "01a0a1a2a3a4a5a6a7a8a9aaab4f5bae8fd1ad21ced3b183e20a3878f1f11c3eff6f6f3ef523cc64a1d78816c3e85d8076179e74790a2be6db96e9372be4db78008282b0c66c6f9b1e3dc20db49727c0c7f07c0e20126866abfb1a2178cf57ebe0440c6d18f9db6e07003a9d4314"
)

func vecKeys(t *testing.T) Keys {
	t.Helper()
	s, err := DecodeSecret(vecSecret)
	if err != nil {
		t.Fatal(err)
	}
	k, err := DeriveKeys(s)
	if err != nil {
		t.Fatal(err)
	}
	return k
}

func TestDeriveKeysVector(t *testing.T) {
	k := vecKeys(t)
	if k.Channel != vecChannel {
		t.Errorf("channel = %s", k.Channel)
	}
	if k.Token != vecToken {
		t.Error("token mismatch")
	}
	if hex.EncodeToString(k.Enc[:]) != vecEncKey {
		t.Error("enc key mismatch")
	}
}

func TestSealVector(t *testing.T) {
	k := vecKeys(t)
	n, _ := hex.DecodeString(vecNonce)
	env, err := k.sealWithNonce(BoxPC, n, []byte(vecPlain))
	if err != nil {
		t.Fatal(err)
	}
	if hex.EncodeToString(env) != vecEnvPC {
		t.Fatalf("envelope = %x", env)
	}
	want, _ := hex.DecodeString(vecEnvPC)
	pt, err := k.Open(BoxPC, want)
	if err != nil || string(pt) != vecPlain {
		t.Fatalf("open: %v %q", err, pt)
	}
}

func TestRoundTripRandomNonce(t *testing.T) {
	k := vecKeys(t)
	a, _ := k.Seal(BoxPhone, []byte("hello"))
	b, _ := k.Seal(BoxPhone, []byte("hello"))
	if bytes.Equal(a, b) {
		t.Fatal("two seals of the same text must differ (random nonce)")
	}
	pt, err := k.Open(BoxPhone, a)
	if err != nil || string(pt) != "hello" {
		t.Fatal(err)
	}
}

func TestOpenRejects(t *testing.T) {
	k := vecKeys(t)
	env, _ := hex.DecodeString(vecEnvPC)

	if _, err := k.Open(BoxPhone, env); err != ErrDecrypt {
		t.Errorf("wrong box: %v", err) // AAD binds the mailbox
	}
	other, _ := NewSecret()
	k2, _ := DeriveKeys(other)
	if _, err := k2.Open(BoxPC, env); err != ErrDecrypt {
		t.Errorf("wrong key: %v", err)
	}
	for i := range env {
		bad := bytes.Clone(env)
		bad[i] ^= 0x01
		if _, err := k.Open(BoxPC, bad); err == nil {
			t.Fatalf("flipped byte %d accepted", i)
		}
	}
	if _, err := k.Open(BoxPC, env[:20]); err != ErrBadEnvelope {
		t.Errorf("short: %v", err)
	}
	if _, err := k.Seal("laptop", nil); err != ErrBadBox {
		t.Errorf("bad box: %v", err)
	}
}

func TestSecretCodec(t *testing.T) {
	if _, err := DeriveKeys(make([]byte, 16)); err != ErrBadSecret {
		t.Error("short secret accepted")
	}
	if _, err := DecodeSecret("abc"); err != ErrBadSecret {
		t.Error("bad text accepted")
	}
	s, _ := NewSecret()
	back, err := DecodeSecret(EncodeSecret(s))
	if err != nil || !bytes.Equal(s, back) {
		t.Fatal("codec round trip")
	}
}

func TestKeysNeverPrintSecrets(t *testing.T) {
	k := vecKeys(t)
	for _, s := range []string{fmt.Sprint(k), fmt.Sprintf("%v", k), fmt.Sprintf("%+v", k), fmt.Sprintf("%#v", k), k.String()} {
		if strings.Contains(s, k.Token) || strings.Contains(s, vecEncKey) {
			t.Fatalf("secret leaked in %q", s)
		}
	}
}

func TestPayload(t *testing.T) {
	p := NewLink("https://example.com/a.zip")
	b, err := p.Marshal()
	if err != nil {
		t.Fatal(err)
	}
	q, err := ParsePayload(append(b[:len(b)-1], []byte(`,"future":true}`)...))
	if err != nil || q.URL != p.URL || q.ID != p.ID || q.Type != "link" || q.V != 1 {
		t.Fatalf("%v %+v", err, q)
	}
	if _, err := (Payload{}).Marshal(); err == nil {
		t.Fatal("empty payload accepted")
	}
}
