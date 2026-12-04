package tlsaia

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/asn1"
	"encoding/pem"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

type ca struct {
	cert *x509.Certificate
	key  *ecdsa.PrivateKey
}

var serial int64

func newSerial() *big.Int {
	return big.NewInt(atomic.AddInt64(&serial, 1))
}

func makeCA(t *testing.T, cn string, parent *ca, aia []string) *ca {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{
		SerialNumber:          newSerial(),
		Subject:               pkix.Name{CommonName: cn},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(24 * time.Hour),
		IsCA:                  true,
		BasicConstraintsValid: true,
		KeyUsage:              x509.KeyUsageCertSign | x509.KeyUsageCRLSign,
		IssuingCertificateURL: aia,
	}
	signer, signerKey := tmpl, key
	if parent != nil {
		signer, signerKey = parent.cert, parent.key
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, signer, &key.PublicKey, signerKey)
	if err != nil {
		t.Fatal(err)
	}
	c, _ := x509.ParseCertificate(der)
	return &ca{cert: c, key: key}
}

func makeLeaf(t *testing.T, cn string, issuer *ca, dns []string, ips []net.IP, aia []string) tls.Certificate {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{
		SerialNumber:          newSerial(),
		Subject:               pkix.Name{CommonName: cn},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(24 * time.Hour),
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		DNSNames:              dns,
		IPAddresses:           ips,
		IssuingCertificateURL: aia,
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, issuer.cert, &key.PublicKey, issuer.key)
	if err != nil {
		t.Fatal(err)
	}
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}
}

// aiaServer serves certificates over plain HTTP, like a CA's crt. host.
type aiaServer struct {
	srv   *httptest.Server
	hits  int64
	files map[string][]byte
}

func newAIAServer(t *testing.T) *aiaServer {
	a := &aiaServer{files: map[string][]byte{}}
	a.srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		atomic.AddInt64(&a.hits, 1)
		b, ok := a.files[r.URL.Path]
		if !ok {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "application/pkix-cert")
		w.Write(b)
	}))
	t.Cleanup(a.srv.Close)
	return a
}

func (a *aiaServer) url(path string) string { return a.srv.URL + path }

// pkcs7CertsOnly builds a minimal PKCS#7 signedData "certs-only" blob.
func pkcs7CertsOnly(certs ...[]byte) []byte {
	var all []byte
	for _, c := range certs {
		all = append(all, c...)
	}
	sd := struct {
		Version          int
		DigestAlgorithms []asn1.RawValue `asn1:"set"`
		ContentInfo      contentInfo
		Certificates     asn1.RawValue   `asn1:"optional,tag:0"`
		SignerInfos      []asn1.RawValue `asn1:"set"`
	}{
		Version: 1,
		ContentInfo: contentInfo{
			ContentType: asn1.ObjectIdentifier{1, 2, 840, 113549, 1, 7, 1},
		},
		Certificates: asn1.RawValue{Class: 2, Tag: 0, IsCompound: true, Bytes: all},
	}
	sdBytes, err := asn1.Marshal(sd)
	if err != nil {
		panic(err)
	}
	ci := contentInfo{
		ContentType: oidSignedData,
		Content:     asn1.RawValue{Class: 2, Tag: 0, IsCompound: true, Bytes: sdBytes},
	}
	out, err := asn1.Marshal(ci)
	if err != nil {
		panic(err)
	}
	return out
}

func newTLSServer(t *testing.T, cert tls.Certificate) *httptest.Server {
	t.Helper()
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, "hello")
	}))
	srv.TLS = &tls.Config{Certificates: []tls.Certificate{cert}}
	srv.StartTLS()
	t.Cleanup(srv.Close)
	return srv
}

var loopback = []net.IP{net.ParseIP("127.0.0.1"), net.ParseIP("::1")}

func pool(certs ...*x509.Certificate) *x509.CertPool {
	p := x509.NewCertPool()
	for _, c := range certs {
		p.AddCert(c)
	}
	return p
}

// clientFor returns a client whose transport uses the wrapper and trusts roots.
func clientFor(roots *x509.CertPool) (*http.Client, *Wrapper) {
	base := &http.Transport{TLSClientConfig: &tls.Config{RootCAs: roots}}
	w := Wrap(base)
	return &http.Client{Transport: w, Timeout: 20 * time.Second}, w
}

func get(c *http.Client, u string) (string, error) {
	resp, err := c.Get(u)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return string(b), nil
}

