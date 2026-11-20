<?php

use Illuminate\Support\Facades\Route;

Route::get('/', function () {
    return response()->json(['service' => 'inf513-proyecto1', 'mode' => 'local-internal-debug']);
});
