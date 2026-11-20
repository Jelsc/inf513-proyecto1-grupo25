<?php

// Creates only P1's local environment; never reads or overwrites P2 settings.
$root = dirname(__DIR__);
$path = $root.'/.env';
if (file_exists($path)) {
    fwrite(STDOUT, "P1 .env already exists; left unchanged.\n");
    exit(0);
}
$template = file_get_contents($root.'/.env.example');
$template = str_replace('P1_DB_PASSWORD=', 'P1_DB_PASSWORD='.bin2hex(random_bytes(24)), $template);
$template = str_replace('P1_APP_KEY=', 'P1_APP_KEY=base64:'.base64_encode(random_bytes(32)), $template);
$handle = fopen($path, 'x');
if ($handle === false) {
    throw new RuntimeException('Could not create P1 .env.');
}
fwrite($handle, $template);
fclose($handle);
chmod($path, 0600);
fwrite(STDOUT, "Created P1 .env with fresh local credentials (values hidden).\n");
