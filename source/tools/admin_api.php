<?php
declare(strict_types=1);
date_default_timezone_set('Asia/Shanghai');

const APP_DIR = __DIR__ . '/..';
const DATA_DIR = __DIR__ . '/../../../../../app_admin_data';
const STAGING_DIR = APP_DIR . '/staging';
const PACKAGES_DIR = APP_DIR . '/packages';
const NOTES_DIR = APP_DIR . '/notes';
const HISTORY_DIR = APP_DIR . '/history';
const UPDATE_JSON = APP_DIR . '/update.json';
const NOTICES_JSON = APP_DIR . '/notices.json';
const DRAFTS_JSON = DATA_DIR . '/drafts.json';
const PUSH_LOGS_JSON = DATA_DIR . '/push_logs.json';

header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store, no-cache, must-revalidate, max-age=0');

function out(array $data, int $code = 200): void {
    http_response_code($code);
    echo json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function fail(string $msg, int $code = 400): void {
    out(['ok' => false, 'error' => $msg], $code);
}

function body(): array {
    $raw = file_get_contents('php://input');
    $j = json_decode($raw ?: '', true);
    if (is_array($j)) return $j;
    return $_POST ?: [];
}

function read_json(string $path, $default = []) {
    if (!is_file($path)) return $default;
    $raw = file_get_contents($path);
    $j = json_decode($raw ?: '', true);
    return is_array($j) ? $j : $default;
}

function write_json(string $path, $data): void {
    $dir = dirname($path);
    if (!is_dir($dir)) mkdir($dir, 0777, true);
    $tmp = $path . '.tmp.' . getmypid();
    $json = json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_PRETTY_PRINT);
    if ($json === false) throw new RuntimeException('json encode failed');
    if (file_put_contents($tmp, $json, LOCK_EX) === false) throw new RuntimeException('write failed');
    chmod($tmp, 0644);
    if (!rename($tmp, $path)) throw new RuntimeException('rename failed');
}

function clip(string $s, int $n): string {
    $s = trim($s);
    if (function_exists('mb_substr')) return mb_substr($s, 0, $n, 'UTF-8');
    return substr($s, 0, $n);
}

function auth(): void {
    $token_file = DATA_DIR . '/token.txt';
    if (!is_file($token_file)) fail('服务端未配置管理令牌', 500);
    $token = trim((string)file_get_contents($token_file));
    $given = $_SERVER['HTTP_X_ADMIN_TOKEN'] ?? '';
    if ($token === '' || !hash_equals($token, (string)$given)) {
        fail('未授权', 401);
    }
}

function safe_version(string $v): string {
    $v = trim($v);
    if (!preg_match('/^[0-9A-Za-z._-]{1,40}$/', $v)) fail('版本号不合法');
    return $v;
}

function scan_staged(): array {
    $items = [];
    foreach (glob(STAGING_DIR . '/*/update.json') ?: [] as $f) {
        $m = read_json($f, []);
        if (!$m) continue;
        $version = (string)($m['versionName'] ?? basename(dirname($f)));
        $apk = (string)($m['apk']['name'] ?? '');
        $apath = dirname($f) . '/' . $apk;
        $items[] = [
            'version' => $version,
            'versionCode' => (int)($m['versionCode'] ?? 0),
            'size' => (int)($m['apk']['size'] ?? 0),
            'sha256' => (string)($m['apk']['sha256'] ?? ''),
            'notes' => (string)($m['notes'] ?? ''),
            'notesUrl' => (string)($m['notesUrl'] ?? ''),
            'publishedAt' => (string)($m['publishedAt'] ?? ''),
            'apkExists' => is_file($apath),
            'apkSize' => is_file($apath) ? filesize($apath) : 0,
            'stagedAt' => filemtime($f),
        ];
    }
    usort($items, function ($a, $b) { return $b['versionCode'] <=> $a['versionCode']; });
    return $items;
}

function scan_history(): array {
    $items = [];
    foreach (glob(HISTORY_DIR . '/update-*.json') ?: [] as $f) {
        if (strpos(basename($f), 'update-before-') === 0) continue;
        $m = read_json($f, []);
        if (!$m) continue;
        $m['_file'] = basename($f);
        $m['_mtime'] = filemtime($f);
        $items[] = $m;
    }
    usort($items, function ($a, $b) { return $b['_mtime'] <=> $a['_mtime']; });
    return array_slice($items, 0, 30);
}

function current_update(): array {
    return read_json(UPDATE_JSON, []);
}

