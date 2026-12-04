// Package tlsaia lets BDDM download from HTTPS sites that send an incomplete
// certificate chain (the leaf certificate without its intermediate), such as
// nactar.teletalk.com.bd.
//
// Browsers fix this themselves: the leaf certificate names the address of its
// issuer in its Authority Information Access (AIA) extension ("CA Issuers"),
// and the browser downloads the missing intermediate from there. Go's
// crypto/tls does not do this, so such sites fail with
// "x509: certificate signed by unknown authority".
//
// How it works:
//   - Every request first goes through the normal transport with Go's normal
//     verification. Nothing changes for sites with a correct chain.
//   - Only when that fails with an unknown-authority error, the missing
//     certificates are downloaded from the AIA addresses of the certificate
//     the server sent (plain HTTP, short timeout, size limit, small depth
//     limit), and cached in memory per address.
//   - The request is then tried again on a second transport that does the
//     full certificate verification itself (tls.Config.VerifyConnection):
//     chain to a trusted root, host name, expiry and key usage. The fetched
//     certificates are only offered as intermediates, so a chain that does
//     not end in a trusted root is still rejected.
//
// Some of these old servers also sign their TLS 1.2 key exchange with SHA-1,
// which Go (1.25+) refuses after the certificate step. When the AIA retry
// fails for that reason, one more try uses TLS 1.2 cipher suites with RSA key
// exchange, which have no signed key-exchange message. The certificate is
// still fully verified. This is only used for hosts that already failed.
package tlsaia

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

const (
	aiaTimeout  = 6 * time.Second
	aiaMaxBytes = 1 << 20 // 1 MiB per AIA download
	aiaMaxDepth = 3       // leaf -> intermediate -> cross-signed root
	aiaMaxCerts = 16
)

// Wrapper is an http.RoundTripper around a normal *http.Transport.
type Wrapper struct {
	base *http.Transport

	mu       sync.Mutex
	fallback map[string]*fallbackTransport // by host (lower case)
	hostMode map[string]mode               // hosts known to need the fallback
	cache    map[string][]*x509.Certificate
	fetching map[string]*fetchCall

	// roots used by the fallback verification (nil = system roots).
	roots *x509.CertPool
	// aiaClient downloads AIA certificates (plain HTTP, never uses this wrapper).
	aiaClient *http.Client
}

type mode int

const (
	modeNormal mode = iota // server's cipher choice
	modeRSAKex             // TLS 1.2 RSA key-exchange suites only
)

type fallbackTransport struct {
	t    *http.Transport
	host string
	mode mode
}

type fetchCall struct {
	done  chan struct{}
	certs []*x509.Certificate
}

// Wrap returns a RoundTripper that adds AIA intermediate fetching to base.
// base must not be nil.
func Wrap(base *http.Transport) *Wrapper {
	return &Wrapper{
		base:     base,
		fallback: map[string]*fallbackTransport{},
		hostMode: map[string]mode{},
		cache:    map[string][]*x509.Certificate{},
		fetching: map[string]*fetchCall{},
		aiaClient: &http.Client{
			Timeout: aiaTimeout,
			Transport: &http.Transport{
				Proxy:               http.ProxyFromEnvironment,
				DialContext:         (&net.Dialer{Timeout: aiaTimeout}).DialContext,
				TLSHandshakeTimeout: aiaTimeout,
				DisableKeepAlives:   true,
			},
			CheckRedirect: func(req *http.Request, via []*http.Request) error {
				if len(via) >= 3 {
					return errors.New("too many redirects")
				}
				if req.URL.Scheme != "http" && req.URL.Scheme != "https" {
					return errors.New("unsupported redirect")
				}
				return nil
			},
		},
	}
}

// Base returns the wrapped transport.
func (w *Wrapper) Base() *http.Transport { return w.base }

func hostKey(u *url.URL) string {
	return strings.ToLower(u.Hostname())
}

