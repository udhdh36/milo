package server

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"math"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/providers"
)

type thumbFlight struct {
	done chan struct{}
	raw  []byte
	meta attachmentThumbMeta
	err  error
}

type attachmentThumbMeta struct {
	DurationMs int64 `json:"durationMs,omitempty"`
	Width      int   `json:"width,omitempty"`
	Height     int   `json:"height,omitempty"`
}

// resolveSafeUploadFile resolves a flat filename strictly inside UploadsDir (excluding hidden/.part files).
func (s *Server) resolveSafeUploadFile(rawName string) (string, error) {
	clean := strings.SplitN(strings.TrimSpace(rawName), "?", 2)[0]
	name := filepath.Base(clean)
	if name == "" || name == "." || name == ".." || name == "attachments" || strings.HasPrefix(name, ".") || strings.HasPrefix(name, ".part_") {
		return "", fmt.Errorf("invalid attachment filename")
	}
	uploadsDir := s.Store.UploadsDir()
	full := filepath.Join(uploadsDir, name)
	uploadsReal, uErr := filepath.EvalSymlinks(uploadsDir)
	fullReal, fErr := filepath.EvalSymlinks(full)
	if uErr != nil || fErr != nil {
		return "", fmt.Errorf("attachment not found")
	}
	rel, rErr := filepath.Rel(uploadsReal, fullReal)
	if rErr != nil || rel == "." || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) || filepath.IsAbs(rel) || strings.HasPrefix(rel, ".") {
		return "", fmt.Errorf("invalid attachment path")
	}
	st, err := os.Stat(fullReal)
	if err != nil || st.IsDir() {
		return "", fmt.Errorf("attachment not found")
	}
	return fullReal, nil
}

