package ws

import (
	"bufio"
	"crypto/rand"
	"crypto/sha1"
	"crypto/tls"
	"encoding/base64"
	"encoding/binary"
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
	OpContinuation byte = 0x0
	OpText         byte = 0x1
	OpBinary       byte = 0x2
	OpClose        byte = 0x8
	OpPing         byte = 0x9
	OpPong         byte = 0xA
)

var (
	ErrClosed    = errors.New("ws: connection closed")
	ErrBadFrame  = errors.New("ws: malformed frame")
	ErrTooLarge  = errors.New("ws: frame exceeds limit")
	wsMagicGUID  = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
	maxFrameSize = 32 * 1024 * 1024
)

var writeBufPool = sync.Pool{
	New: func() any {
		b := make([]byte, 0, 64*1024)
		return &b
	},
}

type Conn struct {
	netConn     net.Conn
	br          *bufio.Reader
	isServer    bool
	wmu         sync.Mutex
	maskBuf     [1024]byte // guarded by wmu; buffered CSPRNG entropy for client frame masks
	maskRem     int
	closed      bool
	cmu         sync.Mutex
	readTimeout time.Duration
}

func (c *Conn) SetReadDeadline(t time.Time) error {
	if c == nil || c.netConn == nil {
		return ErrClosed
	}
	return c.netConn.SetReadDeadline(t)
}

func (c *Conn) SetReadTimeout(d time.Duration) {
	c.cmu.Lock()
	c.readTimeout = d
	c.cmu.Unlock()
	if d > 0 && c.netConn != nil {
		_ = c.netConn.SetReadDeadline(time.Now().Add(d))
	} else if c.netConn != nil {
		_ = c.netConn.SetReadDeadline(time.Time{})
	}
}

func Upgrade(w http.ResponseWriter, r *http.Request) (*Conn, error) {
	// Reject browser cross-site WebSocket handshakes (CSWSH defense).
	// Native Swift/Kotlin/Go clients do not send an Origin header.
	for _, ov := range r.Header.Values("Origin") {
		if strings.TrimSpace(ov) != "" {
			http.Error(w, "forbidden cross-origin websocket", http.StatusForbidden)
			return nil, errors.New("ws: forbidden Origin header")
		}
	}
	if strings.TrimSpace(r.Host) == "" || strings.ContainsAny(r.Host, " \t\r\n") {
		http.Error(w, "invalid Host header", http.StatusBadRequest)
		return nil, errors.New("ws: invalid Host header")
	}
	if !strings.EqualFold(r.Header.Get("Upgrade"), "websocket") {
		http.Error(w, "websocket upgrade required", http.StatusUpgradeRequired)
		return nil, errors.New("ws: missing Upgrade header")
	}
	key := strings.TrimSpace(r.Header.Get("Sec-WebSocket-Key"))
	if key == "" {
		http.Error(w, "missing Sec-WebSocket-Key", http.StatusBadRequest)
		return nil, errors.New("ws: missing key")
	}
	hj, ok := w.(http.Hijacker)
	if !ok {
		http.Error(w, "hijack unsupported", http.StatusInternalServerError)
		return nil, errors.New("ws: hijack unsupported")
	}
	nc, rw, err := hj.Hijack()
	if err != nil {
		return nil, err
	}
	if tc, ok := nc.(*net.TCPConn); ok {
		_ = tc.SetNoDelay(true)
		_ = tc.SetKeepAlive(true)
		_ = tc.SetKeepAlivePeriod(20 * time.Second)
	}

	h := sha1.New()
	h.Write([]byte(key + wsMagicGUID))
	accept := base64.StdEncoding.EncodeToString(h.Sum(nil))

	resp := "HTTP/1.1 101 Switching Protocols\r\n" +
		"Upgrade: websocket\r\n" +
		"Connection: Upgrade\r\n" +
		"Sec-WebSocket-Accept: " + accept + "\r\n\r\n"
	if _, err := rw.WriteString(resp); err != nil {
		_ = nc.Close()
		return nil, err
	}
	if err := rw.Flush(); err != nil {
		_ = nc.Close()
		return nil, err
	}
	return &Conn{
		netConn:  nc,
		br:       rw.Reader,
		isServer: true,
	}, nil
}

