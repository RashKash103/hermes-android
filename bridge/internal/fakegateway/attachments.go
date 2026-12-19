package fakegateway

import (
	"encoding/base64"
	"fmt"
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

// takeAttached empties the queue for a turn, as prompt.submit does.
func (s *Server) takeAttached(sess *session) []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := sess.attached
	sess.attached = nil
	return out
}
