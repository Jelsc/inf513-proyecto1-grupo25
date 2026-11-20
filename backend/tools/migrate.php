<?php

use Illuminate\Contracts\Console\Kernel;
use Illuminate\Support\Facades\Artisan;
use Illuminate\Support\Facades\DB;

require dirname(__DIR__).'/vendor/autoload.php';
try {
    $app = require dirname(__DIR__).'/bootstrap/app.php';
    $app->make(Kernel::class)->bootstrap();

    $connection = config('database.connections.pgsql');
    if (! $app->environment('local')
        || config('database.default') !== 'pgsql'
        || $connection['host'] !== 'db'
        || ! preg_match('/^inf513_proyecto1(?:_[a-z0-9]+)*$/D', $connection['database'])
        || ! empty($connection['url'])) {
        fwrite(STDERR, "Migración rechazada: se requiere PostgreSQL local en db con una base inf513_proyecto1 aislada.\n");
        exit(1);
    }

    // Confirm the actual server-selected database, not just the configured name.
    if (DB::selectOne('select current_database() as name')->name !== $connection['database']) {
        fwrite(STDERR, "Migración rechazada: la base conectada no coincide con la configuración de P1.\n");
        exit(1);
    }

    $status = Artisan::call('migrate', ['--no-interaction' => true]);
    echo Artisan::output();
    exit($status);
} catch (Throwable $exception) {
    // A standalone Laravel bootstrap may render an uncaught exception yet exit 0.
    fwrite(STDERR, "No se pudo completar la migración de P1. Revise la configuración local y el estado de PostgreSQL.\n");
    exit(1);
}
