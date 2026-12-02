package ws

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"io"
	"net"
	"testing"
)

func buildWSFrameForFuzz(op byte, mask [4]byte, masked bool, payload []byte) []byte {
	var b bytes.Buffer
	b.WriteByte(0x80 | (op & 0x0f))
	mBit := byte(0)
	if masked {
		mBit = 0x80
	}
	n := len(payload)
	switch {
	case n < 126:
		b.WriteByte(mBit | byte(n))
	case n <= 65535:
		b.WriteByte(mBit | 126)
		var ext [2]byte
		binary.BigEndian.PutUint16(ext[:], uint16(n))
		b.Write(ext[:])
	default:
		b.WriteByte(mBit | 127)
		var ext [8]byte
		binary.BigEndian.PutUint64(ext[:], uint64(n))
		b.Write(ext[:])
	}
	if masked {
		b.Write(mask[:])
		maskedPayload := make([]byte, len(payload))
		for i, v := range payload {
			maskedPayload[i] = v ^ mask[i&3]
		}
		b.Write(maskedPayload)
	} else {
		b.Write(payload)
	}
	return b.Bytes()
}

// FuzzWSReadMessage ensures arbitrary/malformed RFC 6455 frame sequences never panic or hang.
func FuzzWSReadMessage(f *testing.F) {
	f.Add(buildWSFrameForFuzz(OpText, [4]byte{1, 2, 3, 4}, true, []byte(`{"id":"1"}`)))
	f.Add(buildWSFrameForFuzz(OpPing, [4]byte{9, 8, 7, 6}, false, []byte("ping")))
	f.Add([]byte{0x81, 0x7f, 0xff, 0xff, 0xff, 0xff, 0x00, 0x00, 0x00, 0x00})
	f.Add([]byte{0x80, 0x00})

	f.Fuzz(func(t *testing.T, frameData []byte) {
		if len(frameData) > 128*1024 {
			return
		}
		c1, c2 := net.Pipe()
		conn := &Conn{netConn: c1, br: bufio.NewReader(c1), isServer: true}
		go func() {
			_, _ = io.Copy(io.Discard, c2)
		}()
		go func() {
			_, _ = c2.Write(frameData)
			_ = c2.Close()
		}()
		for range 4 {
			_, _, err := conn.ReadMessage()
			if err != nil {
				break
			}
		}
		_ = c1.Close()
	})
}

func TestXorMaskCorrectness(t *testing.T) {
	mask := [4]byte{0x37, 0xfa, 0x21, 0x3d}
	for _, n := range []int{0, 1, 3, 7, 8, 15, 64, 4099} {
		orig := make([]byte, n)
		got := make([]byte, n)
		for i := range orig {
			orig[i] = byte(i*13 + 7)
			got[i] = orig[i]
		}
		xorMask(got, mask)
		for i := range got {
			want := orig[i] ^ mask[i&3]
			if got[i] != want {
				t.Fatalf("len=%d idx=%d got=%x want=%x", n, i, got[i], want)
			}
		}
		xorMask(got, mask)
		if !bytes.Equal(got, orig) {
			t.Fatalf("len=%d unmask mismatch", n)
		}
	}
}

func BenchmarkXorMask4KB(b *testing.B) {
	buf := make([]byte, 4096)
	mask := [4]byte{0x12, 0x34, 0x56, 0x78}
	b.SetBytes(int64(len(buf)))
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		xorMask(buf, mask)
	}
}
