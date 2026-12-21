// Renders one artifact in the app's Material 3 look. The app calls renderArtifact once the page
// loads, then reads document.body.dataset.ready to know when to show it; nothing calls back.
"use strict";

// The app's colour scheme as CSS custom properties: --md-primary, --md-on-surface, ...
function applyTheme(theme) {
  const root = document.documentElement;
  root.style.colorScheme = theme.dark ? "dark" : "light";
  for (const [name, value] of Object.entries(theme.colors)) root.style.setProperty("--md-" + name, value);
}

function showError(out, e) {
  out.className = "";
  out.innerHTML = "";
  const p = document.createElement("p");
  p.className = "error";
  p.textContent = "Couldn't show this: " + (e && e.message ? e.message : String(e));
  out.appendChild(p);
}

// RFC 4180-ish: quoted fields, doubled quotes, commas and newlines inside quotes.
function parseCsv(text) {
  const rows = [];
  let row = [], cell = "", quoted = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (quoted) {
      if (c === '"' && text[i + 1] === '"') { cell += '"'; i++; }
      else if (c === '"') quoted = false;
      else cell += c;
    } else if (c === '"') quoted = true;
    else if (c === ",") { row.push(cell); cell = ""; }
    else if (c === "\n" || c === "\r") {
      if (c === "\r" && text[i + 1] === "\n") i++;
      row.push(cell); rows.push(row); row = []; cell = "";
    } else cell += c;
  }
  if (cell !== "" || row.length) { row.push(cell); rows.push(row); }
  return rows;
}

function mermaidTheme(c, dark) {
  return {
    darkMode: dark,
    background: "transparent",
    fontFamily: "Roboto, system-ui, sans-serif",
    fontSize: "15px",
    primaryColor: c["primary-container"],
    primaryTextColor: c["on-primary-container"],
    primaryBorderColor: c["primary-container"],
    secondaryColor: c["secondary-container"],
    secondaryTextColor: c["on-secondary-container"],
    secondaryBorderColor: c["secondary-container"],
    tertiaryColor: c["tertiary-container"],
    tertiaryTextColor: c["on-tertiary-container"],
    tertiaryBorderColor: c["tertiary-container"],
    mainBkg: c["primary-container"],
    nodeBorder: c["primary-container"],
    nodeTextColor: c["on-primary-container"],
    lineColor: c["outline"],
    textColor: c["on-surface"],
    titleColor: c["on-surface"],
    clusterBkg: c["surface-container-high"],
    clusterBorder: c["outline-variant"],
    edgeLabelBackground: c["surface-container-high"],
    actorBkg: c["primary-container"],
    actorBorder: c["primary-container"],
    actorTextColor: c["on-primary-container"],
    actorLineColor: c["outline"],
    signalColor: c["on-surface"],
    signalTextColor: c["on-surface"],
    labelBoxBkgColor: c["secondary-container"],
    labelBoxBorderColor: c["secondary-container"],
    labelTextColor: c["on-secondary-container"],
    noteBkgColor: c["tertiary-container"],
    noteBorderColor: c["tertiary-container"],
    noteTextColor: c["on-tertiary-container"],
    pie1: c["primary"], pie2: c["tertiary"], pie3: c["secondary"], pie4: c["primary-container"],
    pie5: c["tertiary-container"], pie6: c["secondary-container"],
    pieStrokeColor: c["surface-container"],
    pieOuterStrokeColor: c["surface-container"],
    pieTitleTextColor: c["on-surface"],
    pieSectionTextColor: c["on-primary"],
    pieLegendTextColor: c["on-surface-variant"],
    git0: c["primary"], git1: c["tertiary"], git2: c["secondary"],
  };
}

