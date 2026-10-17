<?php
// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Sign-up form handler for PHP web hosting (GoDaddy cPanel and similar).
// Saves each sign-up as a CSV row in a private folder outside the public website and
// emails a copy to the address below. Answers with JSON for the page's script.

const NOTIFY_EMAIL = 'bcary1981@gmail.com';   // where a copy of each sign-up is sent; '' for none
const MAX_PER_IP   = 5;                       // sign-ups allowed per IP address...
const WINDOW_SECS  = 3600;                    // ...in this many seconds

header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store');
header('X-Content-Type-Options: nosniff');

function reply(int $code, array $body): void {
    http_response_code($code);
    echo json_encode($body);
    exit;
}

if (($_SERVER['REQUEST_METHOD'] ?? '') !== 'POST') {
    header('Allow: POST');
    reply(405, ['ok' => false, 'error' => 'Use POST']);
}

// Private storage: the hosting account's home folder (one level above public_html) when it
// is writable, otherwise a folder here that .htaccess keeps from being served.
function data_dir(): string {
    $root = rtrim($_SERVER['DOCUMENT_ROOT'] ?? __DIR__, '/');
    foreach ([dirname($root) . '/opensurvey-data', __DIR__ . '/private-data'] as $dir) {
        if (is_dir($dir) || @mkdir($dir, 0700, true)) {
            if (is_writable($dir)) {
                if (strpos($dir, $root) === 0 && !file_exists("$dir/.htaccess")) {
                    @file_put_contents("$dir/.htaccess", "Require all denied\nDeny from all\n");
                }
                return $dir;
            }
        }
    }
    reply(500, ['ok' => false, 'error' => 'Storage unavailable']);
}

function field(string $name, int $max): string {
    $v = trim((string)($_POST[$name] ?? ''));
    $v = preg_replace('/[\x00-\x1F\x7F]+/u', ' ', $v) ?? '';
    return mb_substr($v, 0, $max);
}

// Spreadsheet-safe: cells starting with = + - @ would run as formulas in Excel or Sheets.
function cell(string $v): string {
    return ($v !== '' && strpbrk($v[0], "=+-@\t\r") !== false) ? "'" . $v : $v;
}

// Bots fill the hidden field; pretend it worked so they don't retry.
if (field('company_website', 200) !== '') {
    reply(200, ['ok' => true]);
}

$name    = field('name', 120);
$email   = field('email', 254);
$work    = field('role', 80);
$rx      = field('receiver', 80);
$updates = in_array(strtolower(field('updates_opt_in', 10)), ['on', 'yes', 'true', '1'], true) ? 'yes' : 'no';
$page    = field('page', 300);

if (!filter_var($email, FILTER_VALIDATE_EMAIL)) {
    reply(422, ['ok' => false, 'error' => 'Please enter a valid email address']);
}

$dir = data_dir();

// Rate limit per IP, keeping only a salted hash of the address, for one day at most.
$saltFile = "$dir/.salt";
if (!is_file($saltFile)) {
    @file_put_contents($saltFile, bin2hex(random_bytes(16)));
}
$ipHash = hash('sha256', (string)@file_get_contents($saltFile) . ($_SERVER['REMOTE_ADDR'] ?? ''));
$now = time();
$limitsFile = "$dir/rate-limit.json";
$fh = @fopen($limitsFile, 'c+');
if ($fh && flock($fh, LOCK_EX)) {
    $limits = json_decode(stream_get_contents($fh) ?: '{}', true) ?: [];
    foreach ($limits as $k => $times) {
        $limits[$k] = array_values(array_filter($times, fn($t) => $t > $now - 86400));
        if (!$limits[$k]) unset($limits[$k]);
    }
    $recent = array_filter($limits[$ipHash] ?? [], fn($t) => $t > $now - WINDOW_SECS);
    if (count($recent) >= MAX_PER_IP) {
        flock($fh, LOCK_UN); fclose($fh);
        reply(429, ['ok' => false, 'error' => 'Too many sign-ups from this connection. Please try later.']);
    }
    $limits[$ipHash][] = $now;
    ftruncate($fh, 0); rewind($fh);
    fwrite($fh, json_encode($limits));
    flock($fh, LOCK_UN); fclose($fh);
}

$row = [gmdate('Y-m-d\TH:i:s\Z'), $name, $email, $work, $rx, $updates, $page];
$csv = "$dir/signups.csv";
$isNew = !is_file($csv);
$out = @fopen($csv, 'a');
if (!$out || !flock($out, LOCK_EX)) {
    reply(500, ['ok' => false, 'error' => 'Could not save']);
}
if ($isNew) {
    fwrite($out, "\xEF\xBB\xBF"); // UTF-8 marker so Excel shows accents correctly
    fputcsv($out, ['submitted_utc', 'name', 'email', 'role', 'receiver', 'wants_updates', 'page']);
}
fputcsv($out, array_map('cell', $row));
flock($out, LOCK_UN);
fclose($out);

if (NOTIFY_EMAIL !== '') {
    $host = preg_replace('/[^a-z0-9.-]/i', '', $_SERVER['HTTP_HOST'] ?? 'localhost');
    $host = preg_replace('/^www\./i', '', $host);
    $body = "New OpenSurvey sign-up\n\n"
          . "Name:     $name\nEmail:    $email\nWork:     $work\nReceiver: $rx\n"
          . "Updates:  $updates\nPage:     $page\nTime:     {$row[0]}\n";
    $headers = "From: OpenSurvey website <no-reply@$host>\r\n"
             . "Content-Type: text/plain; charset=utf-8\r\n";
    if (filter_var($email, FILTER_VALIDATE_EMAIL) && !preg_match('/[\r\n]/', $email)) {
        $headers .= "Reply-To: $email\r\n";
    }
    @mail(NOTIFY_EMAIL, 'New OpenSurvey sign-up', $body, $headers);
}

reply(200, ['ok' => true]);
