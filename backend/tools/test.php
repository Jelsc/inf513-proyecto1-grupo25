<?php

// Force isolation before even booting Artisan/PHPUnit, regardless of Compose env.
require dirname(__DIR__).'/tests/bootstrap.php';
chdir(dirname(__DIR__));
$command = escapeshellarg(PHP_BINARY).' vendor/phpunit/phpunit/phpunit';
foreach (array_slice($argv, 1) as $argument) {
    $command .= ' '.escapeshellarg($argument);
}
passthru($command, $status);
exit($status);