func downscaleImageBilinear(src image.Image, maxDim int) image.Image {
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	if w <= 0 || h <= 0 {
		return src
	}
	if maxDim <= 0 {
		maxDim = 480
	}
	if w <= maxDim && h <= maxDim {
		return src
	}
	var dstW, dstH int
	if w >= h {
		dstW = maxDim
		dstH = int(float64(h) * float64(maxDim) / float64(w))
	} else {
		dstH = maxDim
		dstW = int(float64(w) * float64(maxDim) / float64(h))
	}
	if dstW < 1 {
		dstW = 1
	}
	if dstH < 1 {
		dstH = 1
	}
	dst := image.NewRGBA(image.Rect(0, 0, dstW, dstH))
	xRatio := float64(w) / float64(dstW)
	yRatio := float64(h) / float64(dstH)
	sxMap := make([]int, dstW)
	for dx := 0; dx < dstW; dx++ {
		sx := b.Min.X + int(float64(dx)*xRatio)
		if sx >= b.Max.X {
			sx = b.Max.X - 1
		}
		sxMap[dx] = sx
	}

	switch s := src.(type) {
	case *image.RGBA:
		for dy := 0; dy < dstH; dy++ {
			sy := b.Min.Y + int(float64(dy)*yRatio)
			if sy >= b.Max.Y {
				sy = b.Max.Y - 1
			}
			srcRow := (sy - s.Rect.Min.Y) * s.Stride
			dstRow := dy * dst.Stride
			for dx := 0; dx < dstW; dx++ {
				si := srcRow + (sxMap[dx]-s.Rect.Min.X)*4
				di := dstRow + dx*4
				dst.Pix[di] = s.Pix[si]
				dst.Pix[di+1] = s.Pix[si+1]
				dst.Pix[di+2] = s.Pix[si+2]
				dst.Pix[di+3] = s.Pix[si+3]
			}
		}
		return dst
	case *image.NRGBA:
		for dy := 0; dy < dstH; dy++ {
			sy := b.Min.Y + int(float64(dy)*yRatio)
			if sy >= b.Max.Y {
				sy = b.Max.Y - 1
			}
			srcRow := (sy - s.Rect.Min.Y) * s.Stride
			dstRow := dy * dst.Stride
			for dx := 0; dx < dstW; dx++ {
				si := srcRow + (sxMap[dx]-s.Rect.Min.X)*4
				di := dstRow + dx*4
				a := s.Pix[si+3]
				if a == 255 {
					dst.Pix[di] = s.Pix[si]
					dst.Pix[di+1] = s.Pix[si+1]
					dst.Pix[di+2] = s.Pix[si+2]
					dst.Pix[di+3] = 255
				} else if a == 0 {
					dst.Pix[di] = 0
					dst.Pix[di+1] = 0
					dst.Pix[di+2] = 0
					dst.Pix[di+3] = 0
				} else {
					a32 := uint32(a)
					dst.Pix[di] = uint8((uint32(s.Pix[si])*a32 + 127) / 255)
					dst.Pix[di+1] = uint8((uint32(s.Pix[si+1])*a32 + 127) / 255)
					dst.Pix[di+2] = uint8((uint32(s.Pix[si+2])*a32 + 127) / 255)
					dst.Pix[di+3] = a
				}
			}
		}
		return dst
	case *image.YCbCr:
		for dy := 0; dy < dstH; dy++ {
			sy := b.Min.Y + int(float64(dy)*yRatio)
			if sy >= b.Max.Y {
				sy = b.Max.Y - 1
			}
			dstRow := dy * dst.Stride
			for dx := 0; dx < dstW; dx++ {
				sx := sxMap[dx]
				yi := s.YOffset(sx, sy)
				ci := s.COffset(sx, sy)
				r, g, bl := color.YCbCrToRGB(s.Y[yi], s.Cb[ci], s.Cr[ci])
				di := dstRow + dx*4
				dst.Pix[di] = r
				dst.Pix[di+1] = g
				dst.Pix[di+2] = bl
				dst.Pix[di+3] = 255
			}
		}
		return dst
	default:
		for dy := 0; dy < dstH; dy++ {
			sy := b.Min.Y + int(float64(dy)*yRatio)
			if sy >= b.Max.Y {
				sy = b.Max.Y - 1
			}
			dstRow := dy * dst.Stride
			for dx := 0; dx < dstW; dx++ {
				r, g, bl, a := src.At(sxMap[dx], sy).RGBA()
				di := dstRow + dx*4
				dst.Pix[di] = uint8(r >> 8)
				dst.Pix[di+1] = uint8(g >> 8)
				dst.Pix[di+2] = uint8(bl >> 8)
				dst.Pix[di+3] = uint8(a >> 8)
			}
		}
		return dst
	}
}

func probeVideoDurationMs(ctx context.Context, path string) int64 {
	ffprobeBin := providers.FindBinary("ffprobe")
	if ffprobeBin == "" {
		return 0
	}
	cctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, ffprobeBin,
		"-v", "error",
		"-show_entries", "format=duration",
		"-of", "default=noprint_wrappers=1:nokey=1",
		path,
	)
	cmd.Env = providers.EnrichedEnv()
	out, err := cmd.Output()
	if err != nil {
		return 0
	}
	secs, pErr := strconv.ParseFloat(strings.TrimSpace(string(out)), 64)
	if pErr != nil || math.IsNaN(secs) || math.IsInf(secs, 0) || secs <= 0 || secs > 86_400_000 {
		return 0
	}
	return int64(secs * 1000.0)
}

// readJPEGExifOrientation extracts EXIF Orientation tag (1..8) from a JPEG file header.
// Returns 1 (normal) when absent or unreadable.
func readJPEGExifOrientation(path string) int {
	f, err := os.Open(path)
	if err != nil {
		return 1
	}
	defer f.Close()
	buf := make([]byte, 64*1024)
	n, _ := f.Read(buf)
	return parseJPEGExifOrientation(buf[:n])
}

