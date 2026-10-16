// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Receives website sign-ups and appends them to the Google Sheet this script is attached to.
// Setup: website/forms/README.md.

const SHEET_NAME = "Sign-ups";
const FIELDS = ["submitted_at", "name", "email", "role", "receiver", "updates_opt_in", "page"];

function doPost(e) {
  const p = (e && e.parameter) || {};
  // Bots fill the hidden field; real people never see it.
  if (p.company_website) return ok_();
  const email = String(p.email || "").trim();
  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email) || email.length > 120) return ok_();

  const lock = LockService.getScriptLock();
  lock.waitLock(10000);
  try {
    const sheet = sheet_();
    const row = FIELDS.map((f) => clean_(f === "submitted_at" ? (p[f] || new Date().toISOString()) : p[f]));
    row.push(new Date());
    sheet.appendRow(row);
  } finally {
    lock.releaseLock();
  }
  return ok_();
}

function sheet_() {
  const book = SpreadsheetApp.getActiveSpreadsheet();
  let sheet = book.getSheetByName(SHEET_NAME);
  if (!sheet) {
    sheet = book.insertSheet(SHEET_NAME);
    sheet.appendRow(FIELDS.concat(["received"]));
    sheet.setFrozenRows(1);
  }
  return sheet;
}

// Keeps a typed value from being read as a spreadsheet formula, and caps its length.
function clean_(v) {
  const s = String(v == null ? "" : v).slice(0, 200);
  return /^[=+\-@]/.test(s) ? "'" + s : s;
}

function ok_() {
  return ContentService.createTextOutput(JSON.stringify({ ok: true })).setMimeType(ContentService.MimeType.JSON);
}
