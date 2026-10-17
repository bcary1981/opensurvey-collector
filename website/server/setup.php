<?php
// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later
//
// One-time setup after uploading the website: open https://YOUR-DOMAIN/setup.php?key=KEY
// It writes your domain into the pages' canonical links, social tags, sitemap and robots.txt,
// switches on the http -> https redirect once the site answers over https, then deletes itself.

const SETUP_KEY   = '__SETUP_KEY__';
const PLACEHOLDER = '__PLACEHOLDER__';

header('Content-Type: text/html; charset=utf-8');
header('Cache-Control: no-store');
header('X-Robots-Tag: noindex');

function page(string $title, string $html): void {
    echo '<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'
       . '<meta name="robots" content="noindex"><title>' . htmlspecialchars($title) . '</title>'
       . '<style>body{font:17px/1.55 system-ui,sans-serif;max-width:640px;margin:48px auto;padding:0 16px;color:#14202b;background:#f3f5f8}'
       . 'h1{font-size:1.6rem}code{background:#e4eefb;padding:1px 5px;border-radius:4px}.ok{color:#1d8a3c}.warn{color:#b44a07}'
       . '@media(prefers-color-scheme:dark){body{background:#0c131a;color:#e8eef4}code{background:#14283f}}</style>'
       . '<h1>' . htmlspecialchars($title) . '</h1>' . $html;
    exit;
}

if (!hash_equals(SETUP_KEY, (string)($_GET['key'] ?? ''))) {
    http_response_code(404);
    page('Not found', '<p>Open this page with the setup link from your upload instructions.</p>');
}

$host = strtolower(preg_replace('/:\d+$/', '', (string)($_SERVER['HTTP_HOST'] ?? '')));
if (!preg_match('/^([a-z0-9-]+\.)+[a-z]{2,}$/', $host)) {
    page('Use your domain name', '<p>Open this page at your website\'s domain name, for example <code>https://yourdomain.com/setup.php?key=…</code>, not an IP address or a temporary GoDaddy address.</p>');
}
$host = preg_replace('/^www\./', '', $host);
$https = (!empty($_SERVER['HTTPS']) && $_SERVER['HTTPS'] !== 'off')
      || strtolower((string)($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '')) === 'https';
$base = rtrim(str_replace('\\', '/', dirname((string)($_SERVER['SCRIPT_NAME'] ?? '/'))), '/') . '/';
$site = "https://$host$base";

$changed = 0;
$it = new RecursiveIteratorIterator(new RecursiveDirectoryIterator(__DIR__, FilesystemIterator::SKIP_DOTS));
foreach ($it as $f) {
    if (!preg_match('/\.(html|xml|txt)$/', $f->getFilename())) continue;
    $text = file_get_contents($f->getPathname());
    if ($text === false || strpos($text, PLACEHOLDER) === false) continue;
    if (file_put_contents($f->getPathname(), str_replace(PLACEHOLDER, $site, $text)) !== false) $changed++;
}

$notes = [];
$notes[] = $changed
    ? "<p class=ok>✓ Set the site address to <code>$site</code> in $changed files.</p>"
    : "<p class=ok>✓ The site address was already set.</p>";

$done = false;
if ($https) {
    $ht = __DIR__ . '/.htaccess';
    $conf = @file_get_contents($ht);
    if ($conf !== false) {
        $on = preg_replace_callback('/(# BEGIN HTTPS[^\n]*\n)(.*?)(\s*# END HTTPS)/s', function ($m) {
            return $m[1] . preg_replace('/^(\s*)# (Rewrite)/m', '$1$2', $m[2]) . $m[3];
        }, $conf);
        if ($on !== $conf) @file_put_contents($ht, $on);
        $notes[] = '<p class=ok>✓ Visitors on http:// are now sent to https://.</p>';
    }
    $done = @unlink(__FILE__);
    $notes[] = $done
        ? '<p class=ok>✓ This setup page has deleted itself.</p>'
        : '<p class=warn>Delete <code>setup.php</code> from public_html in File Manager.</p>';
} else {
    $notes[] = '<p class=warn>This page was opened over http://. Turn on SSL for the domain in GoDaddy (cPanel → SSL/TLS Status, or your plan\'s SSL setting), wait until <code>https://' . htmlspecialchars($host) . '</code> opens without a warning, then open this setup link again with https:// to finish.</p>';
}

page($done ? 'Your site is set up' : 'Almost there', implode('', $notes)
    . '<p><a href="' . htmlspecialchars($base) . '">Open the website</a></p>'
    . ($done ? '<p>Next: add <code>https://' . htmlspecialchars($host) . '/</code> to Google Search Console and submit <code>sitemap.xml</code>.</p>' : ''));
