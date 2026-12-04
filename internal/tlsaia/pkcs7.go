package tlsaia

import (
	"crypto/x509"
	"encoding/asn1"
	"encoding/pem"
)

// oidSignedData is 1.2.840.113549.1.7.2 (PKCS#7 signedData).
var oidSignedData = asn1.ObjectIdentifier{1, 2, 840, 113549, 1, 7, 2}

type contentInfo struct {
	ContentType asn1.ObjectIdentifier
	Content     asn1.RawValue `asn1:"explicit,optional,tag:0"`
}

type signedData struct {
	Version          int
	DigestAlgorithms asn1.RawValue `asn1:"set"`
	ContentInfo      asn1.RawValue
	Certificates     asn1.RawValue `asn1:"optional,tag:0"`
	CRLs             asn1.RawValue `asn1:"optional,tag:1"`
	SignerInfos      asn1.RawValue `asn1:"set"`
}

// parseCerts reads certificates from a CA Issuers response: a single DER
// certificate, a PEM file, or a PKCS#7 "certs-only" blob (.p7c / .p7b).
func parseCerts(data []byte) []*x509.Certificate {
	if certs, err := x509.ParseCertificates(data); err == nil && len(certs) > 0 {
		return certs
	}
	var out []*x509.Certificate
	rest := data
	for {
		var block *pem.Block
		block, rest = pem.Decode(rest)
		if block == nil {
			break
		}
		if block.Type == "CERTIFICATE" {
			if c, err := x509.ParseCertificate(block.Bytes); err == nil {
				out = append(out, c)
			}
		}
	}
	if len(out) > 0 {
		return out
	}
	return parsePKCS7Certs(data)
}

func parsePKCS7Certs(data []byte) []*x509.Certificate {
	var ci contentInfo
	if _, err := asn1.Unmarshal(data, &ci); err != nil || !ci.ContentType.Equal(oidSignedData) {
		return nil
	}
	var sd signedData
	if _, err := asn1.Unmarshal(ci.Content.Bytes, &sd); err != nil {
		return nil
	}
	if len(sd.Certificates.Bytes) == 0 {
		return nil
	}
	// [0] IMPLICIT SET OF Certificate: the contents are back-to-back certs.
	certs, err := x509.ParseCertificates(sd.Certificates.Bytes)
	if err != nil {
		return nil
	}
	return certs
}