function state(): array {
    $drafts = read_json(DRAFTS_JSON, []);
    $logs = read_json(PUSH_LOGS_JSON, []);
    $notices = read_json(NOTICES_JSON, []);
    usort($drafts, function ($a, $b) { return ($b['updatedAt'] ?? 0) <=> ($a['updatedAt'] ?? 0); });
    usort($logs, function ($a, $b) { return ($b['sentAtTs'] ?? 0) <=> ($a['sentAtTs'] ?? 0); });
    usort($notices, function ($a, $b) { return ($b['sentAtTs'] ?? 0) <=> ($a['sentAtTs'] ?? 0); });
    return [
        'ok' => true,
        'serverTime' => date('Y-m-d H:i:s'),
        'current' => current_update(),
        'staged' => scan_staged(),
        'drafts' => array_slice($drafts, 0, 50),
        'notices' => array_slice($notices, 0, 30),
        'pushLogs' => array_slice($logs, 0, 100),
        'releaseLogs' => scan_history(),
    ];
}

function save_staging_notes(string $version, string $notes): array {
    $dir = STAGING_DIR . '/' . $version;
    $f = $dir . '/update.json';
    if (!is_file($f)) fail('staging 中不存在该版本', 404);
    $m = read_json($f, []);
    $notes = clip($notes, 4000);
    $m['notes'] = clip($notes, 1200);
    $m['notesUrl'] = 'http://193.123.86.190:14888/TV/ck/app/notes/' . $version . '.txt';
    write_json($f, $m);
    if (!is_dir(NOTES_DIR)) mkdir(NOTES_DIR, 0777, true);
    file_put_contents(NOTES_DIR . '/' . $version . '.txt', $notes, LOCK_EX);
    return ['ok' => true, 'version' => $version, 'notes' => $m['notes']];
}

function promote(string $version): array {
    $dir = STAGING_DIR . '/' . $version;
    $f = $dir . '/update.json';
    if (!is_file($f)) fail('staging 中不存在该版本', 404);
    $m = read_json($f, []);
    $apkName = (string)($m['apk']['name'] ?? '');
    if ($apkName === '' || !preg_match('/^[0-9A-Za-z._-]+$/', $apkName)) fail('APK 文件名不合法');
    $src = $dir . '/' . $apkName;
    if (!is_file($src)) fail('staging APK 不存在', 404);
    $size = filesize($src);
    $sha = hash_file('sha256', $src);
    if ((int)($m['apk']['size'] ?? -1) !== $size) fail('APK 大小与清单不一致');
    if (strtolower((string)($m['apk']['sha256'] ?? '')) !== $sha) fail('APK 哈希与清单不一致');
    if ((string)($m['packageName'] ?? '') !== 'com.duanjuzhijia.shortplay') fail('包名不正确');

    if (!is_dir(PACKAGES_DIR)) mkdir(PACKAGES_DIR, 0777, true);
    if (!is_dir(NOTES_DIR)) mkdir(NOTES_DIR, 0777, true);
    if (!is_dir(HISTORY_DIR)) mkdir(HISTORY_DIR, 0777, true);
    if (!copy($src, PACKAGES_DIR . '/' . $apkName)) fail('复制 APK 失败');
    chmod(PACKAGES_DIR . '/' . $apkName, 0644);

    $notesFile = $dir . '/' . $version . '.txt';
    if (is_file($notesFile)) copy($notesFile, NOTES_DIR . '/' . $version . '.txt');

    if (is_file(UPDATE_JSON)) {
        copy(UPDATE_JSON, HISTORY_DIR . '/update-before-' . $version . '.json');
    }
    $m['promotedAt'] = date('Y-m-d H:i:s');
    write_json(HISTORY_DIR . '/update-' . $version . '.json', $m);

    $tmp = UPDATE_JSON . '.tmp.' . getmypid();
    $json = json_encode($m, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_PRETTY_PRINT);
    file_put_contents($tmp, $json, LOCK_EX);
    chmod($tmp, 0644);
    if (!rename($tmp, UPDATE_JSON)) fail('切换 update.json 失败');
    return ['ok' => true, 'current' => $m];
}

function normalize_draft(array $in): array {
    $title = clip((string)($in['title'] ?? ''), 60);
    $body = clip((string)($in['body'] ?? ''), 2000);
    if ($title === '' || $body === '') fail('标题和内容不能为空');
    $type = (string)($in['type'] ?? 'notice');
    if (!in_array($type, ['notice', 'update'], true)) $type = 'notice';
    $target = (string)($in['target'] ?? 'all');
    if (!in_array($target, ['all', 'phone', 'tv'], true)) $target = 'all';
    $action = (string)($in['action'] ?? 'none');
    if (!in_array($action, ['none', 'update', 'url'], true)) $action = 'none';
    $url = trim((string)($in['url'] ?? ''));
    if ($url !== '' && !preg_match('#^https?://#i', $url)) $url = '';
    return [
        'title' => $title,
        'body' => $body,
        'type' => $type,
        'target' => $target,
        'action' => $action,
        'url' => $url,
        'version' => (string)($in['version'] ?? ''),
    ];
}