func parseJPEGExifOrientation(data []byte) int {
	if len(data) < 12 || data[0] != 0xFF || data[1] != 0xD8 {
		return 1
	}
	i := 2
	for i+4 <= len(data) {
		if data[i] != 0xFF {
			break
		}
		for i < len(data) && data[i] == 0xFF {
			i++
		}
		if i >= len(data) {
			break
		}
		marker := data[i]
		i++
		if marker == 0xD9 || marker == 0xDA {
			break
		}
		if i+2 > len(data) {
			break
		}
		segLen := int(binary.BigEndian.Uint16(data[i : i+2]))
		if segLen < 2 || i+segLen > len(data) {
			break
		}
		seg := data[i+2 : i+segLen]
		i += segLen
		if marker != 0xE1 || len(seg) < 14 || !bytes.HasPrefix(seg, []byte("Exif\x00\x00")) {
			continue
		}
		tiff := seg[6:]
		var bo binary.ByteOrder
		if bytes.HasPrefix(tiff, []byte("II")) {
			bo = binary.LittleEndian
		} else if bytes.HasPrefix(tiff, []byte("MM")) {
			bo = binary.BigEndian
		} else {
			return 1
		}
		if bo.Uint16(tiff[2:4]) != 42 {
			return 1
		}
		ifdOff := int(bo.Uint32(tiff[4:8]))
		if ifdOff < 8 || ifdOff+2 > len(tiff) {
			return 1
		}
		numEntries := int(bo.Uint16(tiff[ifdOff : ifdOff+2]))
		entryOff := ifdOff + 2
		for e := 0; e < numEntries && entryOff+12 <= len(tiff); e++ {
			tag := bo.Uint16(tiff[entryOff : entryOff+2])
			if tag == 0x0112 {
				val := int(bo.Uint16(tiff[entryOff+8 : entryOff+10]))
				if val >= 1 && val <= 8 {
					return val
				}
				return 1
			}
			entryOff += 12
		}
		return 1
	}
	return 1
}

func applyExifOrientation(src image.Image, orientation int) image.Image {
	if src == nil || orientation <= 1 || orientation > 8 {
		return src
	}
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	if w <= 0 || h <= 0 {
		return src
	}
	dstW, dstH := w, h
	if orientation >= 5 {
		dstW, dstH = h, w
	}
	dst := image.NewRGBA(image.Rect(0, 0, dstW, dstH))
	dstIdx := func(x, y int) int {
		switch orientation {
		case 2: // Flip horizontal
			return y*dst.Stride + (w-1-x)*4
		case 3: // Rotate 180
			return (h-1-y)*dst.Stride + (w-1-x)*4
		case 4: // Flip vertical
			return (h-1-y)*dst.Stride + x*4
		case 5: // Transpose
			return x*dst.Stride + y*4
		case 6: // Rotate 90 CW
			return x*dst.Stride + (h-1-y)*4
		case 7: // Transverse
			return (w-1-x)*dst.Stride + (h-1-y)*4
		case 8: // Rotate 270 CW
			return (w-1-x)*dst.Stride + y*4
		default:
			return y*dst.Stride + x*4
		}
	}
	switch s := src.(type) {
	case *image.RGBA:
		for y := 0; y < h; y++ {
			srcRow := (b.Min.Y + y - s.Rect.Min.Y) * s.Stride
			for x := 0; x < w; x++ {
				si := srcRow + (b.Min.X+x-s.Rect.Min.X)*4
				di := dstIdx(x, y)
				dst.Pix[di] = s.Pix[si]
				dst.Pix[di+1] = s.Pix[si+1]
				dst.Pix[di+2] = s.Pix[si+2]
				dst.Pix[di+3] = s.Pix[si+3]
			}
		}
		return dst
	case *image.YCbCr:
		for y := 0; y < h; y++ {
			sy := b.Min.Y + y
			for x := 0; x < w; x++ {
				sx := b.Min.X + x
				yi := s.YOffset(sx, sy)
				ci := s.COffset(sx, sy)
				r, g, bl := color.YCbCrToRGB(s.Y[yi], s.Cb[ci], s.Cr[ci])
				di := dstIdx(x, y)
				dst.Pix[di] = r
				dst.Pix[di+1] = g
				dst.Pix[di+2] = bl
				dst.Pix[di+3] = 255
			}
		}
		return dst
	default:
		for y := 0; y < h; y++ {
			for x := 0; x < w; x++ {
				r, g, bl, a := src.At(b.Min.X+x, b.Min.Y+y).RGBA()
				di := dstIdx(x, y)
				dst.Pix[di] = uint8(r >> 8)
				dst.Pix[di+1] = uint8(g >> 8)
				dst.Pix[di+2] = uint8(bl >> 8)
				dst.Pix[di+3] = uint8(a >> 8)
			}
		}
		return dst
	}
}

