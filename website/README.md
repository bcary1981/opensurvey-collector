# OpenSurvey website

Static landing page with a sign-up form, plus Terms of Use, Privacy Policy, Licenses and
Trademarks pages. No framework and no build dependencies beyond Python 3.

## Build

```
python3 website/build.py --site https://your-domain.example/ --contact you@your-domain.example
```

This writes `website/public/`, ready to upload to any static host. `--site` sets canonical URLs,
Open Graph tags, `sitemap.xml` and `robots.txt`; `--contact` sets the address on the legal pages
(default bcary1981@gmail.com).

## GoDaddy and other PHP hosting

```
python3 website/build.py --php --zip opensurvey-website.zip [--site https://your-domain.example/]
```

`--php` adds the files in `server/`: `signup.php` (saves sign-ups to `signups.csv` in a private
`opensurvey-data` folder beside `public_html`, and emails each one to the contact address),
`.htaccess` (404 page, www to bare domain, security and cache headers, no access to data files)
and a one-time `setup.php`. The build prints the setup link.

1. GoDaddy → My Products → Web Hosting (cPanel) → File Manager → `public_html`.
2. Upload the zip, right-click it → Extract into `public_html`, then delete the zip.
3. Turn on SSL for the domain, then open `https://your-domain/setup.php?key=…` once. It writes
   the domain into canonical links, social tags, the sitemap and robots.txt (when `--site` was
   not given), switches on the https redirect and deletes itself.
4. Submit the form once to test it. Sign-ups are in File Manager → `opensurvey-data/signups.csv`.

GoDaddy Website Builder and Managed WordPress plans can't host uploaded files; this needs a
Web Hosting (cPanel) plan.

## Sign-ups

Edit `SITE` at the top of `site.js`:

- `formEndpoint`: `signup.php` (default, for PHP hosting), or any service that accepts a form
  POST (Formspree, Basin, a Google Apps Script web app). Set it to `""` on Netlify: the form is
  already marked for Netlify Forms, with a honeypot field for spam.
- `downloadUrl`: where the APK is downloaded after sign-up (GitHub Releases by default; the
  repository must be public for visitors to reach it).

Fields sent: `name`, `email`, `role`, `receiver`, `updates_opt_in`, `submitted_at`, `page`.
The download is shown even if the sign-up can't be recorded.

## SEO checklist after deploying

1. Submit `sitemap.xml` in Google Search Console and Bing Webmaster Tools.
2. Check the structured data (SoftwareApplication, FAQPage, HowTo and breadcrumbs) with Google's Rich Results Test.
3. Link the site from the GitHub repository's description and README.
