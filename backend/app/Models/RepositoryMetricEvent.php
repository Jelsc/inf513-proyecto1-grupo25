<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;

class RepositoryMetricEvent extends Model
{
    public $incrementing = false;

    protected $keyType = 'string';

    protected $casts = [
        'source_ip' => 'encrypted',
    ];

    protected $fillable = [
        'id', 'event_type', 'metric_key', 'outcome', 'user_id', 'source_ip',
    ];
}
