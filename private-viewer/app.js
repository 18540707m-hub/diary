"use strict";

const state = { notes: [], selectedId: null, expandedId: null, visibleLimit: 50 };
const $ = (id) => document.getElementById(id);
const statusEl = $("status");
const listEl = $("note-list");
const readerEl = $("reader");

function setStatus(message, kind = "") {
  statusEl.textContent = message;
  statusEl.className = `status ${kind}`.trim();
}

function escapeText(value) {
  return String(value || "");
}

function buildFilters() {
  const select = $("group-filter");
  const previous = select.value || "All notes";
  const groups = new Set();
  for (const note of state.notes) {
    for (const group of [...(note.auto_groups || []), ...(note.groups || [])]) groups.add(group);
  }
  select.replaceChildren();
  for (const label of ["All notes", "Unsorted", ...Array.from(groups).sort((a, b) => a.localeCompare(b))]) {
    const option = document.createElement("option");
    option.value = label;
    option.textContent = label;
    select.append(option);
  }
  if ([...select.options].some((option) => option.value === previous)) select.value = previous;
}

function renderStats() {
  $("total-count").textContent = `${state.notes.length.toLocaleString()} notes`;
  const autoTotals = new Map();
  for (const note of state.notes) {
    for (const group of note.auto_groups || []) autoTotals.set(group, (autoTotals.get(group) || 0) + 1);
  }
  const chips = [...autoTotals.entries()].sort((a, b) => a[0].localeCompare(b[0]));
  chips.push(["Unmatched", state.notes.filter((note) => !(note.auto_groups || []).length).length]);
  const stats = $("stats");
  stats.replaceChildren();
  for (const [label, count] of chips) {
    const chip = document.createElement("span");
    chip.className = "stat-chip";
    chip.textContent = `${label}: ${count}`;
    stats.append(chip);
  }
}

function selectedNotes() {
  const query = $("search").value.trim().toLocaleLowerCase();
  const group = $("group-filter").value;
  const rows = state.notes.filter((note) => {
    const groups = note.groups || [];
    if (group === "Unsorted" && groups.length) return false;
    if (group !== "All notes" && group !== "Unsorted" && !groups.includes(group)) return false;
    if (!query) return true;
    return `${note.title}\n${note.text}\n${(note.matched_keywords || []).join(" ")}`.toLocaleLowerCase().includes(query);
  });
  const sort = $("sort-order").value;
  if (sort === "title") rows.sort((a, b) => a.title.localeCompare(b.title, undefined, { sensitivity: "base" }));
  else if (sort === "length") rows.sort((a, b) => b.text.length - a.text.length);
  else if (sort === "hits") rows.sort((a, b) => (b.matched_keywords || []).length - (a.matched_keywords || []).length);
  else rows.sort((a, b) => a.id.localeCompare(b.id));
  return rows;
}

function renderList() {
  const rows = selectedNotes();
  const shown = rows.slice(0, state.visibleLimit);
  listEl.replaceChildren();
  if (!rows.length) {
    const empty = document.createElement("p");
    empty.className = "keyword-line";
    empty.textContent = "No notes match these filters.";
    listEl.append(empty);
  }
  for (const note of shown) {
    const card = document.createElement("article");
    card.id = `card-${note.id}`;
    card.className = `note-card${note.id === state.selectedId ? " selected" : ""}${note.id === state.expandedId ? " expanded" : ""}`;
    const main = document.createElement("button");
    main.type = "button";
    main.className = "note-card-main";
    main.setAttribute("aria-expanded", String(note.id === state.expandedId));
    main.addEventListener("click", () => {
      state.selectedId = note.id;
      state.expandedId = note.id === state.expandedId ? null : note.id;
      renderList();
      renderReader();
      requestAnimationFrame(() => $("card-" + note.id)?.scrollIntoView({ block: "nearest", behavior: "smooth" }));
    });
    const title = document.createElement("span");
    title.className = "note-card-title";
    title.textContent = escapeText(note.title) || "Untitled note";
    const preview = document.createElement("span");
    preview.className = "note-card-preview";
    preview.textContent = escapeText(note.text).slice(0, 220) || "(No text)";
    const tags = document.createElement("span");
    tags.className = "mini-tags";
    for (const group of (note.groups || []).slice(0, 4)) {
      const tag = document.createElement("span");
      tag.className = "mini-tag";
      tag.textContent = group;
      tags.append(tag);
    }
    const readToggle = document.createElement("span");
    readToggle.className = "read-toggle";
    readToggle.textContent = note.id === state.expandedId ? "Hide full note ↑" : "Read full note ↓";
    main.append(title, preview, tags, readToggle);
    card.append(main);
    if (note.id === state.expandedId) {
      const full = document.createElement("div");
      full.className = "inline-note-text";
      full.textContent = escapeText(note.text) || "(No text in this note.)";
      const manage = document.createElement("button");
      manage.type = "button";
      manage.className = "manage-groups-link";
      manage.textContent = "Manage groups for this note";
      manage.addEventListener("click", () => readerEl.scrollIntoView({ block: "start", behavior: "smooth" }));
      card.append(full, manage);
    }
    listEl.append(card);
  }
  const more = $("more");
  more.classList.toggle("hidden", rows.length <= state.visibleLimit);
  more.textContent = `Show more (${(rows.length - state.visibleLimit).toLocaleString()} left)`;
}

