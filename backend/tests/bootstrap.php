<?php

// PHPUnit also uses this bootstrap when invoked without tools/test.php.
$settings = [
    'APP_ENV' => 'testing',
    'APP_CONFIG_CACHE' => dirname(__DIR__).'/storage/framework/testing/p1-uncached-config.php',
    'DB_CONNECTION' => 'sqlite',
    'DB_DATABASE' => ':memory:',
    'DB_URL' => '',
    'DB_HOST' => 'invalid.test',
    'DB_USERNAME' => '',
    'DB_PASSWORD' => '',
    'CACHE_STORE' => 'array',
    'SESSION_DRIVER' => 'array',
    'QUEUE_CONNECTION' => 'sync',
    'MAIL_MAILER' => 'array',
];
foreach ($settings as $name => $value) {
    putenv($name.'='.$value);
    $_ENV[$name] = $_SERVER[$name] = $value;
}
require_once dirname(__DIR__).'/vendor/autoload.php';