// scorePosterFrame evaluates a decoded thumbnail frame's brightness & contrast so fade-from-black
// or solid-color intro frames are skipped in favor of a clear, representative video poster.
func scorePosterFrame(img image.Image) (score float64, acceptable bool) {
	if img == nil {
		return 0, false
	}
	b := img.Bounds()
	w, h := b.Dx(), b.Dy()
	if w <= 0 || h <= 0 {
		return 0, false
	}
	const samples = 24
	stepX := w / samples
	if stepX < 1 {
		stepX = 1
	}
	stepY := h / samples
	if stepY < 1 {
		stepY = 1
	}
	var sum, sumSq float64
	var count float64
	for y := b.Min.Y; y < b.Max.Y; y += stepY {
		for x := b.Min.X; x < b.Max.X; x += stepX {
			r, g, bl, _ := img.At(x, y).RGBA()
			rf := float64(r>>8) * 0.299
			gf := float64(g>>8) * 0.587
			bf := float64(bl>>8) * 0.114
			luma := rf + gf + bf
			sum += luma
			sumSq += luma * luma
			count++
		}
	}
	if count == 0 {
		return 0, false
	}
	mean := sum / count
	variance := sumSq/count - mean*mean
	if variance < 0 {
		variance = 0
	}
	std := math.Sqrt(variance)
	midTone := math.Min(mean, 255.0-mean)
	score = std + midTone*0.35
	acceptable = mean >= 22.0 && mean <= 242.0 && std >= 10.0
	return score, acceptable
}

func candidateVideoPosterOffsets(durationMs int64) []string {
	if durationMs <= 0 {
		return []string{"1.5", "3.5", "7.0", "0.5", ""}
	}
	durSec := float64(durationMs) / 1000.0
	if durSec <= 1.2 {
		return []string{fmt.Sprintf("%.2f", durSec*0.35), "0.0"}
	}
	raw := []float64{
		math.Min(1.5, durSec*0.12),
		math.Min(4.0, durSec*0.22),
		math.Min(10.0, durSec*0.38),
		durSec * 0.55,
		0.5,
		0.0,
	}
	out := make([]string, 0, len(raw))
	seen := make(map[string]struct{}, len(raw))
	for _, sec := range raw {
		if sec < 0 {
			sec = 0
		}
		if sec >= durSec-0.15 {
			sec = math.Max(0, durSec*0.5)
		}
		label := fmt.Sprintf("%.2f", sec)
		if _, dup := seen[label]; !dup {
			seen[label] = struct{}{}
			out = append(out, label)
		}
	}
	return out
}