func Dial(addr, path string, headers map[string]string, timeout time.Duration) (*Conn, error) {
	useTLS := false
	dialAddr := strings.TrimSpace(addr)
	if strings.HasPrefix(dialAddr, "wss://") || strings.HasPrefix(dialAddr, "ws://") || strings.HasPrefix(dialAddr, "https://") || strings.HasPrefix(dialAddr, "http://") {
		if u, uErr := url.Parse(dialAddr); uErr == nil && u.Host != "" {
			useTLS = u.Scheme == "wss" || u.Scheme == "https"
			dialAddr = u.Host
			if path == "" && u.RequestURI() != "" && u.RequestURI() != "/" {
				path = u.RequestURI()
			}
		}
	}
	hostOnly := dialAddr
	if h, _, splitErr := net.SplitHostPort(dialAddr); splitErr == nil {
		hostOnly = strings.Trim(h, "[]")
	} else {
		unbracketed := strings.Trim(dialAddr, "[]")
		hostOnly = unbracketed
		if useTLS {
			dialAddr = net.JoinHostPort(unbracketed, "443")
		} else {
			dialAddr = net.JoinHostPort(unbracketed, "80")
		}
	}

	deadline := time.Time{}
	if timeout > 0 {
		deadline = time.Now().Add(timeout)
	} else {
		deadline = time.Now().Add(15 * time.Second)
	}
	d := net.Dialer{Timeout: timeout, Deadline: deadline}
	var nc net.Conn
	if useTLS {
		rawConn, dErr := d.Dial("tcp", dialAddr)
		if dErr != nil {
			return nil, dErr
		}
		if tc, ok := rawConn.(*net.TCPConn); ok {
			_ = tc.SetNoDelay(true)
		}
		if !deadline.IsZero() {
			_ = rawConn.SetDeadline(deadline)
		}
		tlsConn := tls.Client(rawConn, &tls.Config{ServerName: hostOnly})
		if hErr := tlsConn.Handshake(); hErr != nil {
			_ = rawConn.Close()
			return nil, hErr
		}
		nc = tlsConn
	} else {
		rawConn, dErr := d.Dial("tcp", dialAddr)
		if dErr != nil {
			return nil, dErr
		}
		if tc, ok := rawConn.(*net.TCPConn); ok {
			_ = tc.SetNoDelay(true)
		}
		if !deadline.IsZero() {
			_ = rawConn.SetDeadline(deadline)
		}
		nc = rawConn
	}

	var keyBytes [16]byte
	_, _ = rand.Read(keyBytes[:])
	wsKey := base64.StdEncoding.EncodeToString(keyBytes[:])
	expectedAcceptSum := sha1.Sum([]byte(wsKey + wsMagicGUID))
	expectedAccept := base64.StdEncoding.EncodeToString(expectedAcceptSum[:])

	cleanCRLF := func(s string) string {
		return strings.Map(func(r rune) rune {
			if r == '\r' || r == '\n' || r == 0 {
				return -1
			}
			return r
		}, s)
	}

	var sb strings.Builder
	path = cleanCRLF(path)
	if !strings.HasPrefix(path, "/") {
		path = "/" + path
	}
	fmt.Fprintf(&sb, "GET %s HTTP/1.1\r\n", path)
	fmt.Fprintf(&sb, "Host: %s\r\n", cleanCRLF(dialAddr))
	sb.WriteString("Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n")
	fmt.Fprintf(&sb, "Sec-WebSocket-Key: %s\r\n", wsKey)
	for k, v := range headers {
		ck := strings.TrimSpace(cleanCRLF(k))
		if ck == "" || strings.ContainsAny(ck, " :") {
			continue
		}
		fmt.Fprintf(&sb, "%s: %s\r\n", ck, cleanCRLF(v))
	}
	sb.WriteString("\r\n")
	if _, err := nc.Write([]byte(sb.String())); err != nil {
		_ = nc.Close()
		return nil, err
	}

	readBoundedHeaderLine := func(r *bufio.Reader) (string, error) {
		var line []byte
		for {
			frag, isPrefix, rErr := r.ReadLine()
			if rErr != nil {
				return "", rErr
			}
			line = append(line, frag...)
			if len(line) > 16*1024 {
				return "", errors.New("ws: handshake header line too long")
			}
			if !isPrefix {
				return string(line), nil
			}
		}
	}

	br := bufio.NewReaderSize(nc, 64*1024)
	statusLine, err := readBoundedHeaderLine(br)
	if err != nil {
		_ = nc.Close()
		return nil, err
	}
	statusFields := strings.Fields(statusLine)
	if len(statusFields) < 2 || !strings.HasPrefix(statusFields[0], "HTTP/1.") || statusFields[1] != "101" {
		_ = nc.Close()
		return nil, fmt.Errorf("ws dial rejected: %s", strings.TrimSpace(statusLine))
	}
	gotAccept := ""
	for hdrCount := 0; hdrCount < 128; hdrCount++ {
		line, lErr := readBoundedHeaderLine(br)
		if lErr != nil {
			_ = nc.Close()
			return nil, lErr
		}
		if line == "" {
			break
		}
		if k, v, ok := strings.Cut(line, ":"); ok && strings.EqualFold(strings.TrimSpace(k), "Sec-WebSocket-Accept") {
			gotAccept = strings.TrimSpace(v)
		}
		if hdrCount == 127 {
			_ = nc.Close()
			return nil, errors.New("ws: too many handshake headers")
		}
	}
	if gotAccept != expectedAccept {
		_ = nc.Close()
		return nil, errors.New("ws: invalid Sec-WebSocket-Accept")
	}
	if !deadline.IsZero() {
		_ = nc.SetDeadline(time.Time{})
	}
	return &Conn{
		netConn:  nc,
		br:       br,
		isServer: false,
	}, nil
}