func (w *Wrapper) RoundTrip(req *http.Request) (*http.Response, error) {
	if req.URL == nil || req.URL.Scheme != "https" {
		return w.base.RoundTrip(req)
	}
	host := hostKey(req.URL)
	if host == "" {
		return w.base.RoundTrip(req)
	}

	w.mu.Lock()
	known, isKnown := w.hostMode[host]
	w.mu.Unlock()
	if isKnown && canRetry(req) {
		// This host needed the fallback before: go straight to it.
		if resp2, err2 := w.retry(req, host, known, nil); err2 == nil {
			return resp2, nil
		} else if known == modeNormal && isSHA1HandshakeSigError(err2) {
			if resp3, err3 := w.retry(req, host, modeRSAKex, nil); err3 == nil {
				w.remember(host, modeRSAKex)
				return resp3, nil
			}
		}
		// Fall through to the normal path (for example if the site was fixed).
	}

	resp, err := w.base.RoundTrip(req)
	if err == nil {
		if isKnown {
			w.forget(host)
		}
		return resp, nil
	}
	peer := unknownAuthorityCerts(err)
	if len(peer) == 0 || !canRetry(req) || isKnown {
		return resp, err
	}
	if resp2, err2 := w.retry(req, host, modeNormal, peer); err2 == nil {
		w.remember(host, modeNormal)
		return resp2, nil
	} else if isSHA1HandshakeSigError(err2) {
		if resp3, err3 := w.retry(req, host, modeRSAKex, peer); err3 == nil {
			w.remember(host, modeRSAKex)
			return resp3, nil
		}
	}
	// Keep the original error message for the user.
	return resp, err
}

func (w *Wrapper) forget(host string) {
	w.mu.Lock()
	delete(w.hostMode, host)
	w.mu.Unlock()
}

func (w *Wrapper) remember(host string, m mode) {
	w.mu.Lock()
	w.hostMode[host] = m
	w.mu.Unlock()
}

// canRetry: only requests without a body can be sent again.
func canRetry(req *http.Request) bool {
	return req.Body == nil || req.Body == http.NoBody || req.GetBody != nil
}

func unknownAuthorityCerts(err error) []*x509.Certificate {
	var cve *tls.CertificateVerificationError
	if !errors.As(err, &cve) {
		return nil
	}
	var ua x509.UnknownAuthorityError
	if !errors.As(cve.Err, &ua) {
		return nil
	}
	return cve.UnverifiedCertificates
}

func isSHA1HandshakeSigError(err error) bool {
	return err != nil && strings.Contains(err.Error(), "tls: certificate used with invalid signature algorithm")
}

func (w *Wrapper) retry(req *http.Request, host string, m mode, peer []*x509.Certificate) (*http.Response, error) {
	r := req
	if req.Body != nil && req.Body != http.NoBody && req.GetBody != nil {
		body, err := req.GetBody()
		if err != nil {
			return nil, err
		}
		r = req.Clone(req.Context())
		r.Body = body
	}
	ft, err := w.fallbackFor(host, m, peer, req.Context())
	if err != nil {
		return nil, err
	}
	return ft.t.RoundTrip(r)
}

var rsaKexSuites = []uint16{
	tls.TLS_RSA_WITH_AES_128_GCM_SHA256,
	tls.TLS_RSA_WITH_AES_256_GCM_SHA384,
	tls.TLS_RSA_WITH_AES_128_CBC_SHA,
	tls.TLS_RSA_WITH_AES_256_CBC_SHA,
}

func (w *Wrapper) fallbackFor(host string, m mode, peer []*x509.Certificate, ctx context.Context) (*fallbackTransport, error) {
	key := fmt.Sprintf("%s|%d", host, m)
	w.mu.Lock()
	if ft, ok := w.fallback[key]; ok {
		w.mu.Unlock()
		return ft, nil
	}
	w.mu.Unlock()

	t := w.base.Clone()
	cfg := t.TLSClientConfig
	if cfg == nil {
		cfg = &tls.Config{}
	}
	// The built-in verification cannot use certificates fetched later, so it
	// is replaced by verify() below, which does the same checks.
	cfg.InsecureSkipVerify = true
	if m == modeRSAKex {
		cfg.MaxVersion = tls.VersionTLS12
		cfg.CipherSuites = rsaKexSuites
	}
	roots := w.roots
	if roots == nil {
		roots = cfg.RootCAs
	}
	// Extra certificates the server sent (besides the leaf) are kept.
	var sent []*x509.Certificate
	if len(peer) > 1 {
		sent = peer[1:]
	}
	cfg.VerifyConnection = func(cs tls.ConnectionState) error {
		return w.verify(cs, host, sent, roots)
	}
	t.TLSClientConfig = cfg
	ft := &fallbackTransport{t: t, host: host, mode: m}

	w.mu.Lock()
	if old, ok := w.fallback[key]; ok {
		ft = old
	} else {
		w.fallback[key] = ft
	}
	w.mu.Unlock()
	return ft, nil
}

