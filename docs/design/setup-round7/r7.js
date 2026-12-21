// Shared by the setup round 7 decision pages (#244): theme toggle, one tap-to-answer per page saved to the lab server.
const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({"&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;"}[c]));

function setMode(mode) {
  for (const x of document.querySelectorAll(".mode button")) x.setAttribute("aria-pressed", String(x.dataset.mode === mode));
  for (const img of document.querySelectorAll("img[data-shot]")) {
    img.src = `${document.body.dataset.dir || "setup-round7"}/${img.dataset.shot}-${mode}.png`;
    img.loading = "lazy";
    if (img.parentElement.tagName === "A") img.parentElement.href = img.src;
  }
}
for (const b of document.querySelectorAll(".mode button")) b.addEventListener("click", () => setMode(b.dataset.mode));
setMode("dark");

const KEY = document.body.dataset.key;
const status = document.getElementById("status");
if (KEY) {
  let state = {};
  const note = document.querySelector("textarea[data-note]");
  const show = () => {
    for (const inp of document.querySelectorAll("input[name=choice]")) {
      inp.checked = state.choice === inp.value;
      inp.closest("figure").classList.toggle("picked", inp.checked);
    }
    note.value = state.note || "";
  };
  let timer = null;
  const save = () => {
    state.choice = (document.querySelector("input[name=choice]:checked") || {}).value;
    state.note = note.value;
    state.at = new Date().toISOString();
    show();
    localStorage.setItem(KEY, JSON.stringify(state));
    clearTimeout(timer);
    timer = setTimeout(async () => {
      try {
        const r = await fetch("/_state/" + KEY + ".json", {method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(state)});
        if (!r.ok) throw new Error(r.status);
        status.className = ""; status.innerHTML = `<b>Saved to marmalade</b> · ${new Date().toLocaleTimeString([], {hour: "2-digit", minute: "2-digit"})}`;
      } catch (e) {
        status.className = "local"; status.innerHTML = `<b>Saved on this phone only</b> · marmalade didn't answer (${esc(e.message || e)}); it retries on your next tap`;
      }
    }, 400);
  };
  document.addEventListener("change", (e) => { if (e.target.name === "choice") save(); });
  note.addEventListener("input", save);
  (async () => {
    let server = null;
    try { const r = await fetch("/_state/" + KEY + ".json", {cache: "no-store"}); if (r.ok) server = await r.json(); } catch (e) {}
    const local = JSON.parse(localStorage.getItem(KEY) || "null");
    state = server || local || {};
    show();
    status.innerHTML = state.choice ? `<b>${server ? "Loaded from marmalade" : "Loaded from this phone"}</b> · you picked ${esc(state.choice)}` : "<b>Not answered yet</b> · tap the option under its picture";
  })();
}

// Index page: show each page's answer next to its link.
for (const li of document.querySelectorAll("ol.pages li[data-key]")) {
  fetch("/_state/" + li.dataset.key + ".json", {cache: "no-store"}).then((r) => r.ok ? r.json() : null).then((s) => {
    const local = JSON.parse(localStorage.getItem(li.dataset.key) || "null");
    const a = (s || local || {}).choice;
    li.querySelector(".ans").textContent = a ? `✓ ${a}` : "not answered";
  }).catch(() => {});
}