func TestMissingIntermediateFetchedViaAIA(t *testing.T) {
	root := makeCA(t, "Test Root", nil, nil)
	aia := newAIAServer(t)
	inter := makeCA(t, "Test Intermediate", root, nil)
	aia.files["/inter.crt"] = inter.cert.Raw
	leaf := makeLeaf(t, "localhost", inter, []string{"localhost"}, loopback, []string{aia.url("/inter.crt")})
	srv := newTLSServer(t, leaf) // only the leaf is sent

	// Without the wrapper it fails.
	plain := &http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{RootCAs: pool(root.cert)}}}
	if _, err := get(plain, srv.URL); err == nil || !strings.Contains(err.Error(), "unknown authority") {
		t.Fatalf("plain client: want unknown authority, got %v", err)
	}

	c, w := clientFor(pool(root.cert))
	body, err := get(c, srv.URL)
	if err != nil {
		t.Fatalf("wrapped client: %v", err)
	}
	if body != "hello" {
		t.Fatalf("body = %q", body)
	}
	if n := atomic.LoadInt64(&aia.hits); n != 1 {
		t.Fatalf("AIA downloads = %d, want 1", n)
	}
	// Next connections use the cached intermediate and the fallback directly.
	for i := 0; i < 3; i++ {
		c.CloseIdleConnections()
		if _, err := get(c, srv.URL); err != nil {
			t.Fatalf("repeat %d: %v", i, err)
		}
	}
	if n := atomic.LoadInt64(&aia.hits); n != 1 {
		t.Fatalf("AIA downloads after repeats = %d, want 1 (cached)", n)
	}
	_ = w
}

func TestMissingIntermediatePKCS7(t *testing.T) {
	root := makeCA(t, "Test Root", nil, nil)
	aia := newAIAServer(t)
	inter := makeCA(t, "Test Intermediate", root, nil)
	aia.files["/inter.p7c"] = pkcs7CertsOnly(inter.cert.Raw)
	leaf := makeLeaf(t, "localhost", inter, []string{"localhost"}, loopback, []string{aia.url("/inter.p7c")})
	srv := newTLSServer(t, leaf)

	c, _ := clientFor(pool(root.cert))
	if _, err := get(c, srv.URL); err != nil {
		t.Fatalf("wrapped client: %v", err)
	}
}

func TestCrossSignedRootViaSecondAIALevel(t *testing.T) {
	// Old root (trusted) -> cross-signed "new root" -> intermediate -> leaf.
	oldRoot := makeCA(t, "Old Trusted Root", nil, nil)
	aia := newAIAServer(t)
	newRoot := makeCA(t, "New Root", oldRoot, nil) // cross-signed by old root
	aia.files["/newroot.p7c"] = pkcs7CertsOnly(newRoot.cert.Raw)
	inter := makeCA(t, "Test Intermediate", newRoot, []string{aia.url("/newroot.p7c")})
	aia.files["/inter.crt"] = inter.cert.Raw
	leaf := makeLeaf(t, "localhost", inter, []string{"localhost"}, loopback, []string{aia.url("/inter.crt")})
	srv := newTLSServer(t, leaf)

	c, _ := clientFor(pool(oldRoot.cert))
	if _, err := get(c, srv.URL); err != nil {
		t.Fatalf("wrapped client: %v", err)
	}
}

func TestBadChainStillFails(t *testing.T) {
	root := makeCA(t, "Test Root", nil, nil)
	other := makeCA(t, "Unrelated CA", nil, nil)
	aia := newAIAServer(t)
	// The AIA address serves a certificate that did not issue the leaf.
	aia.files["/wrong.crt"] = other.cert.Raw
	inter := makeCA(t, "Test Intermediate", root, nil)
	leaf := makeLeaf(t, "localhost", inter, []string{"localhost"}, loopback, []string{aia.url("/wrong.crt")})
	srv := newTLSServer(t, leaf)

	c, _ := clientFor(pool(root.cert))
	if _, err := get(c, srv.URL); err == nil {
		t.Fatal("bad chain was accepted")
	} else if !strings.Contains(err.Error(), "unknown authority") {
		t.Fatalf("want unknown authority, got %v", err)
	}
}

