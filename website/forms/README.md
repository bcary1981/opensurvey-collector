# Sign-ups to a Google Sheet

The sign-up form can save straight to a Google Sheet in your Drive: free, no third-party
form service, and you own the list.

1. Create a Google Sheet named **OpenSurvey sign-ups**.
2. In the sheet: **Extensions → Apps Script**. Replace the editor's contents with
   `signups-sheet.gs` from this folder and save.
3. **Deploy → New deployment**, type **Web app**: execute as **Me**, who has access **Anyone**.
   Approve the permissions it asks for (it only edits this sheet).
4. Copy the web app URL (`https://script.google.com/macros/s/…/exec`) into `formEndpoint` at the
   top of `website/site.js`.

Each sign-up becomes a row: time, name, email, work, receiver, whether they want update
emails, and the page they signed up on. Bot submissions (the hidden honeypot field) and
malformed emails are dropped, and values that look like formulas are stored as text.
