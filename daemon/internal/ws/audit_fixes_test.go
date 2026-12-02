package ws

import (
	"bufio"
	"encoding/binary"
	"errors"
	"net"
	"testing"
)

func TestReadMessageRejectsNestedNonContinuationFrames(t *testing.T) {
	c1, c2 := net.Pipe()
	defer c1.Close()
	defer c2.Close()

	srvConn := &Conn{
		netConn:  c1,
		br:       bufio.NewReader(c1),
		isServer: true,
	}

	go func() {
		// Send two un-FINed OpText frames back to back (protocol violation / OOM attack vector)
		mask := [4]byte{1, 2, 3, 4}
		sendMasked := func(op byte, payload []byte) {
			hdr := []byte{op, 0x80 | byte(len(payload)), mask[0], mask[1], mask[2], mask[3]}
			_, _ = c2.Write(hdr)
			masked := make([]byte, len(payload))
			for i, b := range payload {
				masked[i] = b ^ mask[i%4]
			}
			_, _ = c2.Write(masked)
		}
		sendMasked(OpText, []byte("chunk1"))
		sendMasked(OpText, []byte("chunk2"))
	}()

	_, _, err := srvConn.ReadMessage()
	if !errors.Is(err, ErrBadFrame) {
		t.Fatalf("expected ErrBadFrame on nested non-continuation OpText, got: %v", err)
	}
}

func TestReadMessageRejectsOversizedFragmentedFrame(t *testing.T) {
	c1, c2 := net.Pipe()
	defer c1.Close()
	defer c2.Close()

	srvConn := &Conn{
		netConn:  c1,
		br:       bufio.NewReader(c1),
		isServer: true,
	}

	go func() {
		// Craft header for FIN=0 OpText with 64-bit length = maxFrameSize + 1
		var hdr [14]byte
		hdr[0] = OpText // FIN=0
		hdr[1] = 0x80 | 127
		binary.BigEndian.PutUint64(hdr[2:10], uint64(maxFrameSize+1))
		// 4-byte mask = 0
		_, _ = c2.Write(hdr[:])
	}()

	_, _, err := srvConn.ReadMessage()
	if !errors.Is(err, ErrTooLarge) {
		t.Fatalf("expected ErrTooLarge on oversized initial fragmented frame, got: %v", err)
	}
}