function save_draft(array $in): array {
    $d = normalize_draft($in);
    $id = (string)($in['id'] ?? '');
    $drafts = read_json(DRAFTS_JSON, []);
    if ($id !== '') {
        $found = false;
        foreach ($drafts as &$item) {
            if (($item['id'] ?? '') === $id) {
                $d['id'] = $id;
                $d['createdAt'] = $item['createdAt'] ?? date('Y-m-d H:i:s');
                $d['updatedAt'] = date('Y-m-d H:i:s');
                $d['updatedAtTs'] = time();
                $item = $d;
                $found = true;
                break;
            }
        }
        unset($item);
        if (!$found) fail('草稿不存在', 404);
    } else {
        $d['id'] = 'd_' . time() . '_' . bin2hex(random_bytes(4));
        $d['createdAt'] = date('Y-m-d H:i:s');
        $d['updatedAt'] = date('Y-m-d H:i:s');
        $d['updatedAtTs'] = time();
        $drafts[] = $d;
    }
    write_json(DRAFTS_JSON, $drafts);
    return ['ok' => true, 'draft' => $d];
}

function send_notice(array $in): array {
    $draftId = (string)($in['draftId'] ?? '');
    $drafts = read_json(DRAFTS_JSON, []);
    if ($draftId !== '') {
        $d = null;
        foreach ($drafts as $item) if (($item['id'] ?? '') === $draftId) { $d = $item; break; }
        if ($d === null) fail('草稿不存在', 404);
        $in = array_merge($d, $in);
    }
    $d = normalize_draft($in);
    $id = 'n_' . time() . '_' . bin2hex(random_bytes(4));
    $notice = $d + [
        'id' => $id,
        'sentAt' => date('Y-m-d H:i:s'),
        'sentAtTs' => time(),
        'active' => true,
    ];
    $notices = read_json(NOTICES_JSON, []);
    array_unshift($notices, $notice);
    $notices = array_slice($notices, 0, 50);
    write_json(NOTICES_JSON, $notices);

    $logs = read_json(PUSH_LOGS_JSON, []);
    array_unshift($logs, $notice);
    $logs = array_slice($logs, 0, 300);
    write_json(PUSH_LOGS_JSON, $logs);

    if ($draftId !== '') {
        $drafts = array_values(array_filter($drafts, function ($x) use ($draftId) { return ($x['id'] ?? '') !== $draftId; }));
        write_json(DRAFTS_JSON, $drafts);
    }
    return ['ok' => true, 'notice' => $notice];
}

function delete_draft(string $id): array {
    $drafts = read_json(DRAFTS_JSON, []);
    $drafts = array_values(array_filter($drafts, function ($x) use ($id) { return ($x['id'] ?? '') !== $id; }));
    write_json(DRAFTS_JSON, $drafts);
    return ['ok' => true];
}

function deactivate_notice(string $id): array {
    $notices = read_json(NOTICES_JSON, []);
    foreach ($notices as &$n) if (($n['id'] ?? '') === $id) $n['active'] = false;
    unset($n);
    write_json(NOTICES_JSON, $notices);
    $logs = read_json(PUSH_LOGS_JSON, []);
    foreach ($logs as &$n) if (($n['id'] ?? '') === $id) $n['active'] = false;
    unset($n);
    write_json(PUSH_LOGS_JSON, $logs);
    return ['ok' => true];
}

auth();
$action = (string)($_GET['action'] ?? '');
$in = body();

try {
    switch ($action) {
        case 'ping':
            out(['ok' => true, 'time' => date('Y-m-d H:i:s')]);
        case 'state':
            out(state());
        case 'save_staging_notes':
            out(save_staging_notes(safe_version((string)($in['version'] ?? '')), (string)($in['notes'] ?? '')));
        case 'promote':
            out(promote(safe_version((string)($in['version'] ?? ''))));
        case 'save_draft':
            out(save_draft($in));
        case 'send':
            out(send_notice($in));
        case 'delete_draft':
            out(delete_draft((string)($in['id'] ?? '')));
        case 'deactivate_notice':
            out(deactivate_notice((string)($in['id'] ?? '')));
        default:
            fail('未知操作', 404);
    }
} catch (Throwable $e) {
    fail('服务器错误：' . $e->getMessage(), 500);
}
