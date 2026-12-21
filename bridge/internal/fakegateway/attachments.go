package fakegateway

import (
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"net/http"
	"path"
	"strings"
)

// Files queued for a session's next turn, as Hermes keeps them (methods_prompt.py attach handlers):
// the reply names a gateway path, and the next prompt.submit takes the queue.

func (s *Server) attachBytes(sessionID, kind, b64, filename string) (any, *rpcError) {
	data, err := base64.StdEncoding.DecodeString(b64)
	if err != nil || len(data) == 0 {
		return nil, &rpcError{Code: 4017, Message: kind + " is empty or not base64"}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[sessionID]
	if sess == nil || sess.deleted {
		return nil, refusal("not_found", nil)
	}
	name := path.Base(strings.TrimSpace(filename))
	if name == "." || name == "/" || name == "" {
		name = "upload"
	}
	p := fmt.Sprintf("/home/hermes/.hermes/sessions/%s/%s/%d_%s", sessionID, kind, len(sess.attached)+1, name)
	if kind == "image" {
		// Where Hermes keeps it once sent: its store of inputs, by the bytes' hash.
		sum := sha256.Sum256(data)
		digest := hex.EncodeToString(sum[:])
		p = fmt.Sprintf("%s/%s/upload_%d%s", nativeInputs, digest, len(sess.attached)+1, path.Ext(name))
		if s.inputs == nil {
			s.inputs = map[string][]byte{}
		}
		s.inputs[p] = data
	}
	sess.attached = append(sess.attached, p)
	out := map[string]any{"attached": true, "path": p, "name": path.Base(p), "count": len(sess.attached),
		"bytes": len(data), "text": fmt.Sprintf("[User attached %s: %s]", kind, path.Base(p))}
	if kind != "image" {
		out["kind"] = kind
	}
	return out, nil
}

func (s *Server) attachFile(sessionID, dataURL, name string) (any, *rpcError) {
	comma := strings.IndexByte(dataURL, ',')
	if !strings.HasPrefix(dataURL, "data:") || comma < 0 {
		return nil, &rpcError{Code: 5028, Message: "data_url must be a data: URL"}
	}
	if _, err := base64.StdEncoding.DecodeString(dataURL[comma+1:]); err != nil {
		return nil, &rpcError{Code: 5028, Message: "data_url is not base64"}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[sessionID]
	if sess == nil || sess.deleted {
		return nil, refusal("not_found", nil)
	}
	name = path.Base(strings.TrimSpace(name))
	if name == "." || name == "/" || name == "" {
		name = "upload"
	}
	ref := "uploads/" + name
	return map[string]any{"attached": true, "name": name, "path": "/workspace/" + ref, "ref_path": ref,
		"ref_text": "@file:" + ref, "uploaded": true}, nil
}

func (s *Server) detach(sessionID, p string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[sessionID]
	if sess == nil || sess.deleted {
		return nil, refusal("not_found", nil)
	}
	kept := sess.attached[:0]
	for _, a := range sess.attached {
		if a != p {
			kept = append(kept, a)
		}
	}
	detached := len(kept) != len(sess.attached)
	sess.attached = kept
	return map[string]any{"detached": detached, "count": len(kept)}, nil
}

// nativeInputs is where Hermes keeps what messages carried (gateway/session_ingress_media.py).
const nativeInputs = "/opt/data/cache/documents/native-inputs"

// withImageRefs is the message as Hermes saves it: an @image line per picture, after the text
// (tui_gateway/session_history.py _build_persist_message_with_image_refs).
func withImageRefs(text string, attached []string) string {
	var refs []string
	for _, a := range attached {
		if strings.HasPrefix(a, nativeInputs+"/") {
			refs = append(refs, "@image:"+a)
		}
	}
	if len(refs) == 0 {
		return text
	}
	if text == "" {
		return strings.Join(refs, "\n")
	}
	return text + "\n" + strings.Join(refs, "\n")
}

// inputImage is the hermes-android plugin's input_image: a picture a message carried.
func (s *Server) inputImage(p string) map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	data, ok := s.inputs[p]
	if !ok {
		return map[string]any{"error": "That picture is gone."}
	}
	return map[string]any{"mime": http.DetectContentType(data), "data_base64": base64.StdEncoding.EncodeToString(data)}
}

// takeAttached empties the queue for a turn, as prompt.submit does.
func (s *Server) takeAttached(sess *session) []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := sess.attached
	sess.attached = nil
	return out
}