function renderReader() {
  const note = state.notes.find((item) => item.id === state.selectedId);
  if (!note) {
    readerEl.className = "reader empty-reader";
    readerEl.replaceChildren();
    const mark = document.createElement("div");
    mark.className = "reader-empty-mark";
    mark.textContent = "✳";
    const title = document.createElement("h2");
    title.textContent = "Choose a note";
    const message = document.createElement("p");
    message.textContent = "Its text stays in this local browser tab. Use the group controls to sort it alongside your other notes.";
    readerEl.append(mark, title, message);
    return;
  }

  readerEl.className = "reader";
  readerEl.replaceChildren();
  const top = document.createElement("div");
  top.className = "reader-topline";
  const number = document.createElement("span");
  number.className = "note-number";
  number.textContent = `PRIVATE NOTE · ${note.id.replace("note_", "")}`;
  const source = document.createElement("span");
  source.className = "note-number";
  source.textContent = note.source && note.source.startsWith("Diary text") ? "DIARY EXPORT" : "TAKEOUT EXPORT";
  top.append(number, source);

  const title = document.createElement("h2");
  title.className = "note-title";
  title.textContent = escapeText(note.title) || "Untitled note";
  const keywordLine = document.createElement("p");
  keywordLine.className = "keyword-line";
  const evidence = note.matched_by_group || {};
  const evidenceGroups = Object.entries(evidence);
  if (evidenceGroups.length) {
    const label = document.createElement("strong");
    label.textContent = "Group keyword evidence:";
    keywordLine.append(label);
    for (const [group, keywords] of evidenceGroups) {
      const row = document.createElement("span");
      row.className = "group-evidence";
      const groupLabel = document.createElement("strong");
      groupLabel.textContent = `${group}: `;
      row.append(groupLabel, document.createTextNode(keywords.join(", ")));
      keywordLine.append(row);
    }
  } else {
    keywordLine.textContent = "No group keyword matched this note.";
  }

  const groupEditor = document.createElement("section");
  groupEditor.className = "group-editor";
  const groupLabel = document.createElement("p");
  groupLabel.className = "group-editor-label";
  groupLabel.textContent = "Groups · automatic matches can be edited";
  const pills = document.createElement("div");
  pills.className = "group-pills";
  if (!(note.groups || []).length) {
    const none = document.createElement("span");
    none.className = "keyword-line";
    none.textContent = "No groups yet";
    pills.append(none);
  }
  for (const group of note.groups || []) {
    const pill = document.createElement("span");
    pill.className = "group-pill";
    const text = document.createElement("span");
    text.textContent = group;
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "remove-group";
    remove.setAttribute("aria-label", `Remove ${group}`);
    remove.textContent = "×";
    remove.addEventListener("click", () => changeGroups(note, (note.groups || []).filter((item) => item !== group)));
    pill.append(text, remove);
    pills.append(pill);
  }
  const form = document.createElement("form");
  form.className = "add-group-form";
  const input = document.createElement("input");
  input.className = "tag-input";
  input.type = "text";
  input.maxLength = 60;
  input.placeholder = "Add a group, e.g. Family";
  input.setAttribute("aria-label", "New group name");
  const add = document.createElement("button");
  add.className = "add-group-button";
  add.type = "submit";
  add.textContent = "Add group";
  form.append(input, add);
  form.addEventListener("submit", (event) => {
    event.preventDefault();
    const group = input.value.trim();
    if (!group) return;
    const groups = [...new Set([...(note.groups || []), group])];
    changeGroups(note, groups);
  });
  const reset = document.createElement("button");
  reset.type = "button";
  reset.className = "reset-group";
  reset.textContent = "Reset to automatic keyword groups";
  reset.addEventListener("click", () => changeGroups(note, [...(note.auto_groups || [])]));
  groupEditor.append(groupLabel, pills, form, reset);

  const body = document.createElement("div");
  body.className = "note-body";
  body.textContent = escapeText(note.text) || "(No text in this note.)";
  readerEl.append(top, title, keywordLine, groupEditor, body);
}