func (c *Conn) RemoteAddr() net.Addr {
	return c.netConn.RemoteAddr()
}

func (c *Conn) Close() error {
	c.cmu.Lock()
	if c.closed {
		c.cmu.Unlock()
		return nil
	}
	c.closed = true
	c.cmu.Unlock()
	_ = c.WriteFrame(OpClose, nil)
	return c.netConn.Close()
}

func (c *Conn) WriteText(payload []byte) error {
	return c.WriteFrame(OpText, payload)
}

func (c *Conn) WriteBinary(payload []byte) error {
	return c.WriteFrame(OpBinary, payload)
}

func (c *Conn) WritePing(payload []byte) error {
	return c.WriteFrame(OpPing, payload)
}

func (c *Conn) nextMaskLocked() [4]byte {
	if c.maskRem < 4 {
		_, _ = io.ReadFull(rand.Reader, c.maskBuf[:])
		c.maskRem = len(c.maskBuf)
	}
	idx := len(c.maskBuf) - c.maskRem
	var mask [4]byte
	copy(mask[:], c.maskBuf[idx:idx+4])
	c.maskBuf[idx] = 0
	c.maskBuf[idx+1] = 0
	c.maskBuf[idx+2] = 0
	c.maskBuf[idx+3] = 0
	c.maskRem -= 4
	return mask
}