function vegaConfig(c) {
  const ink = c["on-surface-variant"];
  return {
    background: "transparent",
    font: "Roboto, system-ui, sans-serif",
    padding: 4,
    view: { stroke: null },
    title: { color: c["on-surface"], fontSize: 20, fontWeight: 400, anchor: "start", offset: 16, subtitleColor: ink },
    axis: {
      labelColor: ink, titleColor: ink, labelFontSize: 12, titleFontSize: 12, titleFontWeight: 500,
      domain: false, ticks: false, labelPadding: 8, titlePadding: 12,
      gridColor: c["outline-variant"], gridDash: [4, 4],
    },
    axisX: { grid: false, domain: true, domainColor: c["outline-variant"], labelAngle: 0, labelLimit: 96 },
    axisBand: { grid: false },
    legend: { labelColor: ink, titleColor: ink, labelFontSize: 12, titleFontWeight: 500, symbolType: "circle", orient: "bottom" },
    range: { category: [c["primary"], c["tertiary"], c["secondary"], c["error"], c["on-primary-container"], c["on-tertiary-container"]] },
    mark: { color: c["primary"] },
    bar: { fill: c["primary"], cornerRadiusEnd: 8 },
    line: { stroke: c["primary"], strokeWidth: 3, strokeCap: "round", strokeJoin: "round" },
    point: { filled: true, size: 60 },
    area: { fill: c["primary"], fillOpacity: 0.24, line: { stroke: c["primary"], strokeWidth: 3 } },
    arc: { stroke: c["surface-container"], strokeWidth: 2, cornerRadius: 6 },
    rect: { cornerRadius: 4 },
    text: { color: c["on-surface"] },
  };
}

// A Material base for plain HTML: the page's own styles come after it and win. Authors can use
// the same tokens as --md-sys-color-*.
function materialBase(c, dark) {
  const vars = Object.entries(c).map(([k, v]) => `--md-sys-color-${k}:${v};`).join("");
  return `<style data-material-base>
:root{color-scheme:${dark ? "dark" : "light"};${vars}accent-color:${c.primary}}
html{-webkit-text-size-adjust:100%}
body{margin:0;padding:16px 20px 32px;background:${c.surface};color:${c["on-surface"]};font:400 16px/24px Roboto,system-ui,sans-serif;letter-spacing:.5px}
h1{font-size:32px;line-height:40px;font-weight:400;letter-spacing:0;margin:8px 0 16px}
h2{font-size:24px;line-height:32px;font-weight:400;letter-spacing:0;margin:24px 0 12px}
h3{font-size:22px;line-height:28px;font-weight:400;letter-spacing:0;margin:20px 0 8px}
h4,h5,h6{font-size:16px;line-height:24px;font-weight:500;letter-spacing:.15px;margin:16px 0 8px}
p{margin:0 0 12px}
a{color:${c.primary}}
small,figcaption,.caption{color:${c["on-surface-variant"]};font-size:12px;line-height:16px;letter-spacing:.4px}
button,input[type=button],input[type=submit],input[type=reset]{font:500 14px/20px Roboto,sans-serif;letter-spacing:.1px;border:0;border-radius:20px;min-height:40px;padding:10px 24px;background:${c.primary};color:${c["on-primary"]};cursor:pointer}
button:active{filter:brightness(.92)}
button:disabled{background:${c["on-surface"]}1f;color:${c["on-surface"]}61}
input:not([type=button]):not([type=submit]):not([type=reset]):not([type=checkbox]):not([type=radio]):not([type=range]),select,textarea{font:400 16px/24px Roboto,sans-serif;color:${c["on-surface"]};background:transparent;border:1px solid ${c.outline};border-radius:4px;padding:12px 16px;box-sizing:border-box;max-width:100%}
input:focus,select:focus,textarea:focus{outline:2px solid ${c.primary};outline-offset:-2px;border-color:transparent}
label{color:${c["on-surface-variant"]};font-size:14px}
table{border-collapse:collapse;width:100%;font-size:14px;line-height:20px;background:${c["surface-container"]};border-radius:16px;overflow:hidden}
th{text-align:left;font-weight:500;color:${c["on-surface-variant"]};background:${c["surface-container-high"]}}
th,td{padding:12px 16px;border-bottom:1px solid ${c["outline-variant"]}}
tr:last-child td{border-bottom:0}
code,kbd,samp{font-family:monospace;font-size:14px;background:${c["surface-container-high"]};border-radius:6px;padding:2px 6px}
pre{background:${c["surface-container-high"]};border-radius:16px;padding:16px;overflow:auto}
pre code{background:none;padding:0}
hr{border:0;border-top:1px solid ${c["outline-variant"]};margin:24px 0}
blockquote{margin:12px 0;padding:4px 16px;border-left:4px solid ${c.primary};color:${c["on-surface-variant"]}}
section,article,.card{background:${c["surface-container"]};border-radius:24px;padding:16px 20px;margin:0 0 16px}
progress,meter{accent-color:${c.primary}}
img,svg,video,canvas{max-width:100%;height:auto}
</style>`;
}

