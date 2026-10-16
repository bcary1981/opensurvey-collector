# OpenSurvey website

Static landing page with a sign-up form, plus Terms of Use, Privacy Policy, Licenses and
Trademarks pages. No framework and no build dependencies beyond Python 3.

## Build

```
python3 website/build.py --site https://your-domain.example/ --contact you@your-domain.example
```

This writes `website/public/`, ready to upload to any static host. `--site` sets canonical URLs,
Open Graph tags, `sitemap.xml` and `robots.txt`; `--contact` puts your address on the legal pages
(without it they point to GitHub issues).

## Sign-ups

Edit `SITE` at the top of `site.js`:

- `formEndpoint`: any service that accepts a form POST (Formspree, Basin, Getform, a Google
  Apps Script web app). Leave it empty on Netlify: the form is already marked for Netlify Forms,
  with a honeypot field for spam.
- `downloadUrl`: where the APK is downloaded after sign-up (GitHub Releases by default; the
  repository must be public for visitors to reach it).

Fields sent: `name`, `email`, `role`, `receiver`, `updates_opt_in`, `submitted_at`, `page`.
The download is shown even if the sign-up can't be recorded.

## SEO checklist after deploying

1. Submit `sitemap.xml` in Google Search Console and Bing Webmaster Tools.
2. Check the structured data (SoftwareApplication and FAQPage) with Google's Rich Results Test.
3. Link the site from the GitHub repository's description and README.
