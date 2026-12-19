// Renders one artifact. The app calls renderArtifact once the page loads; nothing calls back.
"use strict";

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

window.renderArtifact = async function (kind, source, theme) {
  const out = document.getElementById("out");
  const root = document.documentElement.style;
  root.setProperty("--bg", theme.bg);
  root.setProperty("--fg", theme.fg);
  root.setProperty("--err", theme.error);
  root.setProperty("--line", theme.line);
  try {
    switch (kind) {
      case "Mermaid": {
        mermaid.initialize({ startOnLoad: false, securityLevel: "strict", theme: theme.dark ? "dark" : "default" });
        const { svg } = await mermaid.render("artifact", source);
        out.innerHTML = svg;
        // Fit the screen's width; pinch to zoom for detail.
        const el = out.querySelector("svg");
        if (el) {
          el.style.maxWidth = "100%";
          el.setAttribute("width", "100%");
          el.removeAttribute("height");
        }
        break;
      }
      case "VegaLite":
      case "Vega": {
        const spec = JSON.parse(source);
        if (kind === "VegaLite" && spec.width === undefined) {
          spec.width = "container";
          out.className = "chart";
        }
        await vegaEmbed(out, spec, {
          mode: kind === "Vega" ? "vega" : "vega-lite",
          actions: false,
          renderer: "svg",
          theme: theme.dark ? "dark" : undefined,
          config: { background: "transparent" },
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
        out.appendChild(img);
        break;
      }
      case "Csv": {
        out.className = "table";
        const table = document.createElement("table");
        parseCsv(source).forEach((row, i) => {
          const tr = table.insertRow();
          row.forEach((cell) => {
            const td = document.createElement(i === 0 ? "th" : "td");
            td.textContent = cell;
            tr.appendChild(td);
          });
        });
        out.appendChild(table);
        break;
      }
      case "Html": {
        // Scripts may run, but in an opaque origin: no top navigation, popups, forms or storage.
        out.className = "page";
        const frame = document.createElement("iframe");
        frame.setAttribute("sandbox", "allow-scripts");
        frame.srcdoc = source;
        out.appendChild(frame);
        // Percent and vh heights come out as zero in this WebView; follow the viewport instead.
        const fit = () => { frame.style.height = window.innerHeight + "px"; };
        fit();
        window.addEventListener("resize", fit);
        break;
      }
      default:
        throw new Error("unknown kind " + kind);
    }
  } catch (e) {
    showError(out, e);
  }
};