func extractPosterWithFFmpeg(ctx context.Context, srcPath, dstJPG string, maxDim int, isVideo bool, durationMs int64) error {
	ffmpegBin := providers.FindBinary("ffmpeg")
	if ffmpegBin == "" {
		return exec.ErrNotFound
	}
	scaleFilter := fmt.Sprintf("scale='min(%d,iw)':'min(%d,ih)':force_original_aspect_ratio=decrease", maxDim, maxDim)
	tryAt := func(seek, outPath string) error {
		cctx, cancel := context.WithTimeout(ctx, 8*time.Second)
		defer cancel()
		args := []string{"-hide_banner", "-loglevel", "error", "-y"}
		if isVideo && seek != "" {
			args = append(args, "-ss", seek)
		}
		args = append(args, "-i", srcPath, "-frames:v", "1", "-vf", scaleFilter, "-q:v", "4", outPath)
		cmd := exec.CommandContext(cctx, ffmpegBin, args...)
		cmd.Env = providers.EnrichedEnv()
		return cmd.Run()
	}
	if !isVideo {
		return tryAt("", dstJPG)
	}
	offsets := candidateVideoPosterOffsets(durationMs)
	bestScore := -1.0
	var bestBytes []byte
	probePath := dstJPG + ".probe.jpg"
	defer func() { _ = os.Remove(probePath) }()
	for _, seek := range offsets {
		_ = os.Remove(probePath)
		if err := tryAt(seek, probePath); err != nil {
			continue
		}
		raw, rErr := os.ReadFile(probePath)
		if rErr != nil || len(raw) == 0 {
			continue
		}
		img, _, dErr := image.Decode(bytes.NewReader(raw))
		if dErr != nil || img == nil {
			if len(bestBytes) == 0 {
				bestBytes = raw
			}
			continue
		}
		score, ok := scorePosterFrame(img)
		if score > bestScore || len(bestBytes) == 0 {
			bestScore = score
			bestBytes = raw
		}
		if ok {
			break
		}
	}
	if len(bestBytes) > 0 {
		return os.WriteFile(dstJPG, bestBytes, 0o600)
	}
	return tryAt("", dstJPG)
}

func extractImageThumbWithSips(ctx context.Context, srcPath, dstJPG string, maxDim int) error {
	if runtime.GOOS != "darwin" {
		return fmt.Errorf("sips unavailable")
	}
	cctx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, "sips", "-s", "format", "jpeg", "-s", "formatOptions", "78", "-Z", strconv.Itoa(maxDim), srcPath, "--out", dstJPG)
	return cmd.Run()
}

