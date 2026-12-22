package fakegateway

import (
	"bytes"
	"encoding/base64"
	"image"
	"image/color"
	"image/draw"
	"image/jpeg"
	"time"
)

// Hermes' desktop as v1.0.8's display.status and display.thumbnail show it
// (tui_gateway/methods_display.py, bots/desktop): running, the agent holding the lease, and a JPEG
// grab of at most 960×600. The fake's screen has a window and a bar along the top whose clock
// block moves each second, so a viewer can tell the picture is live.

func (s *Server) displayCall(method string) map[string]any {
	if method == "display.thumbnail" {
		return map[string]any{"data_url": "data:image/jpeg;base64," + base64.StdEncoding.EncodeToString(desktopFrame(time.Now()))}
	}
	return map[string]any{
		"profile": "default", "supported": true, "installed": true, "missing": []string{}, "running": true,
		"pid": 4242, "display": ":7", "socket": nil, "geometry": "1280x800", "install_command": nil,
		"browser": "chromium", "blocker": nil, "memory_available_mb": 1800, "memory_limit_mb": 4096,
		"placement": "gateway", "image_switch": nil, "profile_key": "default",
		"lease": map[string]any{"holder": "agent", "viewer_id": nil, "viewer_hash": nil, "since": 1.79e9, "reason": "", "epoch": 3},
	}
}

func desktopFrame(now time.Time) []byte {
	const w, h = 960, 600
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	fill := func(r image.Rectangle, c color.RGBA) { draw.Draw(img, r, &image.Uniform{c}, image.Point{}, draw.Src) }
	fill(img.Bounds(), color.RGBA{0x2b, 0x4c, 0x6f, 0xff})                   // the wallpaper
	fill(image.Rect(0, 0, w, 28), color.RGBA{0x1d, 0x1f, 0x24, 0xff})        // the panel
	fill(image.Rect(120, 90, 840, 520), color.RGBA{0xf4, 0xf4, 0xf2, 0xff})  // a window
	fill(image.Rect(120, 90, 840, 122), color.RGBA{0xd8, 0xdb, 0xe0, 0xff})  // its title bar
	fill(image.Rect(150, 150, 560, 170), color.RGBA{0x9a, 0xa3, 0xad, 0xff}) // lines of text
	fill(image.Rect(150, 190, 700, 210), color.RGBA{0x9a, 0xa3, 0xad, 0xff})
	fill(image.Rect(150, 230, 480, 250), color.RGBA{0x9a, 0xa3, 0xad, 0xff})
	x := 300 + (now.Second()%30)*20 // the clock block, one step a second
	fill(image.Rect(x, 6, x+40, 22), color.RGBA{0x8c, 0xd0, 0x9a, 0xff})
	var buf bytes.Buffer
	_ = jpeg.Encode(&buf, img, &jpeg.Options{Quality: 72})
	return buf.Bytes()
}
