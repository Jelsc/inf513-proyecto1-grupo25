<?php

use Illuminate\Foundation\Inspiring;
use Illuminate\Support\Facades\Artisan;
use Illuminate\Support\Facades\Log;

Artisan::command('inspire', function () {
    $this->comment(Inspiring::quote());
})->purpose('Display an inspiring quote');

Artisan::command('p1:log-smoke', function () {
    Log::info('P1 local diagnostic smoke check', ['service' => 'inf513-proyecto1']);
    $this->info('Synthetic diagnostic written to stderr.');
})->purpose('Emit a fixed diagnostic without request, mail, or authentication data');
