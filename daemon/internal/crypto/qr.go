package crypto

import (
	"errors"
	"strings"
)

type qrVersionSpecL struct {
	totalCW   int
	ecPerBlk  int
	g1Blocks  int
	g1DataCW  int
	g2Blocks  int
	g2DataCW  int
	align     [4]int
}

var qrSpecsL = [20]qrVersionSpecL{
	{26, 7, 1, 19, 0, 0, [4]int{0, 0, 0, 0}},       // V1
	{44, 10, 1, 34, 0, 0, [4]int{6, 18, 0, 0}},     // V2
	{70, 15, 1, 55, 0, 0, [4]int{6, 22, 0, 0}},     // V3
	{100, 20, 1, 80, 0, 0, [4]int{6, 26, 0, 0}},    // V4
	{134, 26, 1, 108, 0, 0, [4]int{6, 30, 0, 0}},   // V5
	{172, 18, 2, 68, 0, 0, [4]int{6, 34, 0, 0}},    // V6
	{196, 20, 2, 78, 0, 0, [4]int{6, 22, 38, 0}},   // V7
	{242, 24, 2, 97, 0, 0, [4]int{6, 24, 42, 0}},   // V8
	{292, 30, 2, 116, 0, 0, [4]int{6, 26, 46, 0}},  // V9
	{346, 18, 2, 68, 2, 69, [4]int{6, 28, 50, 0}},  // V10
	{404, 20, 4, 81, 0, 0, [4]int{6, 30, 54, 0}},   // V11
	{466, 24, 2, 92, 2, 93, [4]int{6, 32, 58, 0}},  // V12
	{532, 26, 4, 107, 0, 0, [4]int{6, 34, 62, 0}},  // V13
	{581, 30, 3, 115, 1, 116, [4]int{6, 26, 46, 66}}, // V14
	{655, 22, 5, 87, 1, 88, [4]int{6, 26, 48, 70}},   // V15
	{733, 24, 5, 98, 1, 99, [4]int{6, 26, 50, 74}},   // V16
	{815, 28, 1, 107, 5, 108, [4]int{6, 30, 54, 78}}, // V17
	{901, 30, 5, 120, 1, 121, [4]int{6, 30, 56, 82}}, // V18
	{991, 28, 3, 113, 4, 114, [4]int{6, 30, 58, 86}}, // V19
	{1085, 28, 3, 107, 5, 108, [4]int{6, 34, 62, 90}}, // V20
}

func qrGFMul(x, y byte) byte {
	var r byte
	for i := 0; i < 8; i++ {
		if (y & 1) != 0 {
			r ^= x
		}
		hi := (x & 0x80) != 0
		x <<= 1
		if hi {
			x ^= 0x1d
		}
		y >>= 1
	}
	return r
}

func qrRSRemainder(data []byte, ecLen int) []byte {
	gen := make([]byte, ecLen+1)
	gen[0] = 1
	var root byte = 1
	for i := 0; i < ecLen; i++ {
		for j := i + 1; j >= 1; j-- {
			gen[j] ^= qrGFMul(gen[j-1], root)
		}
		root = qrGFMul(root, 2)
	}
	rem := make([]byte, ecLen)
	for _, b := range data {
		factor := b ^ rem[0]
		for k := 0; k < ecLen-1; k++ {
			rem[k] = rem[k+1] ^ qrGFMul(gen[k+1], factor)
		}
		rem[ecLen-1] = qrGFMul(gen[ecLen], factor)
	}
	return rem
}

func qrMaskBit(mask, y, x int) bool {
	switch mask {
	case 0:
		return (y+x)%2 == 0
	case 1:
		return y%2 == 0
	case 2:
		return x%3 == 0
	case 3:
		return (y+x)%3 == 0
	case 4:
		return (y/2+x/3)%2 == 0
	case 5:
		return (y*x)%2+(y*x)%3 == 0
	case 6:
		return ((y*x)%2+(y*x)%3)%2 == 0
	default:
		return ((y+x)%2+(y*x)%3)%2 == 0
	}
}

func qrWriteFormatBits(mod, isFunc []byte, size, mask int, markFunc bool) {
	data := uint32((1 << 3) | (mask & 7))
	rem := data << 10
	for bit := 14; bit >= 10; bit-- {
		if ((rem >> bit) & 1) != 0 {
			rem ^= 0x537 << (bit - 10)
		}
	}
	fmtBits := ((data << 10) | (rem & 0x3FF)) ^ 0x5412
	for i := 0; i < 15; i++ {
		b := byte((fmtBits >> i) & 1)
		var r1, c1 int
		switch {
		case i < 6:
			r1, c1 = i, 8
		case i == 6:
			r1, c1 = 7, 8
		case i == 7:
			r1, c1 = 8, 8
		case i == 8:
			r1, c1 = 8, 7
		default:
			r1, c1 = 8, 14-i
		}
		mod[r1*size+c1] = b
		if markFunc {
			isFunc[r1*size+c1] = 1
		}

		var r2, c2 int
		if i < 8 {
			r2, c2 = 8, size-1-i
		} else {
			r2, c2 = size-15+i, 8
		}
		mod[r2*size+c2] = b
		if markFunc {
			isFunc[r2*size+c2] = 1
		}
	}
}

