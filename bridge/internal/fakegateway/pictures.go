package fakegateway

import (
	"bytes"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"image"
	"image/color"
	"image/png"
	"time"
)

// fakePicture is one picture the hermes-android plugin's make_image kept (pictures.py).
type fakePicture struct {
	id, prompt, shape string
	at                float64
	data              []byte
}

func (p fakePicture) public() map[string]any {
	return map[string]any{"id": p.id, "prompt": p.prompt, "shape": p.shape, "mime": "image/png", "created_at": p.at, "bytes": len(p.data)}
}

// drawPicture is a small gradient in the shape asked for: a real PNG the app can show.
func drawPicture(shape string) []byte {
	w, h := 96, 96
	switch shape {
	case "landscape":
		w, h = 128, 72
	case "portrait":
		w, h = 72, 128
	}
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, color.RGBA{shade(40 + x*160/w), shade(120 + y*100/h), 90, 255})
		}
	}
	var b bytes.Buffer
	_ = png.Encode(&b, img)
	return b.Bytes()
}

func (s *Server) pictureCall(name string, params []byte) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	switch name {
	case "make_image":
		var p struct {
			Prompt string `json:"prompt"`
			Shape  string `json:"shape"`
		}
		if e := decode(params, []string{"prompt", "shape"}, &p); e != nil {
			return nil, e
		}
		if p.Shape == "" {
			p.Shape = "square"
		}
		raw := make([]byte, 8)
		_, _ = rand.Read(raw)
		pic := fakePicture{"p_" + hex.EncodeToString(raw), p.Prompt, p.Shape, float64(time.Now().UnixMilli()) / 1000, drawPicture(p.Shape)}
		s.pictures = append(s.pictures, pic)
		return map[string]any{"picture": pic.public()}, nil
	case "pictures":
		out := []map[string]any{}
		for i := len(s.pictures) - 1; i >= 0; i-- {
			out = append(out, s.pictures[i].public())
		}
		return map[string]any{"available": true, "pictures": out}, nil
	}
	var p struct {
		ID string `json:"id"`
	}
	if e := decode(params, []string{"id"}, &p); e != nil {
		return nil, e
	}
	for i, pic := range s.pictures {
		if pic.id != p.ID {
			continue
		}
		if name == "delete_picture" {
			s.pictures = append(s.pictures[:i], s.pictures[i+1:]...)
			return map[string]any{"deleted": true}, nil
		}
		return map[string]any{"picture": pic.public(), "data": base64.StdEncoding.EncodeToString(pic.data)}, nil
	}
	return map[string]any{"error": "there's no such picture"}, nil
}

// shade is v as a colour channel, held to 0-255.
func shade(v int) uint8 {
	return uint8(max(0, min(255, v))) //nolint:gosec // held to a byte's range above
}