// WebRTC connects without asking the app, and older WebViews don't know the policy that stops it.
const NO_RTC = "<script>delete window.RTCPeerConnection;delete window.webkitRTCPeerConnection;document.currentScript.remove()</" + "script>";

function withBase(source, base) {
  const viewport = /<meta[^>]+name=["']?viewport/i.test(source) ? "" :
    '<meta name="viewport" content="width=device-width, initial-scale=1">';
  if (/<head[^>]*>/i.test(source)) return source.replace(/<head[^>]*>/i, (m) => m + viewport + base);
  if (/<html[^>]*>/i.test(source)) return source.replace(/<html[^>]*>/i, (m) => m + "<head>" + viewport + base + "</head>");
  return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" + viewport + base + "</head><body>" + source + "</body></html>";
}

// Hermes Desktop's inline-widget frame (inline-preview-directive.tsx), first in the page so its own
// styles win: the app's theme under Desktop's names, the app font, no margins, a clear background.
function widgetPrelude(c, dark) {
  return `<style data-hermes-prelude>
:root{color-scheme:${dark ? "dark" : "light"};--foreground:${c["on-surface"]};--muted-foreground:${c["on-surface-variant"]};
--accent:${c.primary};--accent-foreground:${c["on-primary"]};--border:${c["outline-variant"]};--card:${c["surface-container"]};
--background:transparent;--md-sys-color-primary:${c.primary};font-family:Roboto,system-ui,sans-serif}
html,body{margin:0;padding:0;background:transparent;color:${c["on-surface"]};font:400 15px/22px Roboto,system-ui,sans-serif}
</style>`;
}

// Inside the frame: report the content's height, and give the page Desktop's one voice back,
// hermes.send(prompt) or data-hermes-send, as a message the app sends where the user sees it.
const WIDGET_SCRIPT = `<script>(function(){
var last=0;function size(){var h=Math.ceil(Math.max(document.documentElement.scrollHeight,document.body?document.body.scrollHeight:0));
if(Math.abs(h-last)>=4){last=h;parent.postMessage({type:"hermes-size",height:h},"*")}}
new ResizeObserver(size).observe(document.documentElement);addEventListener("load",size);setTimeout(size,50);
function send(p){if(typeof p!=="string"||!p.trim())return Promise.resolve({ok:false,error:"invalid"});
if(p.length>500)return Promise.resolve({ok:false,error:"too_long",maxLength:500});
parent.postMessage({type:"hermes-send",prompt:p},"*");return Promise.resolve({ok:true})}
window.hermes={send:send};
document.addEventListener("click",function(e){var el=e.target&&e.target.closest?e.target.closest("[data-hermes-send]"):null;
if(el){e.preventDefault();send(el.getAttribute("data-hermes-send"))}},true);
})();</script>`;

function withWidget(source, c, dark) {
  const head = widgetPrelude(c, dark) + WIDGET_SCRIPT;
  const viewport = /<meta[^>]+name=["']?viewport/i.test(source) ? "" :
    '<meta name="viewport" content="width=device-width, initial-scale=1">';
  if (/<head[^>]*>/i.test(source)) return source.replace(/<head[^>]*>/i, (m) => m + viewport + head);
  if (/<html[^>]*>/i.test(source)) return source.replace(/<html[^>]*>/i, (m) => m + "<head>" + viewport + head + "</head>");
  return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" + viewport + head + "</head><body>" + source + "</body></html>";
}

// What an inline page asked for since the app last looked: its height, and prompts to send (at
// most one a second, as Desktop allows). The app polls this; the page can't reach the app.
const widget = { height: 0, sends: [], lastSend: 0 };
window.takeWidgetState = function () {
  const out = JSON.stringify({ height: widget.height, sends: widget.sends });
  widget.sends = [];
  return out;
};

function panel(out) {
  const p = document.createElement("div");
  p.className = "panel";
  out.appendChild(p);
  return p;
}

window.renderArtifact = async function (kind, source, theme) {
  const out = document.getElementById("out");
  const c = theme.colors;
  applyTheme(theme);
  try {
    switch (kind) {
      case "Mermaid": {
        mermaid.initialize({ startOnLoad: false, securityLevel: "strict", theme: "base",
          themeVariables: mermaidTheme(c, theme.dark), flowchart: { curve: "basis", padding: 16 } });
        const { svg } = await mermaid.render("artifact", source);
        const p = panel(out);
        p.innerHTML = svg;
        const el = p.querySelector("svg");
        if (el) {
          // Readable first: its own size, scrolling sideways when wider than the screen.
          const box = el.viewBox && el.viewBox.baseVal;
          el.style.maxWidth = "none";
          el.style.flexShrink = "0";
          if (box && box.width) {
            const scale = Math.max(1, Math.min(1.4, (p.clientWidth - 32) / box.width));
            el.setAttribute("width", Math.round(box.width * scale));
            el.setAttribute("height", Math.round(box.height * scale));
          }
          if (el.getBoundingClientRect().width > p.clientWidth) p.style.justifyContent = "flex-start";
        }
        break;
      }
      case "VegaLite":
      case "Vega": {
        const spec = JSON.parse(source);
        // A single view fills the width; layered, faceted and concatenated ones keep their sizes.
        if (kind === "VegaLite" && spec.mark !== undefined) {
          if (spec.width === undefined) spec.width = "container";
          if (spec.height === undefined) spec.height = 280;
        }
        const p = panel(out);
        p.style.display = "block";
        await vegaEmbed(p, spec, {
          mode: kind === "Vega" ? "vega" : "vega-lite",
          actions: false,
          renderer: "svg",
          config: vegaConfig(c),
          // Data only from the spec itself: no loader may fetch.
          loader: {
            load: () => Promise.reject(new Error("Charts can't load data from elsewhere.")),
            sanitize: () => Promise.reject(new Error("Charts can't load data from elsewhere.")),
          },
        });
        break;
      }
      case "Svg": {
        // As an image, so any script inside it never runs.
        const img = document.createElement("img");
        img.alt = "";
        img.src = URL.createObjectURL(new Blob([source], { type: "image/svg+xml" }));
        panel(out).appendChild(img);
        break;
      }
      case "Csv": {
        const wrap = document.createElement("div");
        wrap.className = "table-wrap";
        const table = document.createElement("table");
        const rows = parseCsv(source);
        rows.forEach((row, i) => {
          const tr = table.insertRow();
          row.forEach((cell) => {
            const td = document.createElement(i === 0 ? "th" : "td");
            td.textContent = cell;
            if (i > 0 && cell.trim() !== "" && !isNaN(Number(cell.replace(/[,%$€£]/g, "")))) td.className = "num";
            tr.appendChild(td);
          });
        });
        wrap.appendChild(table);
        out.appendChild(wrap);
        break;
      }
      case "Page":
      case "Html": {
        // Scripts may run, but in an opaque origin: no top navigation, popups, forms or storage.
        out.className = "page";
        const frame = document.createElement("iframe");
        frame.setAttribute("sandbox", "allow-scripts");
        frame.srcdoc = withBase(source, kind === "Page" ? NO_RTC : materialBase(c, theme.dark));
        out.appendChild(frame);
        // Percent and vh heights come out as zero in this WebView; follow the viewport instead.
        const fit = () => { frame.style.height = window.innerHeight + "px"; };
        fit();
        window.addEventListener("resize", fit);
        await new Promise((done) => { frame.onload = done; setTimeout(done, 1500); });
        break;
      }
      case "Widget": {
        out.className = "page widget";
        const frame = document.createElement("iframe");
        frame.setAttribute("sandbox", "allow-scripts");
        frame.style.height = "120px";
        frame.style.background = "transparent";
        addEventListener("message", (e) => {
          const d = e.data;
          if (e.source !== frame.contentWindow || !d || typeof d !== "object") return;
          if (d.type === "hermes-size" && typeof d.height === "number" && isFinite(d.height) && d.height > 0) {
            const h = Math.min(1200, Math.max(48, Math.round(d.height)));
            frame.style.height = h + "px";
            widget.height = h;
          } else if (d.type === "hermes-send" && typeof d.prompt === "string" && d.prompt.trim() && d.prompt.length <= 500) {
            const now = Date.now();
            if (now - widget.lastSend >= 1000) { widget.lastSend = now; widget.sends.push(d.prompt.trim()); }
          }
        });
        frame.srcdoc = withWidget(source, c, theme.dark);
        out.appendChild(frame);
        await new Promise((done) => { frame.onload = done; setTimeout(done, 1500); });
        break;
      }
      default:
        throw new Error("unknown kind " + kind);
    }
  } catch (e) {
    showError(out, e);
  } finally {
    document.body.dataset.ready = "1";
  }
};
