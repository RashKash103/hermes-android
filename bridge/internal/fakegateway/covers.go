package fakegateway

import (
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"image"
	"image/color"
	"image/png"
	"strings"
)

// fakeCover stands in for plugin.hermes-android.image: a poster-shaped gradient whose colours
// come from the URL, so each cover looks different and the same URL always looks the same.
func fakeCover(url string) map[string]any {
	if !strings.HasPrefix(url, "https://") {
		return map[string]any{"error": "only https URLs"}
	}
	sum := sha256.Sum256([]byte(url))
	top := color.RGBA{sum[0], sum[1], sum[2], 255}
	bottom := color.RGBA{sum[3] / 3, sum[4] / 3, sum[5] / 3, 255}
	const w, h = 200, 300
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		t := float64(y) / h
		c := color.RGBA{
			uint8(float64(top.R)*(1-t) + float64(bottom.R)*t),
			uint8(float64(top.G)*(1-t) + float64(bottom.G)*t),
			uint8(float64(top.B)*(1-t) + float64(bottom.B)*t),
			255,
		}
		for x := 0; x < w; x++ {
			img.Set(x, y, c)
		}
	}
	// A pale disc, so it reads as art rather than a swatch.
	cx, cy, r := w/2, h*2/5, w/4
	for y := cy - r; y <= cy+r; y++ {
		for x := cx - r; x <= cx+r; x++ {
			if (x-cx)*(x-cx)+(y-cy)*(y-cy) <= r*r {
				c := img.RGBAAt(x, y)
				img.Set(x, y, color.RGBA{c.R/2 + 110, c.G/2 + 110, c.B/2 + 110, 255})
			}
		}
	}
	var buf bytes.Buffer
	_ = png.Encode(&buf, img)
	return map[string]any{"mime": "image/png", "data_base64": base64.StdEncoding.EncodeToString(buf.Bytes())}
}
