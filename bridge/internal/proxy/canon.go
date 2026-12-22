package proxy

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"strings"
	"unicode"
)

// The bridge must judge exactly the frame the gateway acts on. encoding/json and Python's json
// read some bytes differently: Go matches keys regardless of case and keeps the last of two,
// Python keeps them apart; Python accepts NaN and lone surrogates, Go doesn't. So an app frame is
// parsed once here, strictly, and what the gateway receives is the bridge's own encoding of the
// value its rules checked, never the app's bytes.

// maxFrameDepth bounds nesting; nothing the app sends goes deeper than a few levels.
const maxFrameDepth = 32

var errFrame = errors.New("malformed frame")

// strictValue parses one JSON value and nothing after it. Objects are map[string]any, numbers
// json.Number. It refuses an object with two keys that are equal ignoring case (as Go folds them).
func strictValue(raw []byte) (any, error) {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	v, err := readValue(dec, 0)
	if err != nil {
		return nil, err
	}
	if _, err := dec.Token(); err != io.EOF {
		return nil, errFrame
	}
	return v, nil
}

func readValue(dec *json.Decoder, depth int) (any, error) {
	if depth > maxFrameDepth {
		return nil, errFrame
	}
	tok, err := dec.Token()
	if err != nil {
		return nil, errFrame
	}
	switch t := tok.(type) {
	case json.Delim:
		switch t {
		case '{':
			obj := map[string]any{}
			folded := map[string]bool{}
			for dec.More() {
				kt, err := dec.Token()
				if err != nil {
					return nil, errFrame
				}
				k, ok := kt.(string)
				if !ok || folded[foldKey(k)] {
					return nil, errFrame
				}
				folded[foldKey(k)] = true
				v, err := readValue(dec, depth+1)
				if err != nil {
					return nil, err
				}
				obj[k] = v
			}
			if _, err := dec.Token(); err != nil {
				return nil, errFrame
			}
			return obj, nil
		case '[':
			arr := []any{}
			for dec.More() {
				v, err := readValue(dec, depth+1)
				if err != nil {
					return nil, err
				}
				arr = append(arr, v)
			}
			if _, err := dec.Token(); err != nil {
				return nil, errFrame
			}
			return arr, nil
		}
		return nil, errFrame
	default:
		return t, nil
	}
}

// foldKey is k with every rune replaced by the smallest rune of its case-folding orbit: two keys
// encoding/json would match to the same field (including the Kelvin sign and long s) fold alike.
func foldKey(k string) string {
	return strings.Map(func(r rune) rune {
		least := r
		for f := unicode.SimpleFold(r); f != r; f = unicode.SimpleFold(f) {
			if f < least {
				least = f
			}
		}
		return least
	}, k)
}

// appFrame is an app frame the bridge parsed: its fields as values, never raw bytes.
type appFrame struct {
	id       any // string, json.Number or nil
	hasID    bool
	method   string
	params   map[string]any
	hasError bool
	// result answers a server request; only a device.* one is forwarded (device.go).
	result    any
	hasResult bool
}

// parseAppFrame reads an app frame strictly: a single JSON-RPC 2.0 object with only the keys
// JSON-RPC defines, each of the right type. A response to a server request declines it
// (an error); only a device.* request may be answered with a result (device.go).
func parseAppFrame(raw []byte) (*appFrame, error) {
	v, err := strictValue(raw)
	if err != nil {
		return nil, err
	}
	obj, ok := v.(map[string]any)
	if !ok {
		return nil, errFrame
	}
	f := &appFrame{}
	for k, val := range obj {
		switch k {
		case "jsonrpc":
			if val != "2.0" {
				return nil, errFrame
			}
		case "id":
			switch val.(type) {
			case string, json.Number, nil:
				f.id, f.hasID = val, true
			default:
				return nil, errFrame
			}
		case "method":
			s, ok := val.(string)
			if !ok || s == "" {
				return nil, errFrame
			}
			f.method = s
		case "params":
			p, ok := val.(map[string]any)
			if !ok {
				return nil, errFrame
			}
			f.params = p
		case "error":
			e, ok := val.(map[string]any)
			if !ok {
				return nil, errFrame
			}
			if _, ok := e["code"].(json.Number); !ok {
				return nil, errFrame
			}
			f.hasError = true
		case "result":
			f.result, f.hasResult = val, true
		default:
			return nil, errFrame
		}
	}
	// A response carries an id and exactly one of error and result; a request neither.
	if f.method == "" && (!f.hasID || f.hasError == f.hasResult) {
		return nil, errFrame
	}
	if f.method != "" && (f.hasError || f.hasResult) {
		return nil, errFrame
	}
	if f.params == nil {
		f.params = map[string]any{}
	}
	return f, nil
}

// isRequest is a method call that expects a reply.
func (f *appFrame) isRequest() bool { return f.method != "" && f.hasID && f.id != nil }

// paramsJSON is the bridge's encoding of the params its rules read.
func (f *appFrame) paramsJSON() json.RawMessage {
	b, _ := json.Marshal(f.params)
	return b
}

// idJSON is the id as the reply carries it.
func (f *appFrame) idJSON() json.RawMessage {
	b, _ := json.Marshal(f.id)
	return b
}

// encode is what the gateway receives: the checked value, re-encoded.
func encode(v any) []byte {
	b, _ := json.Marshal(v)
	return b
}