// verify does full certificate verification for the fallback transports.
func (w *Wrapper) verify(cs tls.ConnectionState, host string, sent []*x509.Certificate, roots *x509.CertPool) error {
	if len(cs.PeerCertificates) == 0 {
		return errors.New("tls: server sent no certificate")
	}
	if host == "" {
		return errors.New("tls: no host name to verify")
	}
	leaf := cs.PeerCertificates[0]
	inter := x509.NewCertPool()
	for _, c := range cs.PeerCertificates[1:] {
		inter.AddCert(c)
	}
	for _, c := range sent {
		inter.AddCert(c)
	}
	opts := x509.VerifyOptions{
		Roots:         roots,
		DNSName:       host,
		Intermediates: inter,
		KeyUsages:     []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	_, err := leaf.Verify(opts)
	if err == nil {
		return nil
	}
	var ua x509.UnknownAuthorityError
	if !errors.As(err, &ua) {
		return err
	}
	// Still unknown: fetch missing issuers through AIA and try once more.
	ctx, cancel := context.WithTimeout(context.Background(), aiaTimeout*2)
	defer cancel()
	fetched := w.fetchIssuers(ctx, append([]*x509.Certificate{leaf}, cs.PeerCertificates[1:]...))
	if len(fetched) == 0 {
		return err
	}
	for _, c := range fetched {
		inter.AddCert(c)
	}
	_, err2 := leaf.Verify(opts)
	if err2 != nil {
		return err2
	}
	return nil
}

// fetchIssuers downloads the certificates named by the AIA "CA Issuers"
// addresses of the given certificates, and of the certificates found there,
// up to aiaMaxDepth levels.
func (w *Wrapper) fetchIssuers(ctx context.Context, from []*x509.Certificate) []*x509.Certificate {
	var out []*x509.Certificate
	seenURL := map[string]bool{}
	level := from
	for depth := 0; depth < aiaMaxDepth && len(level) > 0 && len(out) < aiaMaxCerts; depth++ {
		var next []*x509.Certificate
		for _, c := range level {
			for _, u := range c.IssuingCertificateURL {
				if seenURL[u] || !aiaURLAllowed(u) {
					continue
				}
				seenURL[u] = true
				certs := w.fetchAIA(ctx, u)
				for _, ic := range certs {
					out = append(out, ic)
					next = append(next, ic)
				}
			}
		}
		level = next
	}
	return out
}

func aiaURLAllowed(raw string) bool {
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" {
		return false
	}
	return u.Scheme == "http" || u.Scheme == "https"
}

func (w *Wrapper) fetchAIA(ctx context.Context, u string) []*x509.Certificate {
	w.mu.Lock()
	if c, ok := w.cache[u]; ok {
		w.mu.Unlock()
		return c
	}
	if call, ok := w.fetching[u]; ok {
		w.mu.Unlock()
		select {
		case <-call.done:
			return call.certs
		case <-ctx.Done():
			return nil
		}
	}
	call := &fetchCall{done: make(chan struct{})}
	w.fetching[u] = call
	w.mu.Unlock()

	certs := w.downloadAIA(ctx, u)

	w.mu.Lock()
	delete(w.fetching, u)
	if len(certs) > 0 {
		w.cache[u] = certs // only successful downloads are cached
	}
	call.certs = certs
	close(call.done)
	w.mu.Unlock()
	return certs
}

func (w *Wrapper) downloadAIA(ctx context.Context, u string) []*x509.Certificate {
	ctx, cancel := context.WithTimeout(ctx, aiaTimeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil
	}
	req.Header.Set("User-Agent", "BDDM")
	resp, err := w.aiaClient.Do(req)
	if err != nil {
		return nil
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, aiaMaxBytes+1))
	if err != nil || len(data) > aiaMaxBytes {
		return nil
	}
	return parseCerts(data)
}