func qrPenaltyScore(mod []byte, size int) int {
	score := 0
	for pass := 0; pass < 2; pass++ {
		for a := 0; a < size; a++ {
			runLen := 0
			var prev byte = 2
			var hist uint32
			for b := 0; b < size; b++ {
				var cur byte
				if pass == 0 {
					cur = mod[a*size+b]
				} else {
					cur = mod[b*size+a]
				}
				if cur == prev {
					runLen++
					if runLen == 5 {
						score += 3
					} else if runLen > 5 {
						score++
					}
				} else {
					prev = cur
					runLen = 1
				}
				hist = ((hist << 1) | uint32(cur)) & 0x7FF
				if b >= 10 && (hist == 0x5D0 || hist == 0x05D) {
					score += 40
				}
			}
		}
	}
	for y := 0; y < size-1; y++ {
		for x := 0; x < size-1; x++ {
			c := mod[y*size+x]
			if c == mod[y*size+x+1] && c == mod[(y+1)*size+x] && c == mod[(y+1)*size+x+1] {
				score += 3
			}
		}
	}
	dark := 0
	total := size * size
	for _, m := range mod {
		dark += int(m)
	}
	diff := dark*200 - total*100
	if diff < 0 {
		diff = -diff
	}
	score += (diff / (10 * total)) * 10
	return score
}

