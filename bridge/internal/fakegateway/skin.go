package fakegateway

import "fmt"

// defaultSkin is the part of Hermes' built-in "default" skin a phone uses: its colours and, for the
// thinking phrase, its spinner (hermes_cli/skin_engine.py, agent/display.py THINKING_VERBS).
// skin_payload (tui_gateway/change_watcher.py) sends name, colors, light_colors, dark_colors and
// more; the spinner itself never leaves the gateway, only the phrases built from it.
func defaultSkin() fakeSkin {
	return fakeSkin{
		payload: map[string]any{
			"name": "default",
			"colors": map[string]any{"banner_border": "#CD7F32", "banner_title": "#FFD700", "banner_accent": "#FFBF00",
				"banner_dim": "#B8860B", "banner_text": "#FFF8DC", "ui_accent": "#FFBF00"},
			"light_colors": map[string]any{"banner_title": "#C8961E", "banner_accent": "#D89B04", "banner_dim": "#B8860B",
				"banner_text": "#5C4718", "ui_accent": "#D89B04"},
			"dark_colors": map[string]any{},
		},
		face: "(◔_◔)", verbs: []string{"pondering", "contemplating", "musing", "cogitating"},
	}
}

// aresSkin is Hermes' built-in "ares" skin, which the /events demo switches to.
func aresSkin() fakeSkin {
	return fakeSkin{
		payload: map[string]any{
			"name": "ares", "colors": map[string]any{"banner_title": "#C0392B"},
			"light_colors": map[string]any{}, "dark_colors": map[string]any{"banner_title": "#FF8A80"},
		},
		face: "(⚔)", verbs: []string{"forging", "marching", "sizing the field", "holding the line"},
	}
}

type fakeSkin struct {
	payload map[string]any
	face    string
	verbs   []string
}

// phrase is the thinking.delta text Hermes sends when model call n starts: f"{face} {verb}...".
func (k fakeSkin) phrase(n int) string {
	return fmt.Sprintf("%s %s...", k.face, k.verbs[n%len(k.verbs)])
}