// buildOrLoadAttachmentThumb generates (or loads cached) a small JPEG thumbnail for an image or video attachment.
func (s *Server) buildOrLoadAttachmentThumb(ctx context.Context, fullReal string, maxDim int) ([]byte, attachmentThumbMeta, error) {
	if maxDim <= 0 || maxDim > 1024 {
		maxDim = 480
	}
	srcStat, err := os.Stat(fullReal)
	if err != nil {
		return nil, attachmentThumbMeta{}, err
	}
	baseName := filepath.Base(fullReal)
	var sniff [512]byte
	sniffLen := 0
	if f, oErr := os.Open(fullReal); oErr == nil {
		sniffLen, _ = f.Read(sniff[:])
		_ = f.Close()
	}
	mimeType := detectAttachmentMimeType(baseName, sniff[:sniffLen])
	isImg := strings.HasPrefix(mimeType, "image/")
	isVid := strings.HasPrefix(mimeType, "video/")
	if !isImg && !isVid {
		return nil, attachmentThumbMeta{}, fmt.Errorf("thumbnail unsupported for %s", mimeType)
	}

	thumbsDir := filepath.Join(s.Store.UploadsDir(), ".thumbs")
	_ = os.MkdirAll(thumbsDir, 0o700)
	// Bump cache suffix to _v2 so previously cached black video posters or unrotated EXIF thumbs refresh cleanly.
	cacheKey := fmt.Sprintf("%s_%d_v2.jpg", sanitizeAttachmentFileName(baseName), maxDim)
	cachePath := filepath.Join(thumbsDir, cacheKey)
	metaPath := cachePath + ".json"

	if cStat, cErr := os.Stat(cachePath); cErr == nil && cStat.Size() > 0 && !cStat.ModTime().Before(srcStat.ModTime()) {
		if raw, rErr := os.ReadFile(cachePath); rErr == nil && len(raw) > 0 {
			var meta attachmentThumbMeta
			if mb, mErr := os.ReadFile(metaPath); mErr == nil {
				_ = json.Unmarshal(mb, &meta)
			}
			return raw, meta, nil
		}
	}

	// Singleflight deduplication per cacheKey so concurrent requests for the same image/video
	// decode or invoke ffmpeg only once.
	s.thumbFlightMu.Lock()
	if s.thumbFlights == nil {
		s.thumbFlights = make(map[string]*thumbFlight)
	}
	if fl, ok := s.thumbFlights[cacheKey]; ok {
		s.thumbFlightMu.Unlock()
		select {
		case <-fl.done:
			return fl.raw, fl.meta, fl.err
		case <-ctx.Done():
			return nil, attachmentThumbMeta{}, ctx.Err()
		}
	}
	fl := &thumbFlight{done: make(chan struct{})}
	s.thumbFlights[cacheKey] = fl
	s.thumbFlightMu.Unlock()

	defer func() {
		s.thumbFlightMu.Lock()
		delete(s.thumbFlights, cacheKey)
		s.thumbFlightMu.Unlock()
		close(fl.done)
	}()

	// Re-check disk cache once inside leader in case a previous leader just finished.
	if cStat, cErr := os.Stat(cachePath); cErr == nil && cStat.Size() > 0 && !cStat.ModTime().Before(srcStat.ModTime()) {
		if raw, rErr := os.ReadFile(cachePath); rErr == nil && len(raw) > 0 {
			var meta attachmentThumbMeta
			if mb, mErr := os.ReadFile(metaPath); mErr == nil {
				_ = json.Unmarshal(mb, &meta)
			}
			fl.raw, fl.meta = raw, meta
			return raw, meta, nil
		}
	}

	workCtx, workCancel := context.WithTimeout(context.WithoutCancel(ctx), 20*time.Second)
	defer workCancel()

	var meta attachmentThumbMeta
	tmpPath := fmt.Sprintf("%s.tmp_%d", cachePath, time.Now().UnixNano())
	defer func() { _ = os.Remove(tmpPath) }()

	generated := false
	var memRaw []byte
	if isImg {
		// Fast stdlib path for PNG/JPEG/GIF (zero subprocess overhead): downscale BEFORE applying EXIF
		// orientation so 12MP phone photos rotate a <=320px bitmap (~100x faster, identical dimensions).
		if f, oErr := os.Open(fullReal); oErr == nil {
			img, format, dErr := image.Decode(f)
			_ = f.Close()
			if dErr == nil && img != nil {
				scaled := downscaleImageBilinear(img, maxDim)
				if format == "jpeg" {
					scaled = applyExifOrientation(scaled, readJPEGExifOrientation(fullReal))
				}
				meta.Width = scaled.Bounds().Dx()
				meta.Height = scaled.Bounds().Dy()
				var buf bytes.Buffer
				if eErr := jpeg.Encode(&buf, scaled, &jpeg.Options{Quality: 80}); eErr == nil && buf.Len() > 0 {
					encoded := bytes.Clone(buf.Bytes())
					if wErr := os.WriteFile(tmpPath, encoded, 0o600); wErr == nil {
						memRaw = encoded
						generated = true
					}
				}
			}
		}
		if !generated {
			if extractPosterWithFFmpeg(workCtx, fullReal, tmpPath, maxDim, false, 0) == nil {
				if st, sErr := os.Stat(tmpPath); sErr == nil && st.Size() > 0 {
					generated = true
				}
			}
		}
		if !generated {
			if extractImageThumbWithSips(workCtx, fullReal, tmpPath, maxDim) == nil {
				if st, sErr := os.Stat(tmpPath); sErr == nil && st.Size() > 0 {
					generated = true
				}
			}
		}
	} else if isVid {
		meta.DurationMs = probeVideoDurationMs(workCtx, fullReal)
		if extractPosterWithFFmpeg(workCtx, fullReal, tmpPath, maxDim, true, meta.DurationMs) == nil {
			if st, sErr := os.Stat(tmpPath); sErr == nil && st.Size() > 0 {
				generated = true
			}
		}
	}

	if !generated {
		fl.err = fmt.Errorf("failed to generate thumbnail")
		return nil, meta, fl.err
	}
	var raw []byte
	if len(memRaw) > 0 {
		raw = memRaw
	} else {
		var err error
		raw, err = os.ReadFile(tmpPath)
		if err != nil || len(raw) == 0 {
			fl.err = fmt.Errorf("failed to read thumbnail")
			return nil, meta, fl.err
		}
		if cfg, _, cErr := image.DecodeConfig(bytes.NewReader(raw)); cErr == nil {
			meta.Width = cfg.Width
			meta.Height = cfg.Height
		}
	}
	_ = os.Chmod(tmpPath, 0o600)
	_ = os.Rename(tmpPath, cachePath)
	if mb, mErr := json.Marshal(meta); mErr == nil {
		_ = os.WriteFile(metaPath, mb, 0o600)
	}
	fl.raw, fl.meta = raw, meta
	return raw, meta, nil
}