// EncodeQRMatrix encodes UTF-8 text as an ISO/IEC 18004 Byte-mode Level-L QR code (Versions 1..20).
// Matches C++20 milo_qr_encode bit-for-bit.
func EncodeQRMatrix(text string) (int, []byte, error) {
	data := []byte(text)
	if len(data) == 0 || len(data) > 858 {
		return 0, nil, errors.New("qr: payload length out of range (1..858)")
	}
	version := -1
	for v := 1; v <= 20; v++ {
		sp := qrSpecsL[v-1]
		dataCW := sp.g1Blocks*sp.g1DataCW + sp.g2Blocks*sp.g2DataCW
		headerBits := 12
		if v >= 10 {
			headerBits = 20
		}
		if len(data) <= (dataCW*8-headerBits)/8 {
			version = v
			break
		}
	}
	if version < 1 {
		return 0, nil, errors.New("qr: payload exceeds version 20 level L capacity")
	}

	sp := qrSpecsL[version-1]
	size := 17 + 4*version
	totalDataCW := sp.g1Blocks*sp.g1DataCW + sp.g2Blocks*sp.g2DataCW
	dataCW := make([]byte, totalDataCW)
	bitPos := 0
	pushBits := func(val uint32, nbits int) {
		for b := nbits - 1; b >= 0; b-- {
			if ((val >> b) & 1) != 0 {
				dataCW[bitPos>>3] |= byte(1 << (7 - (bitPos & 7)))
			}
			bitPos++
		}
	}

	pushBits(0x4, 4)
	if version <= 9 {
		pushBits(uint32(len(data)), 8)
	} else {
		pushBits(uint32(len(data)), 16)
	}
	for _, b := range data {
		pushBits(uint32(b), 8)
	}
	remBits := totalDataCW*8 - bitPos
	if remBits > 4 {
		remBits = 4
	}
	bitPos += remBits
	if (bitPos & 7) != 0 {
		bitPos = (bitPos + 7) &^ 7
	}
	for p, idx := 0, bitPos>>3; idx < totalDataCW; p, idx = p+1, idx+1 {
		if (p & 1) == 0 {
			dataCW[idx] = 0xEC
		} else {
			dataCW[idx] = 0x11
		}
	}

	numBlocks := sp.g1Blocks + sp.g2Blocks
	blocks := make([][]byte, numBlocks)
	ecs := make([][]byte, numBlocks)
	off := 0
	maxDataBlk := sp.g1DataCW
	if sp.g2DataCW > maxDataBlk {
		maxDataBlk = sp.g2DataCW
	}
	for b := 0; b < numBlocks; b++ {
		bl := sp.g1DataCW
		if b >= sp.g1Blocks {
			bl = sp.g2DataCW
		}
		blocks[b] = dataCW[off : off+bl]
		ecs[b] = qrRSRemainder(blocks[b], sp.ecPerBlk)
		off += bl
	}

	allCW := make([]byte, 0, sp.totalCW)
	for col := 0; col < maxDataBlk; col++ {
		for b := 0; b < numBlocks; b++ {
			if col < len(blocks[b]) {
				allCW = append(allCW, blocks[b][col])
			}
		}
	}
	for col := 0; col < sp.ecPerBlk; col++ {
		for b := 0; b < numBlocks; b++ {
			allCW = append(allCW, ecs[b][col])
		}
	}

	baseMod := make([]byte, size*size)
	isFunc := make([]byte, size*size)
	setFunc := func(y, x int, dark byte) {
		if y >= 0 && y < size && x >= 0 && x < size {
			baseMod[y*size+x] = dark
			isFunc[y*size+x] = 1
		}
	}
	drawFinder := func(fy, fx int) {
		for dy := -1; dy <= 7; dy++ {
			for dx := -1; dx <= 7; dx++ {
				yy, xx := fy+dy, fx+dx
				if yy < 0 || yy >= size || xx < 0 || xx >= size {
					continue
				}
				inOuter := (dy >= 0 && dy <= 6 && dx >= 0 && dx <= 6) && (dy == 0 || dy == 6 || dx == 0 || dx == 6)
				inInner := dy >= 2 && dy <= 4 && dx >= 2 && dx <= 4
				if inOuter || inInner {
					setFunc(yy, xx, 1)
				} else {
					setFunc(yy, xx, 0)
				}
			}
		}
	}
	drawFinder(0, 0)
	drawFinder(0, size-7)
	drawFinder(size-7, 0)

	for _, cy := range sp.align {
		if cy == 0 {
			continue
		}
		for _, cx := range sp.align {
			if cx == 0 {
				continue
			}
			if (cy <= 8 && cx <= 8) || (cy <= 8 && cx >= size-8) || (cy >= size-8 && cx <= 8) {
				continue
			}
			for dy := -2; dy <= 2; dy++ {
				for dx := -2; dx <= 2; dx++ {
					ady, adx := dy, dx
					if ady < 0 {
						ady = -ady
					}
					if adx < 0 {
						adx = -adx
					}
					if ady == 2 || adx == 2 || (dy == 0 && dx == 0) {
						setFunc(cy+dy, cx+dx, 1)
					} else {
						setFunc(cy+dy, cx+dx, 0)
					}
				}
			}
		}
	}

	for i := 8; i < size-8; i++ {
		var bit byte
		if (i & 1) == 0 {
			bit = 1
		}
		setFunc(6, i, bit)
		setFunc(i, 6, bit)
	}
	setFunc(size-8, 8, 1)
	qrWriteFormatBits(baseMod, isFunc, size, 0, true)

	if version >= 7 {
		rem := uint32(version) << 12
		for bit := 17; bit >= 12; bit-- {
			if ((rem >> bit) & 1) != 0 {
				rem ^= 0x1F25 << (bit - 12)
			}
		}
		verBits := (uint32(version) << 12) | (rem & 0xFFF)
		for i := 0; i < 18; i++ {
			b := byte((verBits >> i) & 1)
			r := i / 3
			c := size - 11 + (i % 3)
			setFunc(r, c, b)
			setFunc(c, r, b)
		}
	}

	totalBits := sp.totalCW * 8
	placed := 0
	for right := size - 1; right >= 1; right -= 2 {
		if right == 6 {
			right = 5
		}
		for vert := 0; vert < size; vert++ {
			for j := 0; j < 2; j++ {
				x := right - j
				upward := ((right + 1) & 2) == 0
				y := vert
				if upward {
					y = size - 1 - vert
				}
				if isFunc[y*size+x] == 0 {
					var bit byte
					if placed < totalBits {
						bit = (allCW[placed>>3] >> (7 - (placed & 7))) & 1
						placed++
					}
					baseMod[y*size+x] = bit
				}
			}
		}
	}

	bestMask := 0
	bestScore := int(^uint(0) >> 1)
	trial := make([]byte, size*size)
	for mask := 0; mask < 8; mask++ {
		copy(trial, baseMod)
		for y := 0; y < size; y++ {
			for x := 0; x < size; x++ {
				idx := y*size + x
				if isFunc[idx] == 0 && qrMaskBit(mask, y, x) {
					trial[idx] ^= 1
				}
			}
		}
		qrWriteFormatBits(trial, isFunc, size, mask, false)
		sc := qrPenaltyScore(trial, size)
		if sc < bestScore {
			bestScore = sc
			bestMask = mask
		}
	}

	out := make([]byte, size*size)
	copy(out, baseMod)
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			idx := y*size + x
			if isFunc[idx] == 0 && qrMaskBit(bestMask, y, x) {
				out[idx] ^= 1
			}
		}
	}
	qrWriteFormatBits(out, isFunc, size, bestMask, false)
	return size, out, nil
}

// RenderTerminalQR renders a compact UTF-8 half-block QR code with bright-white paper contrast.
func RenderTerminalQR(text string) (string, error) {
	size, mod, err := EncodeQRMatrix(text)
	if err != nil {
		return "", err
	}
	const quiet = 2
	total := size + quiet*2
	isDark := func(y, x int) bool {
		yy, xx := y-quiet, x-quiet
		if yy < 0 || yy >= size || xx < 0 || xx >= size {
			return false
		}
		return mod[yy*size+xx] != 0
	}

	var sb strings.Builder
	for y := 0; y < total; y += 2 {
		sb.WriteString("\x1b[107;30m")
		for x := 0; x < total; x++ {
			top := isDark(y, x)
			bot := y+1 < total && isDark(y+1, x)
			switch {
			case top && bot:
				sb.WriteRune('█')
			case top && !bot:
				sb.WriteRune('▀')
			case !top && bot:
				sb.WriteRune('▄')
			default:
				sb.WriteRune(' ')
			}
		}
		sb.WriteString("\x1b[0m\n")
	}
	return sb.String(), nil
}