func (c *Conn) WriteFrame(opcode byte, payload []byte) error {
	c.wmu.Lock()
	defer c.wmu.Unlock()

	c.cmu.Lock()
	isClosed := c.closed && opcode != OpClose
	c.cmu.Unlock()
	if isClosed {
		return ErrClosed
	}

	n := len(payload)
	writeTimeout := 15 * time.Second
	if n > 256*1024 {
		// Scale write deadline for multi-MB sync.snapshot frames over high-RTT mobile / Tailscale / proxy links.
		writeTimeout += time.Duration(n/(64*1024)) * time.Second
		if writeTimeout > 60*time.Second {
			writeTimeout = 60 * time.Second
		}
	}
	if opcode == OpClose {
		writeTimeout = 500 * time.Millisecond
	}
	_ = c.netConn.SetWriteDeadline(time.Now().Add(writeTimeout))
	if c.isServer {
		// Unmasked server -> client fast path:
		// Tiny frames coalesce header+payload on stack (1 write, 0 heap allocs);
		// larger frames use zero-copy scatter/gather net.Buffers (writev on TCPConn).
		var hdr [10]byte
		hdr[0] = 0x80 | (opcode & 0x0f)
		hdrLen := 2
		switch {
		case n < 126:
			hdr[1] = byte(n)
		case n <= 65535:
			hdr[1] = 126
			hdr[2] = byte(n >> 8)
			hdr[3] = byte(n)
			hdrLen = 4
		default:
			hdr[1] = 127
			binary.BigEndian.PutUint64(hdr[2:10], uint64(n))
			hdrLen = 10
		}
		if n == 0 {
			_, err := c.netConn.Write(hdr[:hdrLen])
			return err
		}
		if n <= 256 {
			var small [266]byte
			copy(small[:hdrLen], hdr[:hdrLen])
			copy(small[hdrLen:hdrLen+n], payload)
			_, err := c.netConn.Write(small[:hdrLen+n])
			return err
		}
		bufs := net.Buffers{hdr[:hdrLen], payload}
		_, err := bufs.WriteTo(c.netConn)
		return err
	}

	// Client -> server masked path using pooled buffer + batched CSPRNG mask entropy.
	bp := writeBufPool.Get().(*[]byte)
	buf := (*bp)[:0]
	defer func() {
		if cap(buf) <= 256*1024 {
			*bp = buf[:0]
			writeBufPool.Put(bp)
		}
	}()

	buf = append(buf, 0x80|(opcode&0x0f))
	switch {
	case n < 126:
		buf = append(buf, 0x80|byte(n))
	case n <= 65535:
		buf = append(buf, 0x80|126, byte(n>>8), byte(n))
	default:
		var len8 [8]byte
		binary.BigEndian.PutUint64(len8[:], uint64(n))
		buf = append(buf, 0x80|127)
		buf = append(buf, len8[:]...)
	}

	mask := c.nextMaskLocked()
	buf = append(buf, mask[:]...)
	start := len(buf)
	buf = append(buf, payload...)
	xorMask(buf[start:], mask)

	_, err := c.netConn.Write(buf)
	return err
}

func xorMask(b []byte, mask [4]byte) {
	if len(b) == 0 {
		return
	}
	if len(b) >= 8 {
		var m8 [8]byte
		copy(m8[0:4], mask[:])
		copy(m8[4:8], mask[:])
		mw := binary.NativeEndian.Uint64(m8[:])
		i := 0
		for ; i+8 <= len(b); i += 8 {
			w := binary.NativeEndian.Uint64(b[i:i+8]) ^ mw
			binary.NativeEndian.PutUint64(b[i:i+8], w)
		}
		for ; i < len(b); i++ {
			b[i] ^= mask[i&3]
		}
		return
	}
	for i := range b {
		b[i] ^= mask[i&3]
	}
}