func (s *Server) serveAttachmentThumbHTTP(w http.ResponseWriter, r *http.Request, fileName string) {
	fullReal, err := s.resolveSafeUploadFile(fileName)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	maxDim := 480
	rawD := strings.TrimSpace(r.URL.Query().Get("maxDim"))
	if rawD == "" {
		// Backward compatibility for older Android/Linux clients that sent ?w=<px>.
		rawD = strings.TrimSpace(r.URL.Query().Get("w"))
	}
	if rawD != "" {
		if v, pErr := strconv.Atoi(rawD); pErr == nil && v >= 64 && v <= 1024 {
			maxDim = v
		}
	}
	raw, meta, err := s.buildOrLoadAttachmentThumb(r.Context(), fullReal, maxDim)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Content-Length", strconv.Itoa(len(raw)))
	w.Header().Set("Cache-Control", "private, max-age=86400")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; sandbox")
	if meta.DurationMs > 0 {
		w.Header().Set("X-Milo-Duration-Ms", strconv.FormatInt(meta.DurationMs, 10))
	}
	if meta.Width > 0 {
		w.Header().Set("X-Milo-Thumb-Width", strconv.Itoa(meta.Width))
	}
	if meta.Height > 0 {
		w.Header().Set("X-Milo-Thumb-Height", strconv.Itoa(meta.Height))
	}
	if r.Method == http.MethodHead {
		w.WriteHeader(http.StatusOK)
		return
	}
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(raw)
}

func (s *Server) handleAttachmentThumbRPC(ctx context.Context, rawParams json.RawMessage) (any, string) {
	var p struct {
		FileName string `json:"fileName"`
		Path     string `json:"path"`
		MaxDim   int    `json:"maxDim"`
	}
	_ = json.Unmarshal(rawParams, &p)
	name := strings.TrimSpace(p.FileName)
	if name == "" {
		name = strings.TrimSpace(p.Path)
	}
	fullReal, err := s.resolveSafeUploadFile(name)
	if err != nil {
		return nil, err.Error()
	}
	raw, meta, err := s.buildOrLoadAttachmentThumb(ctx, fullReal, p.MaxDim)
	if err != nil {
		return nil, err.Error()
	}
	return map[string]any{
		"ok":         true,
		"fileName":   filepath.Base(fullReal),
		"mimeType":   "image/jpeg",
		"sizeBytes":  int64(len(raw)),
		"width":      meta.Width,
		"height":     meta.Height,
		"durationMs": meta.DurationMs,
		"dataBase64": base64.StdEncoding.EncodeToString(raw),
	}, ""
}