func TestWrongHostnameStillFails(t *testing.T) {
	root := makeCA(t, "Test Root", nil, nil)
	aia := newAIAServer(t)
	inter := makeCA(t, "Test Intermediate", root, nil)
	aia.files["/inter.crt"] = inter.cert.Raw
	leaf := makeLeaf(t, "other.example", inter, []string{"other.example"}, nil, []string{aia.url("/inter.crt")})
	srv := newTLSServer(t, leaf)

	// httptest server URL is https://127.0.0.1:port, not other.example.
	c, _ := clientFor(pool(root.cert))
	if _, err := get(c, srv.URL); err == nil {
		t.Fatal("wrong host name was accepted")
	}

	// Same with a host name in the URL.
	host := strings.Replace(srv.URL, "127.0.0.1", "localhost", 1)
	if host == srv.URL {
		t.Skip("server not on 127.0.0.1")
	}
	if _, err := get(c, host); err == nil {
		t.Fatal("wrong host name (localhost) was accepted")
	} else if !strings.Contains(err.Error(), "certificate") {
		t.Fatalf("unexpected error: %v", err)
	}
}

func TestUntrustedRootStillFails(t *testing.T) {
	root := makeCA(t, "Test Root", nil, nil)
	trusted := makeCA(t, "Some Other Root", nil, nil)
	aia := newAIAServer(t)
	inter := makeCA(t, "Test Intermediate", root, nil)
	// AIA also offers the untrusted root itself: still must not be trusted.
	aia.files["/inter.crt"] = inter.cert.Raw
	aia.files["/root.crt"] = root.cert.Raw
	inter.cert.IssuingCertificateURL = nil
	leaf := makeLeaf(t, "localhost", inter, []string{"localhost"}, loopback, []string{aia.url("/inter.crt"), aia.url("/root.crt")})
	srv := newTLSServer(t, leaf)

	c, _ := clientFor(pool(trusted.cert))
	if _, err := get(c, srv.URL); err == nil {
		t.Fatal("chain to an untrusted root was accepted")
	}
}

func TestCompleteChainUnchanged(t *testing.T) {
	root := makeCA(t, "Test Root", nil, nil)
	aia := newAIAServer(t)
	inter := makeCA(t, "Test Intermediate", root, nil)
	leaf := makeLeaf(t, "127.0.0.1", inter, nil, []net.IP{net.ParseIP("127.0.0.1")}, []string{aia.url("/inter.crt")})
	leaf.Certificate = append(leaf.Certificate, inter.cert.Raw) // full chain
	srv := newTLSServer(t, leaf)

	c, _ := clientFor(pool(root.cert))
	if _, err := get(c, srv.URL); err != nil {
		t.Fatalf("full chain failed: %v", err)
	}
	if n := atomic.LoadInt64(&aia.hits); n != 0 {
		t.Fatalf("AIA downloads = %d, want 0", n)
	}
}

func TestParsePKCS7Real(t *testing.T) {
	// Built locally.
	root := makeCA(t, "R", nil, nil)
	b := pkcs7CertsOnly(root.cert.Raw)
	if c := parseCerts(b); len(c) != 1 {
		t.Fatalf("p7: got %d", len(c))
	}
	p := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: root.cert.Raw})
	if c := parseCerts(p); len(c) != 1 {
		t.Fatalf("pem: got %d", len(c))
	}
	if c := parseCerts([]byte("garbage")); len(c) != 0 {
		t.Fatalf("garbage: got %d", len(c))
	}
}

func TestWrongHostnameWithMissingIntermediateFails(t *testing.T) {
	root := makeCA(t, "Test Root", nil, nil)
	aia := newAIAServer(t)
	inter := makeCA(t, "Test Intermediate", root, nil)
	aia.files["/inter.crt"] = inter.cert.Raw
	leaf := makeLeaf(t, "other.example", inter, []string{"other.example"}, nil, []string{aia.url("/inter.crt")})
	srv := newTLSServer(t, leaf)

	c, w := clientFor(pool(root.cert))
	_, err := get(c, srv.URL)
	if err == nil {
		t.Fatal("wrong host name was accepted")
	}
	peer := unknownAuthorityCerts(err)
	t.Logf("first error: %v (unknown-authority=%v)", err, len(peer) > 0)
	// Force the fallback path with the right intermediate available.
	host := hostKey(parseURL(t, srv.URL))
	req, _ := http.NewRequest(http.MethodGet, srv.URL, nil)
	if _, err := w.retry(req, host, modeNormal, nil); err == nil {
		t.Fatal("fallback accepted a certificate for another host name")
	} else if !strings.Contains(err.Error(), "not valid for") && !strings.Contains(err.Error(), "IP SANs") {
		t.Fatalf("fallback error = %v, want host name mismatch", err)
	}
	if _, err := w.retry(req, host, modeRSAKex, nil); err == nil {
		t.Fatal("RSA fallback accepted a certificate for another host name")
	}
}

func parseURL(t *testing.T, s string) *url.URL {
	t.Helper()
	u, err := url.Parse(s)
	if err != nil {
		t.Fatal(err)
	}
	return u
}