async function changeGroups(note, groups) {
  setStatus("Saving group labels locally…");
  try {
    const response = await fetch("/api/labels", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ note_id: note.id, labels: groups }),
      cache: "no-store",
    });
    if (!response.ok) throw new Error("Local label save failed");
    const result = await response.json();
    note.groups = result.labels;
    buildFilters();
    renderStats();
    renderList();
    renderReader();
    setStatus("Group labels saved on this phone.", "good");
  } catch (error) {
    setStatus("Could not save labels. Keep the local server running and try again.", "error");
  }
}

async function saveDreamExportFile(blob, filename) {
  if ("showSaveFilePicker" in window) {
    try {
      const handle = await window.showSaveFilePicker({
        suggestedName: filename,
        types: [{ description: "JSON file", accept: { "application/json": [".json"] } }]
      });
      const writable = await handle.createWritable();
      await writable.write(blob);
      await writable.close();
      setStatus("Saved to the location you chose. Choose Downloads to make it easy to import into Dream Atlas.", "good");
      return;
    } catch (error) {
      if (error?.name === "AbortError") {
        setStatus("Save cancelled. No file was created.", "error");
        return;
      }
    }
  }

  const file = new File([blob], filename, { type: "application/json" });
  if (navigator.share && navigator.canShare?.({ files: [file] })) {
    try {
      await navigator.share({ files: [file], title: "Diary dream notes" });
      setStatus("Choose Files or Save to device in Android’s share menu, then save under Downloads for Dream Atlas.", "good");
      return;
    } catch (error) {
      if (error?.name === "AbortError") {
        setStatus("Share cancelled. No file was sent.", "error");
        return;
      }
    }
  }

  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  document.body.append(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60000);
  setStatus("Downloaded through Chrome. If Dream Atlas cannot find it, open Chrome ⋮ > Downloads, share the file to Files, and save it under Downloads.", "good");
}

async function exportDreamNotes() {
  const dreams = state.notes.filter((note) => (note.groups || []).some((group) => group.toLocaleLowerCase() === "dreams"));
  if (!dreams.length) {
    setStatus("No notes are assigned to the Dreams group. Add Dreams to the notes you want, then export again.", "error");
    return;
  }
  if (!confirm(`Export ${dreams.length.toLocaleString()} full note(s) in the Dreams group as an unencrypted local JSON file for import into Dream Atlas? Choose Downloads in the save dialog. The file is not uploaded.`)) return;
  const payload = {
    format: "diary-dreams-for-atlas-v1",
    exportedAt: new Date().toISOString(),
    notes: dreams.map((note) => ({
      sourceId: note.id,
      title: note.title || "Untitled diary note",
      narrative: note.text || "",
      categories: note.groups || ["Dreams"],
      source: "Diary local viewer"
    }))
  };
  const filename = `diary-dreams-for-atlas-${new Date().toISOString().slice(0, 10)}.json`;
  const blob = new Blob([JSON.stringify(payload, null, 2)], { type: "application/json" });
  await saveDreamExportFile(blob, filename);
}

function exportLabels() {
  const labels = Object.fromEntries(state.notes.map((note) => [note.id, note.groups || []]));
  const blob = new Blob([JSON.stringify({ format: "diary-local-labels-v1", labels }, null, 2)], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = "diary-viewer-labels.json";
  link.click();
  URL.revokeObjectURL(url);
  setStatus("Labels-only backup downloaded. It contains no note text.", "good");
}

async function start() {
  try {
    const response = await fetch("/api/notes", { cache: "no-store" });
    if (!response.ok) throw new Error("The local server did not return the notes.");
    const result = await response.json();
    state.notes = result.notes || [];
    if (!state.notes.length) throw new Error("No text notes were found in the selected export.");
    $("workspace").classList.remove("hidden");
    state.selectedId = state.notes[0].id;
    buildFilters();
    renderStats();
    renderList();
    renderReader();
    setStatus(`${state.notes.length.toLocaleString()} notes loaded into the local viewer.`, "good");
  } catch (error) {
    setStatus("Start the Termux viewer with a ZIP or Diary export, then refresh this page.", "error");
  }
}

$("search").addEventListener("input", () => { state.visibleLimit = 50; renderList(); });
$("group-filter").addEventListener("change", () => { state.visibleLimit = 50; renderList(); });
$("sort-order").addEventListener("change", () => { state.visibleLimit = 50; renderList(); });
$("more").addEventListener("click", () => { state.visibleLimit += 50; renderList(); });
$("export-labels").addEventListener("click", exportLabels);
$("export-dream-notes").addEventListener("click", exportDreamNotes);
start();