func (c *Conn) ReadMessage() (byte, []byte, error) {
	var assembled []byte
	var msgOp byte
	emptyFragments := 0
	fragCtrlFrames := 0
	burstCtrlFrames := 0
	ctrlWinStart := time.Now()

	refreshDeadline := func() {
		c.cmu.Lock()
		rt := c.readTimeout
		c.cmu.Unlock()
		if rt > 0 && c.netConn != nil {
			_ = c.netConn.SetReadDeadline(time.Now().Add(rt))
		}
	}

	for {
		refreshDeadline()
		var hdr [2]byte
		if _, err := io.ReadFull(c.br, hdr[:]); err != nil {
			return 0, nil, err
		}
		if (hdr[0] & 0x70) != 0 {
			return 0, nil, ErrBadFrame
		}
		fin := (hdr[0] & 0x80) != 0
		op := hdr[0] & 0x0f
		masked := (hdr[1] & 0x80) != 0
		length := uint64(hdr[1] & 0x7f)

		switch length {
		case 126:
			var ext [2]byte
			if _, err := io.ReadFull(c.br, ext[:]); err != nil {
				return 0, nil, err
			}
			length = uint64(binary.BigEndian.Uint16(ext[:]))
		case 127:
			var ext [8]byte
			if _, err := io.ReadFull(c.br, ext[:]); err != nil {
				return 0, nil, err
			}
			length = binary.BigEndian.Uint64(ext[:])
		}
		if length > uint64(maxFrameSize) {
			return 0, nil, ErrTooLarge
		}
		// RFC 6455 §5.5: Control frames (op >= 0x8) MUST NOT be fragmented and MUST have payload <= 125 bytes.
		if op >= 0x8 && (!fin || length > 125) {
			return 0, nil, ErrBadFrame
		}

		var mask [4]byte
		if masked {
			if _, err := io.ReadFull(c.br, mask[:]); err != nil {
				return 0, nil, err
			}
		}

		// Read payload incrementally for large frames so an attacker cannot trigger a 32 MiB allocation with a 10-byte header.
		var payload []byte
		if length > 0 {
			const initCap = 64 * 1024
			if length <= initCap {
				payload = make([]byte, int(length))
				if _, err := io.ReadFull(c.br, payload); err != nil {
					return 0, nil, err
				}
			} else {
				payload = make([]byte, 0, initCap)
				remaining := int(length)
				var chunk [32 * 1024]byte
				for remaining > 0 {
					refreshDeadline()
					toRead := len(chunk)
					if remaining < toRead {
						toRead = remaining
					}
					n, err := io.ReadFull(c.br, chunk[:toRead])
					if err != nil {
						return 0, nil, err
					}
					payload = append(payload, chunk[:n]...)
					remaining -= n
				}
			}
			if masked {
				xorMask(payload, mask)
			}
		}

		switch op {
		case OpPing:
			if msgOp != 0 {
				fragCtrlFrames++
				if fragCtrlFrames > 128 {
					return 0, nil, ErrBadFrame
				}
			}
			if time.Since(ctrlWinStart) >= 5*time.Second {
				ctrlWinStart = time.Now()
				burstCtrlFrames = 0
			}
			burstCtrlFrames++
			if burstCtrlFrames > 128 {
				return 0, nil, ErrBadFrame
			}
			_ = c.WriteFrame(OpPong, payload)
			continue
		case OpPong:
			if msgOp != 0 {
				fragCtrlFrames++
				if fragCtrlFrames > 128 {
					return 0, nil, ErrBadFrame
				}
			}
			if time.Since(ctrlWinStart) >= 5*time.Second {
				ctrlWinStart = time.Now()
				burstCtrlFrames = 0
			}
			burstCtrlFrames++
			if burstCtrlFrames > 128 {
				return 0, nil, ErrBadFrame
			}
			continue
		case OpClose:
			return OpClose, payload, ErrClosed
		case OpText, OpBinary:
			if msgOp != 0 {
				return 0, nil, ErrBadFrame
			}
			if fin {
				return op, payload, nil
			}
			if len(payload) > maxFrameSize {
				return 0, nil, ErrTooLarge
			}
			msgOp = op
			assembled = append(assembled[:0], payload...)
		case OpContinuation:
			if msgOp == 0 {
				return 0, nil, ErrBadFrame
			}
			if len(payload) == 0 && !fin {
				emptyFragments++
				if emptyFragments > 64 {
					return 0, nil, ErrBadFrame
				}
			}
			if len(assembled)+len(payload) > maxFrameSize {
				return 0, nil, ErrTooLarge
			}
			assembled = append(assembled, payload...)
			if fin {
				return msgOp, assembled, nil
			}
		default:
			return 0, nil, ErrBadFrame
		}
	}
}
