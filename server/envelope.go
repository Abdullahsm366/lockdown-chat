package main

import (
	"crypto/ed25519"
	"crypto/hpke"
	"encoding/binary"
	"errors"
)

// The envelope is independent of transport: the same bytes travel over Wi-Fi, Bluetooth or another server.
const (
	envPrivate = 1
	envReceipt = 2
	envRoom    = 3

	envHeader = 101
	envSig    = 64
	envMax    = 96 << 10

	boxKeySize = 1216 // X-Wing public key
	encSize    = 1120 // X-Wing ciphertext at the start of a private body
)

var errEnvelope = errors.New("bad_envelope")

type Envelope struct {
	Type    byte
	ID      [16]byte
	From    [32]byte
	To      [32]byte // zero for the public room
	Created uint64   // sender clock, milliseconds
	TTL     uint32   // seconds
	Body    []byte   // HPKE output, or plain JSON for the public room

	raw []byte // the whole envelope, when it was read from the network
}

func (e *Envelope) signed() []byte {
	b := make([]byte, 0, envHeader+len(e.Body)+envSig)
	b = append(b, "LDC2"...)
	b = append(b, e.Type)
	b = append(b, e.ID[:]...)
	b = append(b, e.From[:]...)
	b = append(b, e.To[:]...)
	b = binary.BigEndian.AppendUint64(b, e.Created)
	b = binary.BigEndian.AppendUint32(b, e.TTL)
	b = binary.BigEndian.AppendUint32(b, uint32(len(e.Body)))
	return append(b, e.Body...)
}

// parseEnvelope checks the structure and the sender's signature. The server cannot open private bodies.
func parseEnvelope(b []byte) (*Envelope, error) {
	if len(b) < envHeader+envSig+1 || len(b) > envMax || string(b[:4]) != "LDC2" {
		return nil, errEnvelope
	}
	e := &Envelope{raw: b, Type: b[4], Created: binary.BigEndian.Uint64(b[85:]), TTL: binary.BigEndian.Uint32(b[93:])}
	copy(e.ID[:], b[5:])
	copy(e.From[:], b[21:])
	copy(e.To[:], b[53:])
	if uint64(binary.BigEndian.Uint32(b[97:])) != uint64(len(b)-envHeader-envSig) {
		return nil, errEnvelope
	}
	n := len(b) - envSig
	e.Body = b[envHeader:n]
	var zero [32]byte
	room := e.Type == envRoom
	if e.Type < envPrivate || e.Type > envRoom || room != (e.To == zero) || !room && len(e.Body) <= encSize+16 || e.TTL == 0 || e.Created > 1<<53 {
		return nil, errEnvelope
	}
	if !ed25519.Verify(e.From[:], b[:n], b[n:]) {
		return nil, errEnvelope
	}
	return e, nil
}

// Private bodies use standard HPKE (RFC 9180) with X-Wing: X25519 combined with ML-KEM-768,
// so an attacker has to break both to read a recorded message.
var (
	boxKEM  = hpke.MLKEM768X25519()
	boxKDF  = hpke.HKDFSHA256()
	boxAEAD = hpke.AES256GCM()
	boxInfo = []byte("LDC2-msg")
)

// seal and open are the client side of the format. The server uses them only in tests and test vectors.
func seal(e Envelope, sign ed25519.PrivateKey, box hpke.PublicKey, plain []byte) ([]byte, error) {
	copy(e.From[:], sign.Public().(ed25519.PublicKey))
	if e.Type == envRoom {
		e.Body = plain
	} else {
		enc, s, err := hpke.NewSender(box, boxKDF, boxAEAD, boxInfo)
		if err != nil {
			return nil, err
		}
		e.Body = make([]byte, encSize+len(plain)+16) // sets the length field, which is part of the AAD
		ct, err := s.Seal(e.signed()[:envHeader], plain)
		if err != nil {
			return nil, err
		}
		e.Body = append(enc, ct...)
	}
	b := e.signed()
	return append(b, ed25519.Sign(sign, b)...), nil
}

func open(b []byte, box hpke.PrivateKey) ([]byte, error) {
	e, err := parseEnvelope(b)
	if err != nil || e.Type == envRoom {
		return nil, errEnvelope
	}
	r, err := hpke.NewRecipient(e.Body[:encSize], box, boxKDF, boxAEAD, boxInfo)
	if err != nil {
		return nil, err
	}
	return r.Open(b[:envHeader], e.Body[encSize:])
}
