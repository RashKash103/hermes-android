package fakegateway

// artifactDemo is a reply with one block of each kind the app shows rendered ("/artifacts").
const artifactDemo = "\n\nHere is the plan as a diagram:\n\n" +
	"```mermaid\n" +
	"flowchart LR\n" +
	"  A[Seeds] --> B[Seedlings]\n" +
	"  B --> C{Frost over?}\n" +
	"  C -- yes --> D[Plant out]\n" +
	"  C -- no --> B\n" +
	"```\n\n" +
	"Expected harvest by month:\n\n" +
	"```vega-lite\n" +
	`{"title": "Tomato harvest", "data": {"values": [` +
	`{"month": "Jul", "kg": 2}, {"month": "Aug", "kg": 9}, {"month": "Sep", "kg": 6}]},` +
	` "mark": "bar", "encoding": {"x": {"field": "month", "type": "ordinal", "sort": null},` +
	` "y": {"field": "kg", "type": "quantitative"}}}` + "\n" +
	"```\n\n" +
	"A badge:\n\n" +
	"```svg\n" +
	`<svg xmlns="http://www.w3.org/2000/svg" width="120" height="120"><title>Garden badge</title>` +
	`<circle cx="60" cy="60" r="50" fill="#4caf50"/><text x="60" y="68" font-size="24" text-anchor="middle" fill="#fff">Grow</text></svg>` + "\n" +
	"```\n\n" +
	"And a planting timer:\n\n" +
	"```html\n" +
	`<!DOCTYPE html><html><head><title>Planting timer</title></head><body style="font-family:sans-serif">` +
	`<h2>Days to planting</h2><p id="d">…</p>` +
	`<script>document.getElementById("d").textContent = 42 + " days";` +
	`fetch("https://example.com/leak").then(() => document.body.append(" (network reached!)"), () => document.body.append(" (offline, as it should be)"));</script>` +
	`</body></html>` + "\n" +
	"```\n"
